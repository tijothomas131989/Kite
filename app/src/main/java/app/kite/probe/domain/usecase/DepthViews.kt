package app.kite.probe.domain.usecase

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Flat (pinhole) views cut out of the four fisheye cameras, for the depth model (D93,
 * REALITY-PLAN V3.2). The model was trained on ordinary photos and loses its sense of shape on
 * raw fisheye, so each camera gives three straight views, 80° wide, turned −50°, 0° and +50°
 * from its lens axis. Each view also leans by [PITCH] so it shows more road and less of our car.
 *
 * A view's pixel (px, py), row 0 at the top, looks along [DepthView.ray]. Pure maths, no
 * allocation per pixel.
 */
object DepthViews {
    // D107: 256 × 192, the size Kite's own small depth model works at (multiples of 32). Was
    // 280 × 210 for Depth Anything V2 Small (D104) and 364 × 266 before that.
    const val W = 256
    const val H = 192
    const val HFOV_DEG = 80f
    val YAWS = floatArrayOf(-50f, 0f, 50f)

    /** Lean of each camera's views, degrees down (negative: up), in [QuadRig.CAMS] order. */
    val PITCH = floatArrayOf(-3f, -8f, -35f, -35f)

    val ALL: Array<DepthView> = Array(QuadRig.CAMS.size * YAWS.size) { i ->
        val c = i / YAWS.size
        DepthView(c, QuadRig.CAMS[c], YAWS[i % YAWS.size], PITCH[c])
    }
}

class DepthView(val camIndex: Int, val cam: QuadRig.Cam, val yawDeg: Float, val pitchDeg: Float) {
    /** View axis, image right and image up, in the car frame (unit vectors). */
    val d = FloatArray(3)
    val r = FloatArray(3)
    val u = FloatArray(3)

    /** Focal length in view pixels. */
    val fx: Float = DepthViews.W / 2f / tan(Math.toRadians(DepthViews.HFOV_DEG / 2.0)).toFloat()

    init {
        val y = Math.toRadians(yawDeg.toDouble()); val cy = cos(y).toFloat(); val sy = sin(y).toFloat()
        val p = Math.toRadians(pitchDeg.toDouble()); val cp = cos(p).toFloat(); val sp = sin(p).toFloat()
        for (k in 0..2) {
            // Turn right about the lens's up, then lean down about the new right.
            val d1 = cam.d[k] * cy + cam.r[k] * sy
            r[k] = cam.r[k] * cy - cam.d[k] * sy
            d[k] = d1 * cp - cam.u[k] * sp
            u[k] = cam.u[k] * cp + d1 * sp
        }
    }

    /** Unit ray of view pixel (px, py), car frame, into [out]; returns its cosine with the view axis. */
    fun ray(px: Int, py: Int, out: FloatArray): Float {
        val x = (px + 0.5f - DepthViews.W / 2f) / fx
        val y = (py + 0.5f - DepthViews.H / 2f) / fx
        val ox = d[0] + x * r[0] - y * u[0]
        val oy = d[1] + x * r[1] - y * u[1]
        val oz = d[2] + x * r[2] - y * u[2]
        val n = sqrt(ox * ox + oy * oy + oz * oz)
        out[0] = ox / n; out[1] = oy / n; out[2] = oz / n
        return 1f / n
    }

    /**
     * Road pixels to fit the model's scale on: every [stride]-th pixel whose ray meets the road
     * 1.2–9 m from the camera, inside the fisheye picture, not through our own car. Writes pixel
     * indices into [idx] and 1 / (depth along the view axis) into [invZ]; returns how many.
     * Computed once per view; the arrays need room for (W / stride) × (H / stride) entries.
     */
    fun roadPixels(stride: Int, idx: IntArray, invZ: FloatArray): Int {
        val ray = FloatArray(3)
        val pix = FloatArray(3)
        var n = 0
        var py = stride / 2
        while (py < DepthViews.H) {
            var px = stride / 2
            while (px < DepthViews.W) {
                val cosAx = ray(px, py, ray)
                if (ray[2] < -0.05f) {
                    val t = cam.pz / -ray[2]
                    val gx = cam.px + ray[0] * t; val gy = cam.py + ray[1] * t
                    val far = hypot(gx - cam.px, gy - cam.py)
                    val onCar = abs(gx) < 1.0f && abs(gy) < 2.0f
                    if (t < 9f && far > 1.2f && !onCar && QuadRig.project(cam, gx, gy, 0f, pix) &&
                        !QuadRig.blocked(cam, gx, gy, 0.02f) && n < idx.size
                    ) {
                        idx[n] = py * DepthViews.W + px
                        invZ[n] = 1f / (t * cosAx)
                        n++
                    }
                }
                px += stride
            }
            py += stride
        }
        return n
    }
}
