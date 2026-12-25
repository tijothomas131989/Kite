package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * The measured shape of the surround view's surface (D131): for each of [BINS] directions round
 * our car, how far out the nearest standing thing is, from the depth model's flat views. The
 * view keeps the road flat up to there and stands the picture up from there; where nothing
 * stands it keeps the fixed bowl. Pure maths; arrays are made once (rule 7).
 */
class SurroundShape {
    // What each flat view last saw, as points in the track's world, so the car can move on.
    private val wx = Array(SLOTS) { FloatArray(MAX_POINTS) }
    private val wy = Array(SLOTS) { FloatArray(MAX_POINTS) }
    private val count = IntArray(SLOTS)
    private val seenAt = FloatArray(SLOTS)

    private val bin = Array(BINS) { FloatArray(SLOTS * MAX_POINTS) }
    private val binN = IntArray(BINS)
    private val raw = FloatArray(BINS)
    private val filled = FloatArray(BINS)
    private val r = FloatArray(BINS)
    private val g = FloatArray(BINS)

    fun clear() = count.fill(0)

    /** View [slot] saw [n] standing points ([points]: x, y pairs, car frame) with the car at this pose. */
    fun put(slot: Int, points: FloatArray, n: Int, carX: Float, carY: Float, headingDeg: Float, atSec: Float) {
        val h = Math.toRadians(headingDeg.toDouble()); val c = cos(h).toFloat(); val s = sin(h).toFloat()
        val m = minOf(n, MAX_POINTS)
        for (i in 0 until m) {
            val x = points[2 * i]; val y = points[2 * i + 1]
            wx[slot][i] = carX + x * c + y * s
            wy[slot][i] = carY - x * s + y * c
        }
        count[slot] = m
        seenAt[slot] = atSec
    }

    /**
     * The shape round the car at this pose into [out]: for direction i (clockwise from straight
     * ahead, i + ½ of [BINS]) out[2i] = metres from our car's side to where the surface stands
     * up, out[2i + 1] = how sure something stands there (0: nothing, the fixed bowl).
     */
    fun profile(carX: Float, carY: Float, headingDeg: Float, nowSec: Float, out: FloatArray) {
        val h = Math.toRadians(headingDeg.toDouble()); val c = cos(h).toFloat(); val s = sin(h).toFloat()
        binN.fill(0)
        for (slot in 0 until SLOTS) {
            if (abs(nowSec - seenAt[slot]) > KEEP_S) continue
            for (i in 0 until count[slot]) {
                val dx = wx[slot][i] - carX; val dy = wy[slot][i] - carY
                val x = dx * c - dy * s
                val y = dx * s + dy * c
                var turn = atan2(x, y) / TAU
                if (turn < 0f) turn += 1f
                val b = (turn * BINS).toInt().coerceIn(0, BINS - 1)
                bin[b][binN[b]++] = boxDistance(x, y)
            }
        }
        // The nearest thing, but not a lone stray pixel: the second nearest, or the 20th percentile.
        for (b in 0 until BINS) {
            val n = binN[b]
            raw[b] = if (n >= 2) {
                bin[b].sort(0, n)
                bin[b][if (n < 8) 1 else n / 5]
            } else Float.NaN
        }
        // Small gaps between two found directions are the same thing.
        raw.copyInto(filled)
        for (i in 0 until BINS) {
            if (raw[i].isNaN()) continue
            var n = 1
            while (n <= MAX_GAP && raw[(i + n) % BINS].isNaN()) n++
            val j = (i + n) % BINS
            if (n in 2..MAX_GAP && !raw[j].isNaN()) {
                for (k in 1 until n) filled[(i + k) % BINS] = raw[i] + (raw[j] - raw[i]) * k / n
            }
        }
        for (i in 0 until BINS) {
            var d = filled[i]
            if (!d.isNaN()) {
                val a = filled[(i + BINS - 1) % BINS]; val z = filled[(i + 1) % BINS]
                d = if (!a.isNaN() && !z.isNaN()) max(minOf(a, d), minOf(max(a, d), z))
                else minOf(d, if (a.isNaN()) d else a, if (z.isNaN()) d else z)
            }
            val open = d.isNaN() || d > OPEN_M
            r[i] = if (open) 0f else max(d - MARGIN_M, NEAR_M)
            g[i] = if (open) 0f else 1f
        }
        // Round the corners, so the surface has no steps between directions. Distances are
        // averaged over the found directions only, so a narrow thing is not pushed outward.
        repeat(SMOOTH) { smooth(r); smooth(g) }
        for (i in 0 until BINS) {
            out[2 * i] = if (g[i] > 0f) r[i] / g[i] else FLAT_M
            out[2 * i + 1] = g[i]
        }
    }

