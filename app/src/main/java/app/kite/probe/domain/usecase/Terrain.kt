package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.DemGrid
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The ground's shape around a world build's origin (D84): heights on a grid that is fine near
 * the middle and coarse far out, taken from the map's height data (Copernicus, about 30 m).
 * The GPU draws exactly these triangles, and [at] reads the same surface, so roads, houses,
 * trees and the car all sit on the ground the driver sees.
 *
 * Heights are metres above sea level. The height data is a surface model (it includes trees and
 * roofs), so every point is a small average, which takes the bumps of coconut canopies off roads.
 * Without height data, or where it has holes, the ground stays flat at the nearest known height.
 */
class Terrain(
    /** Grid lines across x and y, metres from the origin, increasing. */
    val xs: FloatArray,
    val ys: FloatArray,
    /** Height at each grid point, row by row (y), [xs].size a row. */
    val z: FloatArray,
    /** True when the heights come from real data (false: a flat stand-in). */
    val real: Boolean,
) {
    val nx: Int get() = xs.size
    val ny: Int get() = ys.size

    /** Ground height at [x], [y] (metres from the origin) on the drawn triangles; clamped at the edge. */
    fun at(x: Float, y: Float): Float {
        val i = cell(xs, x)
        val j = cell(ys, y)
        val fx = ((x - xs[i]) / (xs[i + 1] - xs[i])).coerceIn(0f, 1f)
        val fy = ((y - ys[j]) / (ys[j + 1] - ys[j])).coerceIn(0f, 1f)
        val w = nx
        val a = z[j * w + i]
        val b = z[j * w + i + 1]
        val c = z[(j + 1) * w + i + 1]
        val d = z[(j + 1) * w + i]
        // The same split as the mesh: triangles a-b-c and a-c-d.
        return if (fx >= fy) a + (b - a) * fx + (c - b) * fy else a + (d - a) * fy + (c - d) * fx
    }

    /** Rise over run along the direction ([dx], [dy], a unit vector) across ±[half] metres. */
    fun grade(x: Float, y: Float, dx: Float, dy: Float, half: Float): Float =
        (at(x + dx * half, y + dy * half) - at(x - dx * half, y - dy * half)) / (2 * half)

    /** Unit ground normal at a grid point, into [out] (x, y, z). */
    fun normalAt(i: Int, j: Int, out: FloatArray) {
        val i0 = max(0, i - 1); val i1 = minOf(nx - 1, i + 1)
        val j0 = max(0, j - 1); val j1 = minOf(ny - 1, j + 1)
        val gx = (z[j * nx + i1] - z[j * nx + i0]) / (xs[i1] - xs[i0])
        val gy = (z[j1 * nx + i] - z[j0 * nx + i]) / (ys[j1] - ys[j0])
        val l = sqrt(gx * gx + gy * gy + 1f)
        out[0] = -gx / l; out[1] = -gy / l; out[2] = 1f / l
    }

    /** Unit ground normal anywhere, from small steps either side. */
    fun normal(x: Float, y: Float, out: FloatArray) {
        val gx = (at(x + 2f, y) - at(x - 2f, y)) / 4f
        val gy = (at(x, y + 2f) - at(x, y - 2f)) / 4f
        val l = sqrt(gx * gx + gy * gy + 1f)
        out[0] = -gx / l; out[1] = -gy / l; out[2] = 1f / l
    }

    companion object {
        /** Fine cells out to this distance, then coarse ones to [RANGE]. */
        const val NEAR = 1200f
        const val NEAR_STEP = 30f
        const val FAR_STEP = 150f
        const val RANGE = 3000f
        /** Each height is the average over ±this many metres (3 × 3 samples). */
        const val BLUR = 25f

        /** Grid lines from −[RANGE] to +[RANGE]: [NEAR_STEP] apart inside ±[NEAR], [FAR_STEP] outside. */
        fun axis(): FloatArray {
            val out = ArrayList<Float>()
            var t = -RANGE
            while (t < -NEAR - 1e-3f) { out += t; t += FAR_STEP }
            t = -NEAR
            while (t < NEAR - 1e-3f) { out += t; t += NEAR_STEP }
            t = NEAR
            while (t < RANGE + 1e-3f) { out += t; t += FAR_STEP }
            return out.toFloatArray()
        }

        /** Flat ground at height 0 (no height data). */
        fun flat(): Terrain {
            val a = floatArrayOf(-RANGE, RANGE)
            return Terrain(a, a.copyOf(), FloatArray(4), real = false)
        }

        /** The ground around ([ox], [oy]) in the map's projection, from [grid] (null: flat). */
        fun build(grid: DemGrid?, proj: LocalProjection, ox: Float, oy: Float): Terrain {
            if (grid == null) return flat()
            val xs = axis()
            val ys = xs.copyOf()
            return sampled(xs, ys) { x, y -> Ground.heightM(grid, proj.lat(oy + y), proj.lon(ox + x)) }
        }

        /**
         * Heights from [height] (null where unknown), each the average of 3 × 3 samples ±[BLUR] m;
         * holes filled from the nearest known point in the row, then in the column. All unknown: flat.
         */
        fun sampled(xs: FloatArray, ys: FloatArray, height: (Float, Float) -> Float?): Terrain {
            val w = xs.size; val h = ys.size
            val z = FloatArray(w * h)
            var known = 0
            for (j in 0 until h) for (i in 0 until w) {
                var s = 0f; var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val v = height(xs[i] + dx * BLUR, ys[j] + dy * BLUR) ?: continue
                    s += v; n++
                }
                z[j * w + i] = if (n > 0) s / n else Float.NaN
                if (n > 0) known++
            }
            if (known == 0) return flat()
            if (known < w * h) fill(z, w, h)
            return Terrain(xs, ys, z, real = true)
        }

        private fun fill(z: FloatArray, w: Int, h: Int) {
            for (j in 0 until h) fillLine(z, j * w, 1, w)
            for (i in 0 until w) fillLine(z, i, w, h)
            var s = 0.0; var n = 0
            for (v in z) if (!v.isNaN()) { s += v; n++ }
            val mean = if (n > 0) (s / n).toFloat() else 0f
            for (k in z.indices) if (z[k].isNaN()) z[k] = mean
        }

        /** Fills holes in one line (start, stride, count) from the nearest known value. */
        private fun fillLine(z: FloatArray, start: Int, stride: Int, count: Int) {
            var last = Float.NaN
            var lastAt = -1
            val nearest = FloatArray(count) { Float.NaN }
            val dist = IntArray(count) { Int.MAX_VALUE }
            for (k in 0 until count) {
                val v = z[start + k * stride]
                if (!v.isNaN()) { last = v; lastAt = k } else if (lastAt >= 0) { nearest[k] = last; dist[k] = k - lastAt }
            }
            last = Float.NaN; lastAt = -1
            for (k in count - 1 downTo 0) {
                val v = z[start + k * stride]
                if (!v.isNaN()) { last = v; lastAt = k } else if (lastAt >= 0 && lastAt - k < dist[k]) { nearest[k] = last; dist[k] = lastAt - k }
            }
            for (k in 0 until count) if (z[start + k * stride].isNaN() && !nearest[k].isNaN()) z[start + k * stride] = nearest[k]
        }

        private fun cell(axis: FloatArray, v: Float): Int {
            var lo = 0; var hi = axis.size - 2
            if (v <= axis[0]) return 0
            if (v >= axis[hi]) return hi
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (axis[mid] <= v) lo = mid else hi = mid - 1
            }
            return lo
        }
    }
}
