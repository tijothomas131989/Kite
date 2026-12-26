package app.kite.probe.domain.usecase

import kotlin.math.abs

/**
 * Metric scale for the depth model (D93, REALITY-PLAN V3.2). The model gives relative inverse
 * depth: disparity = s / z + b, with s and b unknown for every picture. Where a pixel shows the
 * road, its true depth z is known from the camera's height, so on road pixels disparity is a
 * straight line in 1 / z. Things standing on the road (cars, walls, people) are nearer than the
 * road behind them, so they sit above that line: the road is the largest set of pixels on one
 * line with a positive slope. Found by RANSAC (random pairs, a fixed seed, so the same picture
 * always gives the same answer), then refined by least squares on the agreeing pixels.
 *
 * Arrays are made once; [fit] allocates nothing.
 */
class RoadScale(capacity: Int) {
    var s = 0f; private set
    var b = 0f; private set

    /** Share of the candidate pixels on the road line (0..1). */
    var agree = 0f; private set

    /** Median distance from the line, as a share of the median disparity (smaller is better). */
    var spread = 0f; private set

    private val keep = BooleanArray(capacity)
    private val best = BooleanArray(capacity)
    private val dev = FloatArray(capacity)
    private var seed = 1L

    /**
     * Fits the road line through ([invZ][i], disparity at [idx][i]) for i < [n]. True when found,
     * with [s] > 0 and at least [MIN_AGREE] of the pixels on it.
     */
    fun fit(disp: FloatArray, idx: IntArray, invZ: FloatArray, n: Int): Boolean {
        s = 0f; b = 0f; agree = 0f; spread = 0f
        if (n < MIN_PIXELS) return false
        // Tolerance: 3 % of the disparity range (5th to 95th percentile), from a coarse sort-free estimate.
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (i in 0 until n) { val v = disp[idx[i]]; if (v < lo) lo = v; if (v > hi) hi = v }
        val tol = TOL * (hi - lo + 1e-6f)
        seed = SEED
        var bestCount = 0
        repeat(TRIES) {
            val i = next(n); val j = next(n)
            val dz = invZ[i] - invZ[j]
            if (abs(dz) < MIN_DZ) return@repeat
            val ss = (disp[idx[i]] - disp[idx[j]]) / dz
            if (ss <= 0f) return@repeat
            val bb = disp[idx[i]] - ss * invZ[i]
            var c = 0
            for (k in 0 until n) if (abs(disp[idx[k]] - (ss * invZ[k] + bb)) < tol) c++
            if (c > bestCount) {
                bestCount = c
                for (k in 0 until n) best[k] = abs(disp[idx[k]] - (ss * invZ[k] + bb)) < tol
            }
        }
        if (bestCount < MIN_AGREE * n) return false
        System.arraycopy(best, 0, keep, 0, n)
        var ss = 0f; var bb = 0f
        repeat(REFINE) {
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0; var m = 0
            for (k in 0 until n) if (keep[k]) {
                val x = invZ[k].toDouble(); val y = disp[idx[k]].toDouble()
                sx += x; sy += y; sxx += x * x; sxy += x * y; m++
            }
            val den = m * sxx - sx * sx
            if (m < 2 || abs(den) < 1e-12) return false
            ss = ((m * sxy - sx * sy) / den).toFloat()
            bb = ((sy - ss * sx) / m).toFloat()
            for (k in 0 until n) keep[k] = abs(disp[idx[k]] - (ss * invZ[k] + bb)) < tol
        }
        if (ss <= 0f) return false
        var m = 0
        for (k in 0 until n) if (keep[k]) { dev[m] = abs(disp[idx[k]] - (ss * invZ[k] + bb)); m++ }
        if (m < MIN_AGREE * n) return false
        val medDev = median(dev, m)
        var q = 0
        for (k in 0 until n) if (keep[k]) { dev[q] = disp[idx[k]]; q++ }
        val medDisp = median(dev, q)
        s = ss; b = bb
        agree = m.toFloat() / n
        spread = medDev / maxOf(abs(medDisp), 1e-6f)
        return true
    }

    /**
     * Metric depth along the view axis for a disparity, from the last [fit]; 0 when the pixel is
     * farther than [maxZ] metres (or at the sky, where disparity is at or below the offset).
     */
    fun depth(disparity: Float, maxZ: Float = MAX_Z): Float {
        val iz = (disparity - b) / s
        return if (s > 0f && iz > 1f / maxZ) 1f / iz else 0f
    }

    private fun next(n: Int): Int {
        // xorshift64*: fixed seed, no allocation.
        seed = seed xor (seed shl 13); seed = seed xor (seed ushr 7); seed = seed xor (seed shl 17)
        return ((seed ushr 1) % n).toInt()
    }

    /** Median of the first [n] values of [a] (reorders them). */
    private fun median(a: FloatArray, n: Int): Float {
        if (n <= 0) return 0f
        var lo = 0; var hi = n - 1; val k = n / 2
        while (lo < hi) {
            val p = a[(lo + hi) ushr 1]
            var i = lo; var j = hi
            while (i <= j) {
                while (a[i] < p) i++
                while (a[j] > p) j--
                if (i <= j) { val t = a[i]; a[i] = a[j]; a[j] = t; i++; j-- }
            }
            if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
        }
        return a[k]
    }

    companion object {
        const val TRIES = 200
        const val REFINE = 2
        const val TOL = 0.03f
        const val MIN_DZ = 0.05f
        const val MIN_AGREE = 0.2f
        const val MIN_PIXELS = 200
        const val MAX_Z = 40f
        private const val SEED = 0x1E3779B97F4A7C15L
    }
}
