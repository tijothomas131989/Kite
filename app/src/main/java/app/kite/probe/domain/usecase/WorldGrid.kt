package app.kite.probe.domain.usecase

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The measured world of one video (D93, REALITY-PLAN V3.3): a 10 cm grid in the footage
 * track's frame (metres, x east-ish, y along the start heading). Each cell keeps
 *  - the road's colour, as seen from views within a few metres (fills the ground under our car from
 *    earlier frames, and the parts no camera sees now);
 *  - the height of what stands on it (cars, walls, people, trees), from points above the road;
 *  - the colour of that thing's sides;
 *  - whether our own car has stood on it ([drove]): then nothing stands there, whatever the
 *    depth said (a depth slip on the road, or a car that has since moved on).
 *
 * Points come in from the depth views ([addPoint]). The grid is cut in tiles of [TILE]² cells;
 * tiles near the car keep full sums ([Acc]), tiles left behind are packed ([Packed], 8 bytes a
 * cell) by [retireFar], so a long drive stays small. Saved and loaded as a `.kworld` file by
 * [KWorld]. Pure Kotlin; arrays are made per tile, never per point.
 */
class WorldGrid {
    /** Full sums of one tile while points still come in. */
    class Acc {
        val gr = FloatArray(N); val gg = FloatArray(N); val gb = FloatArray(N); val gw = FloatArray(N)
        /** Weight of the road's colour sums, apart from [gw], the weight of evidence (D117). */
        val gc = FloatArray(N)
        val ur = FloatArray(N); val ug = FloatArray(N); val ub = FloatArray(N); val uw = FloatArray(N)
        val upHits = ShortArray(N)
        val top = FloatArray(N)
        val driven = BooleanArray(N)
    }

    /** One finished tile: what the renderer and the file need. */
    class Packed(
        /** Road colour RGB and how sure (0..255), 4 bytes a cell. */
        val ground: ByteArray = ByteArray(N * 4),
        /** Height of what stands on the cell, centimetres; 0 when nothing does, [DRIVEN] where our car stood. */
        val heightCm: ShortArray = ShortArray(N),
        /** Side colour of that thing, RGB 5-6-5. */
        val side: ShortArray = ShortArray(N),
    )

    private val acc = HashMap<Long, Acc>()
    private val packed = HashMap<Long, Packed>()

    val accTiles: Int get() = acc.size
    val packedTiles: Int get() = packed.size
    var points = 0L; private set

    /**
     * Adds one measured point (world frame, metres; z up from the road) with its colour (0..255)
     * and the distance it was seen from (nearer views count more). [share] (0..1) is how far a road
     * point's colour may count: less beside our car, where its own shade lies (from [WorldBuilder]).
     */
    fun addPoint(x: Float, y: Float, z: Float, r: Int, g: Int, b: Int, seenFrom: Float, share: Float = 1f) {
        val cx = floor(x / CELL).toInt(); val cy = floor(y / CELL).toInt()
        val key = key(Math.floorDiv(cx, TILE), Math.floorDiv(cy, TILE))
        val t = acc[key] ?: open(key)
        val i = Math.floorMod(cy, TILE) * TILE + Math.floorMod(cx, TILE)
        val w = 1f / ((0.5f + seenFrom) * (0.5f + seenFrom))
        if (z > -GROUND_TOL && z < GROUND_TOL) {
            // The colour weighs every view within NEAR_RANGE alike (D117): the road nearer our car is
            // darker (its shade, the lens's fall-off), and with the nearest view winning, each key
            // moment stamped that darker band on the road, chevrons a key apart. How sure the road
            // is, and whether a thing stands there, keep the plain weight.
            val d = 0.5f + max(seenFrom, NEAR_RANGE)
            val wc = share / (d * d)
            t.gr[i] += r * wc; t.gg[i] += g * wc; t.gb[i] += b * wc; t.gc[i] += wc; t.gw[i] += w
        } else if (z > UP_MIN) {
            t.ur[i] += r * w; t.ug[i] += g * w; t.ub[i] += b * w; t.uw[i] += w
            val n = t.upHits[i].toInt()
            // Running 85th percentile of the heights seen: the top of the thing, not its noisy peak.
            t.top[i] = if (n == 0) z else t.top[i] + TOP_STEP * (TOP_Q - if (z < t.top[i]) 1f else 0f)
            if (n < Short.MAX_VALUE) t.upHits[i] = (n + 1).toShort()
        } else return
        points++
    }

