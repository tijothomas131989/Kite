package app.kite.probe.domain.usecase

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Which second of the video the world builder does next (D95, REALITY-PLAN V4.1): where the
 * viewer watches first, then ahead of them, then the rest, so the splats come where they are
 * looked at. The video is cut into spans of [spanS] seconds; each is built once. A span is only
 * built once the movement is read past it (the car's pose is needed).
 *
 * The decoder goes on where it is while that is near the viewer (a jump costs a key frame's
 * worth of decoding); when the viewer is elsewhere it jumps to just ahead of them.
 */
class BuildOrder(val durationSec: Float, val spanS: Float = 1f) {
    val spans = max(1, ceil(durationSec / spanS).toInt())
    private val built = BooleanArray(spans)
    var builtCount = 0; private set
    val done: Boolean get() = builtCount == spans

    fun isBuilt(i: Int) = built[i]
    fun spanOf(sec: Float) = (sec / spanS).toInt().coerceIn(0, spans - 1)
    fun startOf(i: Int) = i * spanS
    fun endOf(i: Int) = min((i + 1) * spanS, durationSec)

    fun markBuilt(i: Int) { if (!built[i]) { built[i] = true; builtCount++ } }

    /** The video ended before [i]'s end: the spans from [i] on have no frames left to build. */
    fun markFrom(i: Int) { for (k in i until spans) markBuilt(k) }

    /**
     * The span to build next, or -1 to wait (what is left is not read yet).
     * [at]: the time of the decoder's last frame, or negative before the first. [watch]: the
     * viewer's time. [lead]: how far ahead of the viewer a jump lands (they move on while it
     * builds; 0 when paused). [readTo]: the movement is read to here.
     */
    fun next(at: Float, watch: Float, lead: Float, readTo: Float): Int {
        fun ok(i: Int) = i in 0 until spans && !built[i] && endOf(i) <= readTo + READ_SLACK_S
        if (at >= 0f && at >= watch - LAG_S && at <= watch + AHEAD_S) {
            val c = spanOf(at)
            if (ok(c)) return c
        }
        val here = spanOf(watch)
        val from = spanOf(watch + lead)
        val to = spanOf(watch + AHEAD_S)
        for (i in from..to) if (ok(i)) return i
        for (i in here until from) if (ok(i)) return i
        for (i in to + 1 until spans) if (ok(i)) return i
        for (i in 0 until here) if (ok(i)) return i
        return -1
    }

    companion object {
        /** The decoder goes on where it is while it is at most this far behind the viewer… */
        const val LAG_S = 3f
        /** …or this far ahead; the window of what is built first, seconds. */
        const val AHEAD_S = 40f
        /** The reading's last row may be this short of a span's end. */
        const val READ_SLACK_S = 0.25f
    }
}
