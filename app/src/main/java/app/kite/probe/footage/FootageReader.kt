package app.kite.probe.footage

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.StillPixels
import app.kite.probe.log.AppLog

/**
 * Reads a 360° video frame by frame (D86): Android's own decoder, no library. Each frame is
 * drawn into a GPU texture and read back as 640×360 grey ([GlFrames], D93), handed to
 * [FootageMotion]; the movement goes into a [FootageTrack]. Nothing leaves the device; the
 * video is only read.
 *
 * Buffers are made once per video, not per frame (rule 7).
 */
object FootageReader {
    class Info(val width: Int, val height: Int, val durationSec: Float, val mime: String)

    /** Video size and length, or null when it has no video Android can decode. */
    fun info(context: Context, uri: Uri): Info? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val t = FrameDecoder.videoTrack(ex) ?: return null
            val f = ex.getTrackFormat(t)
            Info(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), FrameDecoder.durationSec(f), f.getString(MediaFormat.KEY_MIME) ?: "?")
        } finally {
            ex.release()
        }
    }.getOrNull()

    /**
     * Reads the whole video into [track], calling [onProgress] with 0..1 now and then. Frames
     * where the car moves also go into [still], which finds our own car body (D88).
     * Cancel the coroutine to stop. Throws when the video cannot be decoded.
     */
    suspend fun read(context: Context, uri: Uri, track: FootageTrack, still: StillPixels? = null, onProgress: (Float) -> Unit) =
        GlFrames.onOwnThread { readOnThread(context, uri, track, still, onProgress) }

    private suspend fun readOnThread(context: Context, uri: Uri, track: FootageTrack, still: StillPixels?, onProgress: (Float) -> Unit) {
        // First choice: frames through the GPU, the same pixels the player shows (D93). The raw
        // brightness plane is kept only for devices where that cannot start, and the log says so.
        val gl = runCatching { GlFrames() }.onFailure { AppLog.i("footage", "GPU frame reading unavailable (${it.message}); reading the decoder's brightness plane") }.getOrNull()
        try {
            FrameDecoder(context, uri, gl).use { dec -> readAll(context, dec, gl, track, still, onProgress) }
        } finally {
            gl?.release()
        }
    }

    private suspend fun readAll(context: Context, dec: FrameDecoder, gl: GlFrames?, track: FootageTrack, still: StillPixels?, onProgress: (Float) -> Unit) {
        AppLog.i("footage", "Reading ${dec.description}")
        val duration = dec.durationSec
        // A few moments also go through the depth model (D93, V3.2); its log decides the world builder's settings.
        var depthModel: DepthModel? = null
        var probe: DepthProbe? = null
        if (gl != null) runCatching {
            val m = DepthModel.open(context, preferCpu = true).also { depthModel = it }
            probe = DepthProbe(m)
        }.onFailure { AppLog.i("depth", "Depth model not available: ${it.javaClass.simpleName}: ${it.message}") }
        try {
            var nextProbe = 0
            val motion = FootageMotion()
            val gray = ByteArray(FootageMotion.W * FootageMotion.H)
            var frames = 0
            var lastProgress = -1f
            val started = System.nanoTime()
            while (true) {
                val sec = dec.next(gray)
                if (sec < 0) break
                if (gl != null) {
                    gl.gray(gray)
                    val p = probe
                    if (p != null && duration > 0f && nextProbe < DepthProbe.AT.size && sec >= DepthProbe.AT[nextProbe] * duration) {
                        nextProbe++
                        runCatching { p.probe(gl, sec) }.onFailure {
                            AppLog.i("depth", "Depth probe stopped: ${it.javaClass.simpleName}: ${it.message}")
                            probe = null
                        }
                    }
                }
                if (motion.push(gray, sec)) {
                    track.add(motion, sec.toFloat())
                    if (still != null && (kotlin.math.abs(motion.speedMps) > 0.5f || kotlin.math.abs(motion.yawDps) > 4f)) still.add(gray)
                }
                frames++
                if (duration > 0f) {
                    val p = (sec / duration).toFloat().coerceIn(0f, 1f)
                    if (p - lastProgress >= 0.01f) { lastProgress = p; onProgress(p) }
                }
            }
            onProgress(1f)
            val ms = (System.nanoTime() - started) / 1_000_000
            val (fwd, rev) = track.topSpeedsKmh()
            probe?.let { AppLog.i("depth", "Depth probe: ${it.moments} moments, road scale in ${it.fitted} of ${it.viewsRun} views, model ${if (it.viewsRun > 0) it.modelMs / it.viewsRun else 0} ms a view") }
            AppLog.i("footage", "Read $frames frames in $ms ms (missed ${dec.missed}); ${track.size} movement rows, ${"%.0f".format(track.distanceM())} m, top ${"%.0f".format(fwd)} km/h forward, ${"%.0f".format(rev)} km/h reverse")
        } finally {
            runCatching { depthModel?.close() }
        }
    }
}