    /**
     * Our car stood at ([carX], [carY]) heading [headingDeg]: the cells under its body (less a
     * [DRIVE_MARGIN] all round, for the track's error) are free ground, proven.
     */
    fun drove(carX: Float, carY: Float, headingDeg: Float) {
        val h = Math.toRadians(headingDeg.toDouble())
        val ch = kotlin.math.cos(h).toFloat(); val sh = kotlin.math.sin(h).toFloat()
        val hx = QuadRig.BODY_X - DRIVE_MARGIN; val hy = QuadRig.BODY_Y - DRIVE_MARGIN
        val reach = kotlin.math.sqrt(hx * hx + hy * hy)
        val i0 = floor((carX - reach) / CELL).toInt(); val i1 = floor((carX + reach) / CELL).toInt()
        val j0 = floor((carY - reach) / CELL).toInt(); val j1 = floor((carY + reach) / CELL).toInt()
        for (cy in j0..j1) for (cx in i0..i1) {
            val dx = (cx + 0.5f) * CELL - carX; val dy = (cy + 0.5f) * CELL - carY
            // Into the car frame (QuadRig.toWorld turned back).
            val x = dx * ch - dy * sh; val y = dx * sh + dy * ch
            if (kotlin.math.abs(x) > hx || kotlin.math.abs(y) > hy) continue
            val key = key(Math.floorDiv(cx, TILE), Math.floorDiv(cy, TILE))
            val t = acc[key] ?: open(key)
            t.driven[Math.floorMod(cy, TILE) * TILE + Math.floorMod(cx, TILE)] = true
        }
    }

    /** Packs every open tile farther than [radius] metres from (x, y); returns how many. */
    fun retireFar(x: Float, y: Float, radius: Float): Int {
        val half = TILE * CELL / 2f
        val far = acc.keys.filter { k ->
            val mx = (tx(k) * TILE * CELL + half); val my = (ty(k) * TILE * CELL + half)
            max(kotlin.math.abs(mx - x), kotlin.math.abs(my - y)) - half > radius
        }
        for (k in far) packed[k] = pack(acc.remove(k)!!)
        return far.size
    }

    /** Packs every tile (end of the video). */
    fun finish() {
        for ((k, t) in acc) packed[k] = pack(t)
        acc.clear()
    }

    /** Finished tiles by key ([key]); call [finish] first. */
    fun tiles(): Map<Long, Packed> = packed

    internal fun put(key: Long, p: Packed) { packed[key] = p }

    private fun open(key: Long): Acc {
        val t = Acc()
        // A tile met again (the car came back): start from what was packed, at a low weight.
        packed.remove(key)?.let { unpack(it, t) }
        acc[key] = t
        return t
    }

