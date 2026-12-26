package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What stands round the car, fused from every depth view into one surface (D97, REALITY-PLAN
 * V4.2), and given out as splats: small round discs, each with a place, a facing and the colour
 * the cameras saw there. The reality view draws them as one soft photo surface ([SplatStore],
 * [SplatNear]).
 *
 * Why fused: the depth model guesses each picture on its own, about 6 % of the distance off,
 * and two pictures of the same moment disagree as much as two moments do (measured on the
 * owner's clips). Splats made per picture stood as many loose layers. Here every depth sample
 * votes along its ray in a grid of [VOXEL] cells (a truncated signed distance, as in
 * KinectFusion): "the surface is here" at its depth, "empty" in front of it, up to [CARVE_M].
 * The votes are averaged, so the noise of many views cancels out, and a wrong guess that other
 * views look straight through is voted away. The surface is where the average goes from empty
 * to behind ([pack], [retire]): one splat a cell, and only where it was seen enough ([W_MIN])
 * and by at least [SEEN_MIN] moments of the drive (D96).
 *
 * The grid is sparse: blocks of 4 × 4 × 4 cells, made only where a surface is seen (the "empty"
 * votes only go to blocks that exist), from a pool made once ([maxBlocks]). Blocks the car has
 * left behind go out to the video's [SplatStore] as splats ([retire]). Where our own car drove
 * nothing stands above the road ([drove]). Only what stands above the road is given out: the
 * road itself is the ground memory's ([WorldGrid]).
 *
 * Track frame, metres (x east-ish, y along the start heading, z up from the road). Plain arrays
 * made once; nothing is allocated per sample. Not thread-safe: the builder and the reality view
 * share it under its lock.
 */
class SplatCloud(val maxBlocks: Int = MAX_BLOCKS) {
    private val nv = maxBlocks * BLOCK_CELLS
    private val sdf = ShortArray(nv)        // mean signed distance, −1 (behind) .. 1 (empty), × 32767
    private val wt = FloatArray(nv)         // votes' weight
    private val cw = FloatArray(nv)         // colour votes' weight
    private val cr = ByteArray(nv); private val cg = ByteArray(nv); private val cb = ByteArray(nv) // mean colour
    private val last = ByteArray(nv)        // moment that saw it last (low byte)
    private val seen = ByteArray(nv)        // moments that saw it

    private val blockKey = LongArray(maxBlocks)
    private val used = BooleanArray(maxBlocks)
    private val going = BooleanArray(maxBlocks)
    private val free = IntArray(maxBlocks)
    private var freeTop = maxBlocks
    private val slots = Integer.highestOneBit(maxBlocks * 2 - 1) shl 1
    private val hKey = LongArray(slots)
    private val hVal = IntArray(slots)
    private var cacheKey = NO_KEY
    private var cacheBlock = -1

    private val driven = LongSet(1 shl 16)

    /** Blocks in use. */
    var blocks = 0; private set
    /** Nearly out of blocks: time to let the far ones go. */
    val full: Boolean get() = blocks >= maxBlocks * FULL_SHARE
    /** The moment of the drive the samples now added come from: set before each moment's views. */
    var moment = 0
    /** Changes whenever a view was added or blocks went. */
    var version = 0L; private set
    /** Depth samples added, and votes that found no free block. */
    var samples = 0L; private set
    var refused = 0L; private set
    /** Surface cells let go at [retire] because fewer than [SEEN_MIN] moments saw them. */
    var unconfirmed = 0L; private set

    init { for (i in 0 until maxBlocks) free[i] = maxBlocks - 1 - i }

    /**
     * One depth sample: a camera at ([cx], [cy], [cz]) saw along the unit ray ([dx], [dy], [dz])
     * something [range] metres away, in colour [r], [g], [b] (0..255).
     */
    fun addRay(cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float, range: Float, r: Int, g: Int, b: Int) {
        samples++
        val tr = max(TRUNC_SHARE * range, TRUNC_MIN)
        val w0 = 6.25f / ((0.5f + range) * (0.5f + range)) // 1 at 2 m
        val m = moment.toByte()
        var s = 0
        while (true) {
            // Five votes round the surface (−1, −½, 0, ½, 1 cell), then "empty" every two cells.
            val off = if (s < 5) (s - 2) * VOXEL * 0.5f else (3 + 2 * (s - 5)) * VOXEL
            val band = s < 5
            s++
            if (off > CARVE_M || off >= range - NEAR_CAMERA_M) break
            val t = range - off
            val px = cx + dx * t; val py = cy + dy * t; val pz = cz + dz * t
            if (pz > UP_MIN && driven.contains(cell(px, py))) continue
            val i = cellIndex(fl(px), fl(py), fl(pz), band)
            if (i < 0) continue
            val sd = (off / tr).coerceIn(-1f, 1f)
            val near = abs(off) <= VOXEL * 1.01f
            val w = if (near) w0 else w0 * 0.5f
            val wn = wt[i] + w
            sdf[i] = (((sdf[i] / 32767f) * wt[i] + sd * w) / wn * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
            wt[i] = wn
            if (abs(off) <= VOXEL * 0.51f) {
                // The colour: the nearest views count far more (as the reality view's cameras
                // do), so the sharpest look at a spot is kept, not a blur of all of them.
                val wc = w0 * w0 * w0
                val cn = cw[i] + wc; val f = wc / cn
                cr[i] = mean(cr[i], r, f); cg[i] = mean(cg[i], g, f); cb[i] = mean(cb[i], b, f); cw[i] = cn
            }
            if (near && (seen[i].toInt() == 0 || last[i] != m)) {
                last[i] = m
                if (seen[i] < 127) seen[i]++
            }
        }
    }

    /** A view's samples are in: the reality view may pick them up. */
    fun viewDone() { version++ }

    /**
     * Our car stood at ([carX], [carY]) heading [headingDeg]: under its body (less [DRIVE_MARGIN]
     * all round) nothing stands, so nothing there is voted or given out.
     */
    fun drove(carX: Float, carY: Float, headingDeg: Float) {
        val h = Math.toRadians(headingDeg.toDouble())
        val ch = cos(h).toFloat(); val sh = sin(h).toFloat()
        val hx = QuadRig.BODY_X - DRIVE_MARGIN; val hy = QuadRig.BODY_Y - DRIVE_MARGIN
        val reach = sqrt(hx * hx + hy * hy)
        val i0 = floor((carX - reach) / CELL).toInt(); val i1 = floor((carX + reach) / CELL).toInt()
        val j0 = floor((carY - reach) / CELL).toInt(); val j1 = floor((carY + reach) / CELL).toInt()
        for (cy in j0..j1) for (cx in i0..i1) {
            val dx = (cx + 0.5f) * CELL - carX; val dy = (cy + 0.5f) * CELL - carY
            val x = dx * ch - dy * sh; val y = dx * sh + dy * ch
            if (abs(x) > hx || abs(y) > hy) continue
            driven.add(cellKey(cx, cy))
        }
    }

    /**
     * Writes the surface held now to [out] as splats ([BYTES] each, in [out]'s byte order, from
     * its position), at most [max] of them; returns how many.
     */
    fun pack(out: ByteBuffer, max: Int): Int {
        var n = 0
        for (b in 0 until maxBlocks) {
            if (!used[b]) continue
            n += emit(b, out, max - n, false)
            if (n >= max) break
        }
        return n
    }

    /**
     * Moves the blocks farther than [farM] metres from ([x], [y]) out: their surface into [out]
     * (packed as [pack] does, from its position) while it has room for a whole block, and
     * returns how many splats went there. Call again while [hasFar] says some are left.
     */
    fun retire(x: Float, y: Float, farM: Float, out: ByteBuffer): Int {
        var n = 0
        var any = false
        java.util.Arrays.fill(going, false)
        for (b in 0 until maxBlocks) {
            if (!used[b] || !far(b, x, y, farM)) continue
            if (out.remaining() < BLOCK_CELLS * BYTES) break
            n += emit(b, out, BLOCK_CELLS, true)
            going[b] = true; any = true
        }
        if (any) {
            for (b in 0 until maxBlocks) if (going[b]) { used[b] = false; free[freeTop++] = b; blocks-- }
            rehash()
            version++
        }
        return n
    }

    /** True while blocks farther than [farM] from ([x], [y]) are left. */
    fun hasFar(x: Float, y: Float, farM: Float): Boolean {
        for (b in 0 until maxBlocks) if (used[b] && far(b, x, y, farM)) return true
        return false
    }

    private fun far(b: Int, x: Float, y: Float, farM: Float): Boolean {
        val k = blockKey[b]
        val bx = unpack(k, 42); val by = unpack(k, 21)
        return hypot((bx * BLOCK + BLOCK / 2f) * VOXEL - x, (by * BLOCK + BLOCK / 2f) * VOXEL - y) > farM
    }

    /** The surface cells of block [b] as splats into [out], at most [max]; returns how many. */
    private fun emit(b: Int, out: ByteBuffer, max: Int, retiring: Boolean): Int {
        if (max <= 0) return 0
        val k = blockKey[b]
        val bx = unpack(k, 42) * BLOCK; val by = unpack(k, 21) * BLOCK; val bz = unpack(k, 0) * BLOCK
        var n = 0
        for (l in 0 until BLOCK_CELLS) {
            val i = b * BLOCK_CELLS + l
            if (wt[i] < W_MIN) continue
            val ix = bx + (l and 3); val iy = by + ((l shr 2) and 3); val iz = bz + (l shr 4)
            val t = sdf[i] / 32767f
            // Where it changes from empty to behind towards a neighbour, the surface lies
            // between them, at the zero of the mean distance.
            var sx = 0f; var sy = 0f; var sz = 0f; var nc = 0
            var gx = 0f; var gy = 0f; var gz = 0f
            for (a in 0 until 3) {
                val ax = if (a == 0) 1 else 0; val ay = if (a == 1) 1 else 0; val az = if (a == 2) 1 else 0
                val jm = cellIndex(ix - ax, iy - ay, iz - az, false)
                val tm = if (jm >= 0 && wt[jm] > 0f) sdf[jm] / 32767f else Float.NaN
                val j = cellIndex(ix + ax, iy + ay, iz + az, false)
                val tn = if (j >= 0 && wt[j] > 0f) sdf[j] / 32767f else Float.NaN
                // The facing: how the distance grows, over both neighbours where seen.
                val g = when {
                    !tn.isNaN() && !tm.isNaN() -> (tn - tm) * 0.5f
                    !tn.isNaN() -> tn - t
                    !tm.isNaN() -> t - tm
                    else -> 0f
                }
                when (a) { 0 -> gx = g; 1 -> gy = g; else -> gz = g }
                if (tn.isNaN() || wt[j] < W_MIN) continue
                if ((t < 0f) == (tn < 0f) || abs(t - tn) >= 1.5f) continue
                val f = t / (t - tn)
                when (a) { 0 -> sx += f; 1 -> sy += f; else -> sz += f }
                nc++
            }
            if (nc == 0) continue
            if (seen[i] < SEEN_MIN) { if (retiring) unconfirmed++; continue }
            val x = (ix + 0.5f + sx / nc) * VOXEL; val y = (iy + 0.5f + sy / nc) * VOXEL; val z = (iz + 0.5f + sz / nc) * VOXEL
            if (z < SplatBuilder.GROUND_TOL || z > SplatBuilder.MAX_HEIGHT) continue
            if (z > UP_MIN && driven.contains(cell(x, y))) continue
            if (cw[i] <= 0f) continue
            val gl = sqrt(gx * gx + gy * gy + gz * gz)
            // Facing the empty side, where the cameras were.
            if (gl > 1e-6f) { gx /= gl; gy /= gl; gz /= gl } else { gx = 0f; gy = 0f; gz = 1f }
            out.putFloat(x); out.putFloat(y); out.putFloat(z); out.putFloat(VOXEL * RADIUS_SHARE)
            out.put(snorm(gx)); out.put(snorm(gy)); out.put(snorm(gz)); out.put(0)
            out.put(cr[i]); out.put(cg[i]); out.put(cb[i])
            out.put((wt[i] / W_MIN * SURE_MIN).roundToInt().coerceIn(SURE_MIN, 255).toByte())
            n++
            if (n >= max) break
        }
        return n
    }

    /** The cell's index, or −1 when its block does not exist (made when [make] and a block is free). */
    private fun cellIndex(ix: Int, iy: Int, iz: Int, make: Boolean): Int {
        val key = key(ix shr 2, iy shr 2, iz shr 2)
        var b = if (key == cacheKey) cacheBlock else find(key)
        if (b < 0) {
            if (!make) return -1
            if (freeTop == 0) { refused++; return -1 }
            b = free[--freeTop]
            used[b] = true; blockKey[b] = key; blocks++
            val o = b * BLOCK_CELLS
            for (l in o until o + BLOCK_CELLS) { sdf[l] = 0; wt[l] = 0f; cw[l] = 0f; seen[l] = 0 }
            insert(key, b)
        }
        cacheKey = key; cacheBlock = b
        return b * BLOCK_CELLS + ((iz and 3) shl 4) + ((iy and 3) shl 2) + (ix and 3)
    }

    private fun find(k: Long): Int {
        var h = mix(k) and (slots - 1)
        while (true) {
            val v = hVal[h]
            if (v == 0) return -1
            if (hKey[h] == k) return v - 1
            h = (h + 1) and (slots - 1)
        }
    }

    private fun insert(k: Long, b: Int) {
        var h = mix(k) and (slots - 1)
        while (hVal[h] != 0) h = (h + 1) and (slots - 1)
        hKey[h] = k; hVal[h] = b + 1
    }

    private fun rehash() {
        java.util.Arrays.fill(hVal, 0)
        for (b in 0 until maxBlocks) if (used[b]) insert(blockKey[b], b)
        cacheKey = NO_KEY; cacheBlock = -1
    }

    private fun cell(x: Float, y: Float): Long = cellKey(floor(x / CELL).toInt(), floor(y / CELL).toInt())

    /** A small open-addressing set of longs (the driven cells); grows by doubling. */
    private class LongSet(initial: Int) {
        private var keys = LongArray(initial)
        private var usedK = BooleanArray(initial)
        private var n = 0

        fun contains(k: Long): Boolean {
            var h = mix(k) and (keys.size - 1)
            while (usedK[h]) { if (keys[h] == k) return true; h = (h + 1) and (keys.size - 1) }
            return false
        }

        fun add(k: Long): Boolean {
            if (n * 2 >= keys.size) grow()
            var h = mix(k) and (keys.size - 1)
            while (usedK[h]) { if (keys[h] == k) return false; h = (h + 1) and (keys.size - 1) }
            usedK[h] = true; keys[h] = k; n++
            return true
        }

        private fun grow() {
            val ok = keys; val ou = usedK
            keys = LongArray(ok.size * 2); usedK = BooleanArray(ok.size * 2); n = 0
            for (i in ok.indices) if (ou[i]) add(ok[i])
        }
    }

    companion object {
        /** GPU bytes a splat: f32 x, y, z, radius; i8 facing x, y, z, 0; u8 R, G, B, how sure. */
        const val BYTES = 24
        /** Grid cell side, metres: about the depth's error at 2–3 m, and a splat's size. */
        const val VOXEL = 0.08f
        /** Cells a block side, and a block. */
        const val BLOCK = 4
        const val BLOCK_CELLS = BLOCK * BLOCK * BLOCK
        /**
         * The working set: about 19 MB (15 bytes a cell), more than the 16 000 blocks a lane
         * between two hedges needs within 10 m of the car (measured on the owner's clip).
         */
        const val MAX_BLOCKS = 20_000
        const val FULL_SHARE = 0.9f
        /** A vote's reach round the surface: this share of the distance (the depth's error), at least [TRUNC_MIN] m. */
        const val TRUNC_SHARE = 0.05f
        const val TRUNC_MIN = 0.15f
        /** "Empty" votes go this far in front of what was seen, metres… */
        const val CARVE_M = 2f
        /** …but not this near the camera. */
        const val NEAR_CAMERA_M = 0.3f
        /** A surface cell needs votes worth this many views from 2 m (nearer views count more). */
        const val W_MIN = 2f
        /** …and this many moments of the drive that saw it (D96). */
        const val SEEN_MIN = 2
        /** The "how sure" byte of a surface splat: this at [W_MIN], up to 255. */
        const val SURE_MIN = 128
        /** A splat's radius, share of the cell: neighbours overlap without gaps. */
        const val RADIUS_SHARE = 1f
        /** Above this height a point is a thing standing, not the road (as the road fit's tolerance). */
        const val UP_MIN = 0.25f
        /** Driven cells, metres a side. */
        const val CELL = 0.1f
        const val DRIVE_MARGIN = 0.15f

        private const val NO_KEY = Long.MIN_VALUE
        private const val MASK = 0x1FFFFFL

        private fun fl(v: Float): Int { val f = v / VOXEL; val i = f.toInt(); return if (f < i) i - 1 else i }

        private fun key(bx: Int, by: Int, bz: Int): Long =
            ((bx.toLong() and MASK) shl 42) or ((by.toLong() and MASK) shl 21) or (bz.toLong() and MASK)

        /** One block coordinate back out of a key (21 bits, signed). */
        private fun unpack(k: Long, shift: Int): Int { val v = ((k ushr shift) and MASK).toInt(); return if (v >= 0x100000) v - 0x200000 else v }

        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)

        private fun mix(k: Long): Int {
            var h = k * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return (h xor (h ushr 32)).toInt()
        }

        /** A byte colour moved share [f] of the way to [c]. */
        private fun mean(old: Byte, c: Int, f: Float): Byte {
            val o = old.toInt() and 0xFF
            return (o + (c - o) * f).roundToInt().coerceIn(0, 255).toByte()
        }

        private fun snorm(v: Float): Byte = (max(-1f, min(1f, v)) * 127f).roundToInt().toByte()
    }
}
