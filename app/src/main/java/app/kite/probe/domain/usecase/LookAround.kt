package app.kite.probe.domain.usecase

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * The real view (D136): looking out from the car in any direction, as a camera would, with the
 * lens's curve taken out. One camera fills the picture, so nothing is stitched, bent or guessed;
 * the next one takes over as the view turns. Angles in degrees: [yaw] clockwise from ahead.
 */
object LookAround {
    const val FOV_DEG = 85f
    const val MIN_FOV_DEG = 45f
    const val MAX_FOV_DEG = 90f

    /** Lean down looking ahead or back, and more to the sides: the mirror cameras hardly see above level. */
    private const val PITCH_ENDS = 4f
    private const val PITCH_SIDES = 25f

    /** Where each camera of [QuadRig.CAMS] takes over, clockwise: front, right, rear, left. */
    private val FROM = floatArrayOf(-55f, 55f, 128f, 232f)
    private val ORDER = intArrayOf(0, 3, 1, 2)

    /** Half the turn over which one picture fades into the next. */
    private const val FADE_DEG = 2f

    /** Never taller than this from the middle to the top, however tall the screen. */
    private val MAX_HALF_UP = tan(Math.toRadians(32.0)).toFloat()

    fun pitchDown(yaw: Float): Float {
        // Degrees off straight ahead or straight back. The tail lens reaches less far round than the
        // front one (the widest gap is rear to left), so looking back the lean starts sooner.
        val a = abs(((yaw % 360f) + 540f) % 360f - 180f)
        val t = if (a <= 90f) ((a - 38f) / 14f).coerceIn(0f, 1f) else ((180f - a - 28f) / 14f).coerceIn(0f, 1f)
        return PITCH_ENDS + (PITCH_SIDES - PITCH_ENDS) * t * t * (3f - 2f * t)
    }

    /** How much of the picture each camera of [QuadRig.CAMS] is, looking [yaw]; [out] (4) sums to 1. */
    fun weights(yaw: Float, out: FloatArray) {
        out.fill(0f)
        // 0..360 from where the front camera takes over.
        val a = ((yaw - FROM[0]) % 360f + 360f) % 360f
        for (k in 0 until 4) {
            val from = FROM[k] - FROM[0]
            val to = if (k < 3) FROM[k + 1] - FROM[0] else 360f
            if (a < from || a >= to) continue
            val into = a - from
            val left = to - a
            val cam = ORDER[k]
            out[cam] = 1f
            if (into < FADE_DEG) {
                out[cam] = 0.5f + 0.5f * into / FADE_DEG
                out[ORDER[(k + 3) % 4]] = 1f - out[cam]
            } else if (left < FADE_DEG) {
                out[cam] = 0.5f + 0.5f * left / FADE_DEG
                out[ORDER[(k + 1) % 4]] = 1f - out[cam]
            }
            return
        }
    }

    /**
     * The view's axes in the car frame into [out] (9): forward, right, up; and half its size at
     * unit distance into [half] (2), for a picture [aspect] wide to 1 high.
     */
    fun frame(yaw: Float, fov: Float, aspect: Float, out: FloatArray, half: FloatArray) {
        val y = Math.toRadians(yaw.toDouble())
        val p = Math.toRadians(pitchDown(yaw).toDouble())
        out[0] = (sin(y) * cos(p)).toFloat(); out[1] = (cos(y) * cos(p)).toFloat(); out[2] = (-sin(p)).toFloat()
        out[3] = cos(y).toFloat(); out[4] = (-sin(y)).toFloat(); out[5] = 0f
        out[6] = (sin(y) * sin(p)).toFloat(); out[7] = (cos(y) * sin(p)).toFloat(); out[8] = cos(p).toFloat()
        val wide = tan(Math.toRadians(fov / 2.0)).toFloat()
        half[1] = min(wide / aspect, MAX_HALF_UP)
        half[0] = half[1] * aspect
    }
}
