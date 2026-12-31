package app.kite.probe.domain.usecase

import kotlin.math.hypot

/**
 * The dots the owner adds inside a camera's picture (D175), as a smooth bend of where that picture
 * is read: where the corner dots' placing reads pixel p, p + shift(p) is read instead. The shift is
 * exactly what is asked at every point given, and fades out within [REACH] pixels of them, so a dot
 * changes only the picture round it, and moving one never moves what another holds.
 *
 * A sum of Wendland's C2 bumps, one a point: positive definite, so there is always one answer.
 */
class PinWarp private constructor(
    private val px: FloatArray,
    private val py: FloatArray,
    private val wx: DoubleArray,
    private val wy: DoubleArray,
) {
    /** The shift at pixel ([x], [y]) of the 640×360 picture, into [out] (x, y). */
    fun shift(x: Float, y: Float, out: FloatArray) {
        var sx = 0.0
        var sy = 0.0
        for (k in px.indices) {
            val f = bump(hypot(x - px[k], y - py[k]) / REACH)
            sx += f * wx[k]
            sy += f * wy[k]
        }
        out[0] = sx.toFloat()
        out[1] = sy.toFloat()
    }

    /** The shift at every node of the shader's grid, two numbers a node, row by row from [offset]. */
    fun bake(out: FloatArray, offset: Int) {
        val s = FloatArray(2)
        for (j in 0 until ROWS) {
            for (i in 0 until COLS) {
                shift((X0 + i * STEP).toFloat(), (Y0 + j * STEP).toFloat(), s)
                val at = offset + (j * COLS + i) * 2
                out[at] = s[0]
                out[at + 1] = s[1]
            }
        }
    }

    companion object {
        /** A camera takes this many dots besides its corner dots: added ones and moved outline ones. */
        const val MAX_PINS = 24
        /** How far from a dot the picture still bends, pixels of the camera's 640×360. */
        const val REACH = 240f
        /** Two dots nearer than this in the camera's picture cannot both be held. */
        const val APART = 6f
        /**
         * The grid the shader reads: a node every [STEP] pixels from ([X0], [Y0]), [COLS] × [ROWS]
         * a camera. It reaches well past the 640×360 picture, as far as a lens looks, so a dot can
         * pull the picture beyond its old edge (D179).
         */
        const val STEP = 8
        const val X0 = -160
        const val Y0 = -200
        const val COLS = 121
        const val ROWS = 96
        /** Numbers of one camera's grid. */
        const val FLOATS = COLS * ROWS * 2
        /** The bent picture keeps at least this much of its size everywhere; less is a fold. */
        const val MIN_KEPT = 0.15f

        private fun bump(r: Float): Double {
            if (r >= 1f) return 0.0
            val a = 1.0 - r
            return a * a * a * a * (4.0 * r + 1.0)
        }

        /**
         * The warp with shift ([sx], [sy])[k] at pixel ([x], [y])[k]; null when two of the points
         * are one.
         */
        fun through(x: FloatArray, y: FloatArray, sx: FloatArray, sy: FloatArray): PinWarp? {
            val n = x.size
            val a = Array(n) { i -> DoubleArray(n) { j -> bump(hypot(x[i] - x[j], y[i] - y[j]) / REACH) } }
            // Cholesky: the matrix is symmetric and positive definite.
            val l = Array(n) { DoubleArray(n) }
            for (i in 0 until n) {
                for (j in 0..i) {
                    var v = a[i][j]
                    for (k in 0 until j) v -= l[i][k] * l[j][k]
                    if (i == j) {
                        if (v <= 1e-9) return null
                        l[i][i] = kotlin.math.sqrt(v)
                    } else {
                        l[i][j] = v / l[j][j]
                    }
                }
            }
            fun solve(b: FloatArray): DoubleArray {
                val w = DoubleArray(n) { b[it].toDouble() }
                for (i in 0 until n) {
                    for (k in 0 until i) w[i] -= l[i][k] * w[k]
                    w[i] /= l[i][i]
                }
                for (i in n - 1 downTo 0) {
                    for (k in i + 1 until n) w[i] -= l[k][i] * w[k]
                    w[i] /= l[i][i]
                }
                return w
            }
            return PinWarp(x.copyOf(), y.copyOf(), solve(sx), solve(sy))
        }

        /** True when the grid holds pixel ([x], [y]). */
        fun covers(x: Float, y: Float) = x >= X0 && x <= X0 + (COLS - 1) * STEP && y >= Y0 && y <= Y0 + (ROWS - 1) * STEP

        /** A baked grid's shift at pixel ([x], [y]), as the shader's texture read gives it. */
        fun sample(grid: FloatArray, offset: Int, x: Float, y: Float, out: FloatArray) {
            val gx = ((x - X0) / STEP).coerceIn(0f, COLS - 1f)
            val gy = ((y - Y0) / STEP).coerceIn(0f, ROWS - 1f)
            val i = gx.toInt().coerceAtMost(COLS - 2)
            val j = gy.toInt().coerceAtMost(ROWS - 2)
            val fx = gx - i
            val fy = gy - j
            for (k in 0..1) {
                val at = offset + (j * COLS + i) * 2 + k
                val top = grid[at] * (1f - fx) + grid[at + 2] * fx
                val low = grid[at + COLS * 2] * (1f - fx) + grid[at + COLS * 2 + 2] * fx
                out[k] = top * (1f - fy) + low * fy
            }
        }

        /**
         * True when a baked grid folds the picture (or nearly) where it shows: some piece of it
         * would show twice, or back to front. Where it shows is within [radius] of the lens centre
         * ([cx], [cy]), before the bend or after it.
         */
        fun folds(grid: FloatArray, offset: Int, cx: Float, cy: Float, radius: Float): Boolean {
            for (j in 0 until ROWS - 1) {
                for (i in 0 until COLS - 1) {
                    val at = offset + (j * COLS + i) * 2
                    val x = X0 + (i + 0.5f) * STEP
                    val y = Y0 + (j + 0.5f) * STEP
                    if (hypot(x - cx, y - cy) > radius && hypot(x + grid[at] - cx, y + grid[at + 1] - cy) > radius) continue
                    val right = at + 2
                    val down = at + COLS * 2
                    val dxx = 1f + (grid[right] - grid[at]) / STEP
                    val dyx = (grid[right + 1] - grid[at + 1]) / STEP
                    val dxy = (grid[down] - grid[at]) / STEP
                    val dyy = 1f + (grid[down + 1] - grid[at + 1]) / STEP
                    if (dxx * dyy - dxy * dyx < MIN_KEPT) return true
                }
            }
            return false
        }
    }
}
