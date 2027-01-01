package app.kite.probe.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.OrbitView
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.footage.FrameDecoder
import app.kite.probe.log.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield

/**
 * What the result player is asked to show: the video from [seekMs] (taken anew when [seekNo]
 * changes), playing or not, placed by [rig], from above in [view] or on the 3D bowl from [orbit],
 * in a picture shaped [width] × [height].
 */
internal data class PlayerAsk(
    val rig: ManualAlign.Rig? = null,
    val bowl: Boolean = false,
    val view: TopView? = null,
    val orbit: OrbitView = OrbitView(),
    val width: Int = 0,
    val height: Int = 0,
    val playing: Boolean = false,
    val seekMs: Long = 0,
    val seekNo: Int = 0,
)

/** The result is drawn at most this wide, and scaled up: it is drawn anew for every frame. */
private const val PLAYER_MAX_W = 640
/** The most video passed over without drawing between two pictures, seconds. */
/** While playing, how much of a frame's colour matching is taken, as the 3D views ease it. */
private const val PLAYING_EASE = 0.12f
private const val MAX_SKIP_S = 0.5

/**
 * The editor's second view (D185): the video playing, placed by the dots as they stand, drawn as
 * the editor draws but with nothing laid over it. Runs until cancelled, on [renderer]'s thread,
 * and always shows the latest [ask]. [into] gives the bitmap to draw in, [show] takes it drawn;
 * [at] is told the video's time, [ended] that it has played out, [failed] why nothing shows.
 */
internal suspend fun playResult(
    context: Context,
    uri: Uri,
    mask: ByteArray,
    renderer: AlignRenderer,
    ask: MutableStateFlow<PlayerAsk>,
    into: (Int, Int) -> Bitmap,
    show: (Bitmap) -> Unit,
    at: (Long) -> Unit,
    ended: () -> Unit,
    failed: (String) -> Unit,
) = renderer.onDrawingThread {
    var video: AlignRenderer.Video? = null
    var decoder: FrameDecoder? = null
    try {
        video = renderer.video(mask) ?: return@onDrawingThread failed(renderer.failure ?: "no drawing")
        val d = FrameDecoder(context, uri, video).also { decoder = it }
        val last = if (d.durationSec > 0.5f) d.durationSec - 0.2 else Double.MAX_VALUE

        suspend fun draw(a: PlayerAsk) {
            val rig = a.rig ?: return
            if (a.width <= 0 || a.height <= 0) return
            val scale = minOf(1f, PLAYER_MAX_W.toFloat() / a.width)
            val w = (a.width * scale).toInt().coerceAtLeast(16)
            val h = (a.height * scale).toInt().coerceAtLeast(16)
            val lens = if (a.bowl) a.orbit.pinhole(w.toFloat(), h.toFloat()) else null
            val view = a.view
            if (lens == null && view == null) return
            val picture = into(w, h)
            val shot = AlignShot(rig, 0b1111, 0, view = view?.copy(mpp = view.mpp / scale), lens = lens, ease = if (a.playing) PLAYING_EASE else 1f)
            if (renderer.draw(shot, picture)) show(picture) else renderer.failure?.let(failed)
        }

        var seekNo = -1
        var drawn: PlayerAsk? = null
        /** The video's time of the picture on show, seconds. */
        var sec = 0.0
        // The clock of the play now running: video time [from] at real time [started].
        var from = 0.0
        var started = 0L
        var running = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val a = ask.value
            if (a.seekNo != seekNo) {
                seekNo = a.seekNo
                val to = (a.seekMs / 1000.0).coerceIn(0.0, last)
                d.seekTo(to.toFloat())
                var got = d.next(null, notBefore = to - 0.04)
                if (got < 0) {
                    // A short or cut-off video: the first frame after the key frame before it.
                    d.seekTo(to.toFloat())
                    got = d.next(null)
                }
                if (got >= 0) sec = got else failed("This moment of the video could not be read.")
                drawn = null
                running = false
            }
            if (a.playing) {
                if (!running) {
                    from = sec
                    started = System.nanoTime()
                    running = true
                }
                // Frames the clock has passed are not drawn, so the video keeps its own speed. A device
                // too slow for that plays slower: it never skips more at once, or it would fall ever
                // further behind and stop showing anything.
                var due = from + (System.nanoTime() - started) / 1e9
                if (due > sec + MAX_SKIP_S) {
                    due = sec + MAX_SKIP_S
                    from = due
                    started = System.nanoTime()
                }
                val got = d.next(null, notBefore = due - 0.02)
                if (got < 0) {
                    ask.update { it.copy(playing = false) }
                    running = false
                    ended()
                    continue
                }
                sec = got
                draw(a)
                drawn = a
                at((got * 1000).toLong())
                val wait = ((got - from) * 1000).toLong() - (System.nanoTime() - started) / 1_000_000
                if (wait > 0) delay(wait) else yield()
            } else {
                running = false
                if (a != drawn) {
                    draw(a)
                    drawn = a
                    at((sec * 1000).toLong())
                } else {
                    ask.first { it != a }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.i("align", "Result player off: ${e.javaClass.simpleName}: ${e.message}")
        failed("The video could not be played here.")
    } finally {
        decoder?.close()
        video?.close()
    }
}
