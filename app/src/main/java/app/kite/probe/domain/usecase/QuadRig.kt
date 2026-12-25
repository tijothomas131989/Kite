package app.kite.probe.domain.usecase

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The 360° camera rig behind a 2×2 quad video (D88): four fisheye lenses, front top-left,
 * rear top-right, left side bottom-left, right side bottom-right. Lens circles were fitted
 * from the owner's clip (`tools/reality/fit.py`); mounting heights, tilts, turns and roll were
 * then fitted so the cameras agree where they see the same ground (`tools/reality/calib.py`, D89). Pixels are in a 1280×720 frame (each quarter 640×360),
 * so any video of the same 16:9 layout works at any size.
 *
 * Car frame: x right, y forward, z up, metres, origin at the middle of the car on the ground.
 * The GPU view (`RealityGl`) does the same sums per pixel; this copy is for tests and setup.
 */
object QuadRig {
    const val FRAME_W = 1280f
    const val FRAME_H = 720f
    const val QUARTER_W = 640f
    const val QUARTER_H = 360f
    /** Only the part of each lens circle that is sharp enough (px from the centre). */
    const val MAX_RADIUS = 300f
    /** Rays more than this far off a lens axis are not used (radians, 92°). */
    const val MAX_THETA = 1.6057f

    /** Our own car as a box (m): the cameras cannot see through it. */
    const val BODY_X = 0.82f
    const val BODY_Y = 1.83f
    const val BODY_Z0 = 0.15f
    const val BODY_Z1 = 1.55f

    /** The drone flies on an ellipse round the car (m), scaled by the zoom. */
    const val ORBIT_A = 4.5f
    const val ORBIT_B = 10f

    /**
     * What the cameras are painted on (D92): flat ground, and upright walls where the ground
     * ends. A wall stands where depth from motion found something standing up; where nothing
     * was found, on a rounded box [WALL_W] to each side and [WALL_L] ahead and behind, so the
     * road lies flat and keeps its width far ahead (m).
     */
    const val WALL_W = 4.5f
    const val WALL_L = 22f
    /** Farthest wall distance that can be stored (m). */
    const val OBS_FAR = 32f
    /**
     * The lenses darken towards their rim (D122): measured on clips A, B and C from the same ground
     * spot seen by one camera at two angles off its axis, 0.90 at 60°, 0.81 at 75°, 0.68 at 92°
     * (all three clips within 0.02). A pixel θ off the axis (radians) is brightened by
     * exp([LENS_A] θ² + [LENS_B] θ⁴), at most [LENS_MAX]×.
     */
    const val LENS_A = 0.054f
    const val LENS_B = 0.0375f
    const val LENS_MAX = 1.5f

    fun lensGain(theta: Float): Float {
        val t2 = theta * theta
        return min(exp(LENS_A * t2 + LENS_B * t2 * t2), LENS_MAX)
    }

    /** Directions are measured from here (car frame) for the sky and wall memory. */
    const val EYE_Z = 1.0f

    class Cam(
        val name: String,
        val offX: Float, val offY: Float,
        val cx: Float, val cy: Float, val f: Float,
        val px: Float, val py: Float, val pz: Float,
        yawDeg: Float, pitchDeg: Float, rollDeg: Float = 0f,
    ) {
        /** Lens axis, image right and image up, in the car frame. */
        val d = FloatArray(3)
        val r = FloatArray(3)
        val u = FloatArray(3)

        init {
            val y = Math.toRadians(yawDeg.toDouble()); val p = Math.toRadians(pitchDeg.toDouble())
            d[0] = (sin(y) * cos(p)).toFloat(); d[1] = (cos(y) * cos(p)).toFloat(); d[2] = (-sin(p)).toFloat()
            // right = d × up(0,0,1), then up = right × d
            val n = hypot(d[1], d[0])
            val r0 = floatArrayOf(d[1] / n, -d[0] / n, 0f)
            val u0 = floatArrayOf(
                r0[1] * d[2] - r0[2] * d[1],
                r0[2] * d[0] - r0[0] * d[2],
                r0[0] * d[1] - r0[1] * d[0],
            )
            // Roll about the lens axis.
            val ro = Math.toRadians(rollDeg.toDouble()); val cr = cos(ro).toFloat(); val sr = sin(ro).toFloat()
            for (k in 0..2) { r[k] = r0[k] * cr + u0[k] * sr; u[k] = u0[k] * cr - r0[k] * sr }
        }
    }

    val CAMS = arrayOf(
        Cam("front", 0f, 0f, 335.8f, 155.9f, 197f, 0f, 1.85f, 0.60f, 0f, 1.1f, 0.4f),
        Cam("rear", 640f, 0f, 322.0f, 174.3f, 200f, 0f, -1.85f, 1.24f, 176.4f, 29.1f, 1.7f),
        Cam("left", 0f, 360f, 310.4f, 179.2f, 198f, -0.95f, 0.85f, 1.20f, -84.6f, 43.6f, 1.7f),
        Cam("right", 640f, 360f, 323.0f, 175.3f, 198f, 0.95f, 0.85f, 1.32f, 86.2f, 49.1f, 3.9f),
    )

