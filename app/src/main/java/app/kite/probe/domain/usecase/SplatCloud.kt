package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The splats being built round the car (D95, docs/WORLD-GEN-OPTIONS.md route A): small round
 * discs, each with a place, a facing, a size and the colour the cameras saw there. They come
 * from the depth views ([SplatBuilder]); the reality view draws them as one soft photo surface.
 * Splats the builder has left behind go out to the video's [SplatStore] ([retire]), so this
 * working set stays small however long the drive.
 *
 * Discs that land in the same small cell (a voxel whose size follows the disc's own size, so
 * near detail stays fine and far detail does not pile up) are merged: place, facing and colour
 * become the weighted mean, nearer views counting more. So seeing a place again makes it
 * steadier, not heavier. A splat only one moment of the drive saw is not believed: the depth
 * model guesses each picture on its own, and a guess no other moment agrees with is what made
 * the world look smeared and layered (V4.1). It is not drawn ([pack]'s sureness) and not
 * stored ([retire]). Where a finer voxel already holds the spot, a coarser disc adds
 * nothing: the finest view of a place wins. Where our own car stood nothing stands above the road ([drove],
 * [sweep]). Only what stands above the road is kept as splats: the road itself is the ground
 * memory's ([WorldGrid]), which the reality view already draws as one flat photo.
 *
 * Track frame, metres (x east-ish, y along the start heading, z up from the road). Plain arrays
 * made once ([capacity] splats); nothing is allocated per splat.
 */
class SplatCloud(val capacity: Int = MAX_SPLATS) {
    private val px = FloatArray(capacity); private val py = FloatArray(capacity); private val pz = FloatArray(capacity)
    private val nx = FloatArray(capacity); private val ny = FloatArray(capacity); private val nz = FloatArray(capacity)
    private val cr = FloatArray(capacity); private val cg = FloatArray(capacity); private val cb = FloatArray(capacity)
    private val rad = FloatArray(capacity)
    private val wt = FloatArray(capacity)
    private val key = LongArray(capacity)
    // Which moment saw it last, and how many moments saw it.
    private val lastSeen = IntArray(capacity)
    private val seenBy = IntArray(capacity)

    /** The moment of the drive the discs now added come from: set before each moment's views. */
    var moment = 0

    // Open addressing: voxel key -> splat index + 1 (0 = empty).
    private val slots = Integer.highestOneBit(capacity * 2 - 1) shl 1
    private val hKey = LongArray(slots)
    private val hVal = IntArray(slots)

    private val driven = LongSet(1 shl 16)
    private var newDriven = false

    /** Splats held. */
    var count = 0; private set
    /** Changes whenever a splat is added or changed. */
    var version = 0L; private set
    /** Lowest index changed since the last [pack] (or [count] when none). */
    var dirtyFrom = 0; private set
    /** Splats dropped by [sweep]. */
    var swept = 0L; private set
    /** Discs left out because a finer voxel held their spot. */
    var coarser = 0L; private set
    /** Splats let go at [retire] because only one moment saw them. */
    var unconfirmed = 0L; private set

    /** Index of the splat in voxel [k], or -1. */
    private fun find(k: Long): Int {
        var h = mix(k) and (slots - 1)
        while (true) {
            val v = hVal[h]
            if (v == 0) return -1
            if (hKey[h] == k) return v - 1
            h = (h + 1) and (slots - 1)
        }
    }
    /** Points refused because the cloud was full. */
    var refused = 0L; private set

    /**
     * Adds one observed disc: centre, unit facing, radius (m), colour 0..255 and weight. Merges
     * it into the splat already in its voxel, if any.
     */
    fun add(x: Float, y: Float, z: Float, fx: Float, fy: Float, fz: Float, radius0: Float, r: Int, g: Int, b: Int, w: Float) {
        if (z > UP_MIN && driven.contains(cell(x, y))) return
        val level = levelOf(radius0)
        val size = BASE_VOXEL * (1 shl level)
        // A splat stands for its whole voxel (the views' discs in it merge into it), so it covers
        // the voxel: else the merged splats would leave gaps between them.
        val radius = max(radius0, size * VOXEL_COVER)
        for (l in 0 until level) {
            val s = BASE_VOXEL * (1 shl l)
            if (find(voxelKey(floor(x / s).toInt(), floor(y / s).toInt(), floor(z / s).toInt(), l)) >= 0) { coarser++; return }
        }
        val k = voxelKey(floor(x / size).toInt(), floor(y / size).toInt(), floor(z / size).toInt(), level)
        var h = mix(k) and (slots - 1)
        while (true) {
            val v = hVal[h]
            if (v == 0) break
            if (hKey[h] == k) { merge(v - 1, x, y, z, fx, fy, fz, radius, r, g, b, w); return }
            h = (h + 1) and (slots - 1)
        }
        if (count >= capacity) { refused++; return }
        val i = count++
        px[i] = x; py[i] = y; pz[i] = z
        nx[i] = fx; ny[i] = fy; nz[i] = fz
        cr[i] = r * w; cg[i] = g * w; cb[i] = b * w
        rad[i] = radius; wt[i] = w; key[i] = k
        lastSeen[i] = moment; seenBy[i] = 1
        hKey[h] = k; hVal[h] = i + 1
        dirtyFrom = min(dirtyFrom, i)
        version++
    }

    private fun merge(i: Int, x: Float, y: Float, z: Float, fx: Float, fy: Float, fz: Float, radius: Float, r: Int, g: Int, b: Int, w: Float) {
        val tw = wt[i] + w
        val a = w / tw
        px[i] += (x - px[i]) * a; py[i] += (y - py[i]) * a; pz[i] += (z - pz[i]) * a
        // Facings add up by weight; a facing seen from the other side counts the same way round.
        val s = if (fx * nx[i] + fy * ny[i] + fz * nz[i] < 0f) -1f else 1f
        var ax = nx[i] * wt[i] + s * fx * w; var ay = ny[i] * wt[i] + s * fy * w; var az = nz[i] * wt[i] + s * fz * w
        val n = sqrt(ax * ax + ay * ay + az * az)
        if (n > 1e-6f) { ax /= n; ay /= n; az /= n; nx[i] = ax; ny[i] = ay; nz[i] = az }
        cr[i] += r * w; cg[i] += g * w; cb[i] += b * w
        rad[i] += (radius - rad[i]) * a
        wt[i] = tw
        if (lastSeen[i] != moment) { lastSeen[i] = moment; seenBy[i]++ }
        dirtyFrom = min(dirtyFrom, i)
        version++
    }

    /**
     * Our car stood at ([carX], [carY]) heading [headingDeg]: under its body (less [DRIVE_MARGIN]
     * all round) nothing stands. New splats there are refused; those already there go at the
     * next [sweep].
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
            if (driven.add(cellKey(cx, cy))) newDriven = true
        }
    }

    /**
     * Drops the splats above the road where our car has driven since the last sweep: depth that
     * slipped onto the car's own path. Only the last [SWEEP_BACK] splats are looked at (those
     * were seen ahead of the car, the only place where a slip can lie on its path); a dropped
     * splat keeps its place with radius 0. Returns how many went.
     */
    fun sweep(): Int {
        if (!newDriven) return 0
        newDriven = false
        var n = 0
        for (i in max(0, count - SWEEP_BACK) until count) {
            if (rad[i] == 0f || pz[i] <= UP_MIN || !driven.contains(cell(px[i], py[i]))) continue
            rad[i] = 0f
            dirtyFrom = min(dirtyFrom, i)
            n++
        }
        if (n > 0) { swept += n; version++ }
        return n
    }

    /** True when splat [i] was dropped ([sweep]). */
    fun dropped(i: Int): Boolean = rad[i] == 0f

    /**
     * Writes splats [from] until [count] to [out] ([BYTES] each, in [out]'s byte order, from its
     * current position): x, y, z, radius as floats (a dropped splat has radius 0), the facing as
     * three signed bytes and one spare, the colour as RGBA bytes (A = how sure: [SURE_STEP] for
     * each moment that saw it, up to 255; the reality view leaves out those under [SEEN_MIN]).
     * Then nothing is dirty.
     */
    fun pack(out: ByteBuffer, from: Int = 0) {
        for (i in from until count) packOne(i, out)
        dirtyFrom = count
    }

    private fun packOne(i: Int, out: ByteBuffer) {
        out.putFloat(px[i]); out.putFloat(py[i]); out.putFloat(pz[i])
        out.putFloat(rad[i])
        out.put(snorm(nx[i])); out.put(snorm(ny[i])); out.put(snorm(nz[i])); out.put(0)
        val w = wt[i]
        out.put((cr[i] / w).roundToInt().coerceIn(0, 255).toByte())
        out.put((cg[i] / w).roundToInt().coerceIn(0, 255).toByte())
        out.put((cb[i] / w).roundToInt().coerceIn(0, 255).toByte())
        out.put(min(255, seenBy[i] * SURE_STEP).toByte())
    }

    /** Splat [i]'s centre into [out] (x, y, z). */
    fun centre(i: Int, out: FloatArray) { out[0] = px[i]; out[1] = py[i]; out[2] = pz[i] }
    fun radius(i: Int): Float = rad[i]
    fun weight(i: Int): Float = wt[i]
    /** How many moments saw splat [i]. */
    fun seen(i: Int): Int = seenBy[i]
    fun facingZ(i: Int): Float = nz[i]
    fun colour(i: Int): Int = ((cr[i] / wt[i]).roundToInt().coerceIn(0, 255) shl 16) or
        ((cg[i] / wt[i]).roundToInt().coerceIn(0, 255) shl 8) or (cb[i] / wt[i]).roundToInt().coerceIn(0, 255)

    /**
     * Moves the splats farther than [farM] metres from ([x], [y]) out of the working set into
     * [out] (packed as [pack] does, from its position) and returns how many went there. Dropped
     * ones, and those fewer than [SEEN_MIN] moments saw, are let go. Those that stay keep their
     * order; everything is dirty.
     */
    fun retire(x: Float, y: Float, farM: Float, out: ByteBuffer): Int {
        val f2 = farM * farM
        var j = 0; var gone = 0
        for (i in 0 until count) {
            val dx = px[i] - x; val dy = py[i] - y
            if (dx * dx + dy * dy > f2 || rad[i] == 0f) {
                if (rad[i] > 0f) {
                    if (seenBy[i] >= SEEN_MIN) { packOne(i, out); gone++ } else unconfirmed++
                }
                continue
            }
            if (j != i) {
                px[j] = px[i]; py[j] = py[i]; pz[j] = pz[i]; nx[j] = nx[i]; ny[j] = ny[i]; nz[j] = nz[i]
                cr[j] = cr[i]; cg[j] = cg[i]; cb[j] = cb[i]; rad[j] = rad[i]; wt[j] = wt[i]; key[j] = key[i]
                lastSeen[j] = lastSeen[i]; seenBy[j] = seenBy[i]
            }
            j++
        }
        count = j
        java.util.Arrays.fill(hVal, 0)
        for (i in 0 until count) {
            var h = mix(key[i]) and (slots - 1)
            while (hVal[h] != 0) h = (h + 1) and (slots - 1)
            hKey[h] = key[i]; hVal[h] = i + 1
        }
        dirtyFrom = 0
        version++
        return gone
    }

    /** Splats farther than [farM] from ([x], [y]), for [retire]'s buffer size. */
    fun farCount(x: Float, y: Float, farM: Float): Int {
        val f2 = farM * farM
        var n = 0
        for (i in 0 until count) { val dx = px[i] - x; val dy = py[i] - y; if (rad[i] > 0f && dx * dx + dy * dy > f2) n++ }
        return n
    }

    private fun cell(x: Float, y: Float): Long = cellKey(floor(x / CELL).toInt(), floor(y / CELL).toInt())

    /** A small open-addressing set of longs (the driven cells); grows by doubling. */
    private class LongSet(initial: Int) {
        private var keys = LongArray(initial)
        private var used = BooleanArray(initial)
        private var n = 0

        fun contains(k: Long): Boolean {
            var h = mix(k) and (keys.size - 1)
            while (used[h]) { if (keys[h] == k) return true; h = (h + 1) and (keys.size - 1) }
            return false
        }

        fun add(k: Long): Boolean {
            if (n * 2 >= keys.size) grow()
            var h = mix(k) and (keys.size - 1)
            while (used[h]) { if (keys[h] == k) return false; h = (h + 1) and (keys.size - 1) }
            used[h] = true; keys[h] = k; n++
            return true
        }

        private fun grow() {
            val ok = keys; val ou = used
            keys = LongArray(ok.size * 2); used = BooleanArray(ok.size * 2); n = 0
            for (i in ok.indices) if (ou[i]) add(ok[i])
        }
    }

    companion object {
        /** The working set: about 15 MB of arrays (76 bytes a splat with its hash slots), some 50 m of drive. */
        const val MAX_SPLATS = 200_000
        /** GPU bytes a splat. */
        const val BYTES = 24
        /** Smallest voxel side, metres; level n is 2ⁿ times this. */
        const val BASE_VOXEL = 0.04f
        const val LEVELS = 4
        /** A splat's radius is at least this share of its voxel's side (a little over half the diagonal). */
        const val VOXEL_COVER = 0.75f
        /** Above this height a point is a thing standing, not the road (as the road fit's tolerance). */
        const val UP_MIN = 0.25f
        /** Driven cells, metres a side. */
        const val CELL = 0.1f
        const val DRIVE_MARGIN = 0.15f
        /** A splat is believed once this many moments of the drive saw it. */
        const val SEEN_MIN = 2
        /** Sureness byte added for each moment that saw a splat: four moments make it whole. */
        const val SURE_STEP = 64
        /** Splats [sweep] looks back over: about the last 10 m of a drive. */
        const val SWEEP_BACK = 60_000

        /** Voxel level for a disc of [radius] m: a voxel about the disc's own width. */
        fun levelOf(radius: Float): Int {
            var l = 0
            var s = BASE_VOXEL
            while (l < LEVELS - 1 && s < radius * 1.5f) { s *= 2f; l++ }
            return l
        }

        fun voxelKey(ix: Int, iy: Int, iz: Int, level: Int): Long =
            ((ix.toLong() and 0xFFFFFL) shl 42) or ((iy.toLong() and 0xFFFFFL) shl 22) or ((iz.toLong() and 0xFFFFL) shl 6) or level.toLong()

        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)

        private fun mix(k: Long): Int {
            var h = k * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return (h xor (h ushr 32)).toInt()
        }

        private fun snorm(v: Float): Byte = (max(-1f, min(1f, v)) * 127f).roundToInt().toByte()
    }
}