    private fun pack(t: Acc): Packed {
        val p = Packed()
        for (i in 0 until N) {
            val w = t.gw[i]
            val wc = t.gc[i]
            if (w > 0f && wc > 0f) {
                p.ground[i * 4] = (t.gr[i] / wc).roundToInt().coerceIn(0, 255).toByte()
                p.ground[i * 4 + 1] = (t.gg[i] / wc).roundToInt().coerceIn(0, 255).toByte()
                p.ground[i * 4 + 2] = (t.gb[i] / wc).roundToInt().coerceIn(0, 255).toByte()
                p.ground[i * 4 + 3] = (min(1f, w / SURE_WEIGHT) * 254f + 1f).roundToInt().toByte()
            }
            val solid = t.upHits[i] >= SOLID_HITS && t.uw[i] > SOLID_RATIO * w
            if (t.driven[i]) p.heightCm[i] = DRIVEN
            else if (solid) {
                p.heightCm[i] = (max(t.top[i], MIN_HEIGHT) * 100f).roundToInt().coerceIn(1, Short.MAX_VALUE.toInt()).toShort()
                val uw = t.uw[i]
                p.side[i] = rgb565((t.ur[i] / uw).roundToInt(), (t.ug[i] / uw).roundToInt(), (t.ub[i] / uw).roundToInt())
            }
        }
        return p
    }

    private fun unpack(p: Packed, t: Acc) {
        for (i in 0 until N) {
            val a = p.ground[i * 4 + 3].toInt() and 0xFF
            if (a > 0) {
                val w = (a - 1) / 254f * SURE_WEIGHT * REOPEN_WEIGHT + 1e-4f
                t.gr[i] = (p.ground[i * 4].toInt() and 0xFF) * w
                t.gg[i] = (p.ground[i * 4 + 1].toInt() and 0xFF) * w
                t.gb[i] = (p.ground[i * 4 + 2].toInt() and 0xFF) * w
                t.gw[i] = w
                t.gc[i] = w
            }
            val h = p.heightCm[i].toInt()
            if (h == DRIVEN.toInt()) t.driven[i] = true
            else if (h > 0) {
                val s = p.side[i].toInt() and 0xFFFF
                val w = SURE_WEIGHT * REOPEN_WEIGHT
                t.ur[i] = r565(s) * w; t.ug[i] = g565(s) * w; t.ub[i] = b565(s) * w; t.uw[i] = w
                t.top[i] = h / 100f
                t.upHits[i] = SOLID_HITS.toShort()
            }
        }
    }

    companion object {
        /** Cell size, metres. */
        const val CELL = 0.1f
        /** Cells a tile side (6.4 m). */
        const val TILE = 64
        const val N = TILE * TILE

        /** Points within this height of the road are road. */
        const val GROUND_TOL = 0.12f
        /** Points this high or more stand on the road. */
        const val UP_MIN = 0.25f
        /** A cell holds a thing when it has this many points above the road ... */
        const val SOLID_HITS = 12
        /** ... and they outweigh the road seen there by this share. */
        const val SOLID_RATIO = 0.6f
        const val MIN_HEIGHT = 0.3f
        const val TOP_Q = 0.85f
        const val TOP_STEP = 0.05f
        /** Metres: road views nearer than this all count as if seen from here, for the colour. */
        const val NEAR_RANGE = 4f
        /** Weight at which a cell's road colour counts as sure (about 4 views from 1.5 m). */
        const val SURE_WEIGHT = 1f
        /** A packed tile met again counts as this share of a sure view. */
        const val REOPEN_WEIGHT = 0.5f
        /** [Packed.heightCm] of a cell our car stood on. */
        const val DRIVEN: Short = -1
        /** Metres of the car's outline not counted as driven over, for the track's error. */
        const val DRIVE_MARGIN = 0.15f

        fun key(tx: Int, ty: Int): Long = (tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)
        fun tx(key: Long): Int = (key shr 32).toInt()
        fun ty(key: Long): Int = key.toInt()

        fun rgb565(r: Int, g: Int, b: Int): Short =
            (((r.coerceIn(0, 255) shr 3) shl 11) or ((g.coerceIn(0, 255) shr 2) shl 5) or (b.coerceIn(0, 255) shr 3)).toShort()
        fun r565(s: Int): Int = ((s shr 11) and 31) * 255 / 31
        fun g565(s: Int): Int = ((s shr 5) and 63) * 255 / 63
        fun b565(s: Int): Int = (s and 31) * 255 / 31
    }
}