    /**
     * Where camera [c] sees the car-frame point (x, y, z): out[0], out[1] = pixel in the
     * 1280×720 frame, out[2] = angle off the lens axis (rad). False when outside its picture.
     */
    fun project(c: Cam, x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        val vx = x - c.px; val vy = y - c.py; val vz = z - c.pz
        val a = vx * c.r[0] + vy * c.r[1] + vz * c.r[2]
        val b = vx * c.u[0] + vy * c.u[1] + vz * c.u[2]
        val zz = vx * c.d[0] + vy * c.d[1] + vz * c.d[2]
        val th = atan2(hypot(a, b), zz)
        val ph = atan2(b, a)
        val rad = c.f * th
        val qx = c.cx + rad * cos(ph); val qy = c.cy - rad * sin(ph)
        out[0] = qx + c.offX; out[1] = qy + c.offY; out[2] = th
        return th < MAX_THETA && qx >= 1f && qx < QUARTER_W - 2f && qy >= 1f && qy < QUARTER_H - 2f &&
            hypot(qx - c.cx, qy - c.cy) < MAX_RADIUS
    }

    /** True when the line from camera [c] to the point passes through our own car. */
    fun blocked(c: Cam, x: Float, y: Float, z: Float): Boolean {
        val o = floatArrayOf(c.px, c.py, c.pz)
        val dv = floatArrayOf(x - c.px, y - c.py, z - c.pz)
        val lo = floatArrayOf(-BODY_X, -BODY_Y, BODY_Z0)
        val hi = floatArrayOf(BODY_X, BODY_Y, BODY_Z1)
        var tmin = 0f; var tmax = 1f
        for (i in 0..2) {
            if (abs(dv[i]) < 1e-9f) {
                if (o[i] < lo[i] || o[i] > hi[i]) return false
                continue
            }
            val t1 = (lo[i] - o[i]) / dv[i]; val t2 = (hi[i] - o[i]) / dv[i]
            tmin = max(tmin, min(t1, t2)); tmax = min(tmax, max(t1, t2))
        }
        return tmin < tmax - 1e-6f
    }

    /** Car-frame point to the world of the footage track (heading clockwise from +y, degrees). */
    fun toWorld(px: Float, py: Float, carX: Float, carY: Float, headingDeg: Float, out: FloatArray) {
        val h = Math.toRadians(headingDeg.toDouble()); val c = cos(h).toFloat(); val s = sin(h).toFloat()
        out[0] = carX + px * c + py * s
        out[1] = carY - px * s + py * c
    }
}

/**
 * Finds our own car in the quad picture (D88): the pixels that hardly change while the car
 * moves (bonnet, mirrors, doors). Fed the same 640×360 grey frames as [FootageMotion], only
 * while moving. The mask keeps the car's own body off the road in the 3D view.
 * Arrays are made once (rule 7).
 */
class StillPixels {
    private val n = FootageMotion.W * FootageMotion.H
    private val sum = FloatArray(n)
    private val sq = FloatArray(n)
    var frames = 0
        private set

    fun add(gray: ByteArray) {
        for (i in 0 until n) {
            val v = (gray[i].toInt() and 0xFF).toFloat()
            sum[i] += v; sq[i] += v * v
        }
        frames++
    }

    /**
     * 640×360 mask, 255 = our car. Null until enough moving frames. Only the lower part of each
     * quarter counts (the sky can be calm too), then the mask is grown a little so its edge
     * does not leak onto the road.
     */
    fun mask(): ByteArray? {
        if (frames < MIN_FRAMES) return null
        val w = FootageMotion.W; val h = FootageMotion.H
        val m = ByteArray(n)
        val k = 1f / frames
        val qh = h / 2
        for (y in 0 until h) {
            if (y % qh <= qh * 150 / 360) continue
            for (x in 0 until w) {
                val i = y * w + x
                val mean = sum[i] * k
                val varr = sq[i] * k - mean * mean
                if (varr < STILL_STD * STILL_STD) m[i] = 1
            }
        }
        // Close small holes, then grow: max 5, min 3 (the prototype's 9 and 5 at full size).
        return grow(shrink(grow(m, 2), 1), 0).also { for (i in it.indices) if (it[i].toInt() != 0) it[i] = 0xFF.toByte() }
    }

    private fun grow(src: ByteArray, r: Int): ByteArray = morph(src, r, true)
    private fun shrink(src: ByteArray, r: Int): ByteArray = morph(src, r, false)

    private fun morph(src: ByteArray, r: Int, max: Boolean): ByteArray {
        if (r == 0) return src
        val w = FootageMotion.W; val h = FootageMotion.H
        val tmp = ByteArray(n); val out = ByteArray(n)
        for (y in 0 until h) for (x in 0 until w) {
            var v = !max
            for (dx in -r..r) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val on = src[y * w + xx].toInt() != 0
                if (max && on) { v = true; break }
                if (!max && !on) { v = false; break }
            }
            tmp[y * w + x] = if (v) 1 else 0
        }
        for (y in 0 until h) for (x in 0 until w) {
            var v = !max
            for (dy in -r..r) {
                val yy = (y + dy).coerceIn(0, h - 1)
                val on = tmp[yy * w + x].toInt() != 0
                if (max && on) { v = true; break }
                if (!max && !on) { v = false; break }
            }
            out[y * w + x] = if (v) 1 else 0
        }
        return out
    }

    companion object {
        const val MIN_FRAMES = 30
        /** Brightness spread (0..255) below which a pixel counts as part of our car. */
        const val STILL_STD = 9f
    }
}