    private fun smooth(a: FloatArray) {
        val first = a[0]
        var before = a[BINS - 1]
        for (i in 0 until BINS) {
            val here = a[i]
            a[i] = (before + 2f * here + if (i == BINS - 1) first else a[i + 1]) / 4f
            before = here
        }
    }

    companion object {
        const val BINS = 64
        /** One slot for each flat view ([DepthViews.ALL]). */
        const val SLOTS = 12
        /** Points a view can give: one for every [StandingFinder.COL_STEP]th column. */
        const val MAX_POINTS = (DepthViews.W + StandingFinder.COL_STEP - 2) / StandingFinder.COL_STEP
        /** The road stays flat this far out where nothing stands, m. */
        const val FLAT_M = 3f
        /** …and never stands up nearer to our car's sides than this, m. */
        const val NEAR_M = 0.6f
        /** It starts to stand up this far before the thing, m. */
        const val MARGIN_M = 0.15f
        /** Things farther than this do not change the shape, m. */
        const val OPEN_M = 8f
        /** Distances go to the GPU as shares of this, m. */
        const val PROFILE_M = 10f
        /** What a view saw counts for this long, seconds of video. */
        const val KEEP_S = 3f
        private const val MAX_GAP = 4
        private const val SMOOTH = 2
        private const val TAU = (2.0 * Math.PI).toFloat()

        /** How far (x, y), car frame, is from our car's sides seen from above, m. */
        fun boxDistance(x: Float, y: Float): Float =
            hypot(max(abs(x) - QuadRig.BODY_X, 0f), max(abs(y) - QuadRig.BODY_Y, 0f))
    }
}

/**
 * The standing things in one flat view's depth (D131): for every few columns, the nearest run of
 * pixels well above the road at about one distance. One thread at a time.
 */
class StandingFinder {
    private val rows = DepthViews.H / ROW_STEP
    private val up = BooleanArray(rows)
    private val dist = FloatArray(rows)
    private val x = FloatArray(rows)
    private val y = FloatArray(rows)
    private val ray = FloatArray(3)

    /**
     * [disp]: the model's picture of view [v], made metric by [fit]; [rgba]: the view itself
     * (alpha 0: nothing seen there). Writes x, y pairs (car frame, m) into [out] (room for
     * 2 × [SurroundShape.MAX_POINTS]); returns how many points.
     */
    fun find(v: DepthView, disp: FloatArray, fit: RoadScale, rgba: ByteBuffer, out: FloatArray): Int {
        var found = 0
        var col = 1
        while (col < DepthViews.W) {
            for (k in 0 until rows) {
                val i = k * ROW_STEP * DepthViews.W + col
                up[k] = false
                if (rgba.get(i * 4 + 3).toInt() == 0) continue
                val z = fit.depth(disp[i])
                if (z <= 0f) continue
                val range = z / max(v.ray(col, k * ROW_STEP, ray), 1e-3f)
                val px = v.cam.px + ray[0] * range
                val py = v.cam.py + ray[1] * range
                val height = v.cam.pz + ray[2] * range
                val d = SurroundShape.boxDistance(px, py)
                dist[k] = d; x[k] = px; y[k] = py
                up[k] = height > MIN_HEIGHT && height < MAX_HEIGHT && d > MIN_DIST && d < MAX_DIST
            }
            var run = 0
            var best = -1
            for (k in 0 until rows) {
                run = when {
                    !up[k] -> 0
                    run == 0 -> 1
                    abs(dist[k] - dist[k - 1]) < 0.25f * dist[k - 1] + 0.15f -> run + 1
                    else -> 1
                }
                if (run >= RUN) {
                    val mid = k - run / 2
                    if (best < 0 || dist[mid] < dist[best]) best = mid
                }
            }
            if (best >= 0) {
                out[2 * found] = x[best]; out[2 * found + 1] = y[best]
                found++
            }
            col += COL_STEP
        }
        return found
    }

    companion object {
        const val COL_STEP = 3
        const val ROW_STEP = 2
        /** Pixels in a row (every [ROW_STEP]th) before they count as a thing. */
        const val RUN = 4
        const val MIN_HEIGHT = 0.35f
        const val MAX_HEIGHT = 2.2f
        const val MIN_DIST = 0.15f
        const val MAX_DIST = 9f
    }
}
