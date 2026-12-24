package app.kite.probe.footage

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.StillPixels
import app.kite.probe.log.AppLog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer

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
            val t = videoTrack(ex) ?: return null
            val f = ex.getTrackFormat(t)
            Info(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), durationSec(f), f.getString(MediaFormat.KEY_MIME) ?: "?")
        } finally {
            ex.release()
        }
    }.getOrNull()

    /**
     * Reads the whole video into [track], calling [onProgress] with 0..1 now and then. Frames
     * where the car moves also go into [still], which finds our own car body (D88).
     * Cancel the coroutine to stop. Throws when the video cannot be decoded.
     */
    suspend fun read(context: Context, uri: Uri, track: FootageTrack, still: StillPixels? = null, onProgress: (Float) -> Unit) {
        // First choice: frames through the GPU, the same pixels the player shows (D93). The raw
        // brightness plane is kept only for devices where that cannot start, and the log says so.
        val gl = runCatching { GlFrames() }.onFailure { AppLog.i("footage", "GPU frame reading unavailable (${it.message}); reading the decoder's brightness plane") }.getOrNull()
        try {
            decode(context, uri, track, still, gl, onProgress)
        } finally {
            gl?.release()
        }
    }

    private suspend fun decode(context: Context, uri: Uri, track: FootageTrack, still: StillPixels?, gl: GlFrames?, onProgress: (Float) -> Unit) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var depthModel: DepthModel? = null
        try {
            ex.setDataSource(context, uri, null)
            val t = videoTrack(ex) ?: error("no video in this file")
            ex.selectTrack(t)
            val format = ex.getTrackFormat(t)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("unknown video type")
            val duration = durationSec(format)
            if (gl == null) format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, gl?.surface, null, 0)
            c.start()
            AppLog.i("footage", "Reading $mime ${format.getInteger(MediaFormat.KEY_WIDTH)}x${format.getInteger(MediaFormat.KEY_HEIGHT)}, ${"%.1f".format(duration)} s with ${c.name}, ${if (gl != null) "frames via GPU" else "raw brightness plane"}; ${describe(format)}")
            // A few moments also go through the depth model (D93, V3.2); its log decides the world builder's settings.
            var probe: DepthProbe? = null
            if (gl != null) runCatching {
                val m = DepthModel.open(context).also { depthModel = it }
                probe = DepthProbe(m)
            }.onFailure { AppLog.i("depth", "Depth model not available: ${it.javaClass.simpleName}: ${it.message}") }
            var nextProbe = 0
            val motion = FootageMotion()
            val gray = ByteArray(FootageMotion.W * FootageMotion.H)
            val shrink = Shrinker()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var frames = 0
            var missed = 0
            var lastProgress = -1f
            val started = System.nanoTime()
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    shrink.format = c.outputFormat
                    AppLog.i("footage", "Decoder output: ${describe(c.outputFormat)}")
                    continue
                }
                if (o < 0) continue
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                val ok = if (info.size <= 0) {
                    c.releaseOutputBuffer(o, false)
                    false
                } else if (gl != null) {
                    // Drawn into the GPU's video texture; wait for it, then shrink it there.
                    c.releaseOutputBuffer(o, true)
                    gl.await(FRAME_WAIT_MS).also { got ->
                        if (!got) { missed++; return@also }
                        gl.gray(gray)
                        val p = probe
                        val sec = info.presentationTimeUs / 1e6
                        if (p != null && duration > 0f && nextProbe < DepthProbe.AT.size && sec >= DepthProbe.AT[nextProbe] * duration) {
                            nextProbe++
                            runCatching { p.probe(gl, sec) }.onFailure {
                                AppLog.i("depth", "Depth probe stopped: ${it.javaClass.simpleName}: ${it.message}")
                                probe = null
                            }
                        }
                    }
                } else {
                    val r = runCatching { c.getOutputImage(o) }.getOrNull()?.use { shrink.fromImage(it, gray) }
                        ?: shrink.fromBuffer(c.getOutputBuffer(o), info, gray)
                    c.releaseOutputBuffer(o, false)
                    r
                }
                if (ok) {
                    val sec = info.presentationTimeUs / 1e6
                    if (motion.push(gray, sec)) {
                        track.add(motion, sec.toFloat())
                        if (still != null && (kotlin.math.abs(motion.speedMps) > 0.5f || kotlin.math.abs(motion.yawDps) > 4f)) still.add(gray)
                    }
                    frames++
                }
                if (duration > 0f) {
                    val p = (info.presentationTimeUs / 1e6f / duration).coerceIn(0f, 1f)
                    if (p - lastProgress >= 0.01f) { lastProgress = p; onProgress(p) }
                }
                if (eos) break
            }
            onProgress(1f)
            val ms = (System.nanoTime() - started) / 1_000_000
            val (fwd, rev) = track.topSpeedsKmh()
            probe?.let { AppLog.i("depth", "Depth probe: ${it.moments} moments, road scale in ${it.fitted} of ${it.viewsRun} views, model ${if (it.viewsRun > 0) it.modelMs / it.viewsRun else 0} ms a view") }
            AppLog.i("footage", "Read $frames frames in $ms ms (missed $missed); ${track.size} movement rows, ${"%.0f".format(track.distanceM())} m, top ${"%.0f".format(fwd)} km/h forward, ${"%.0f".format(rev)} km/h reverse")
        } finally {
            runCatching { depthModel?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    /** The format facts that decide how frames must be read: colour format, profile, bit depth, HDR transfer. */
    private fun describe(f: MediaFormat): String {
        fun int(k: String) = if (f.containsKey(k)) runCatching { f.getInteger(k).toString() }.getOrDefault("?") else "-"
        return "colour format ${int(MediaFormat.KEY_COLOR_FORMAT)}, profile ${int(MediaFormat.KEY_PROFILE)}, " +
            "transfer ${int(MediaFormat.KEY_COLOR_TRANSFER)}, standard ${int(MediaFormat.KEY_COLOR_STANDARD)}, range ${int(MediaFormat.KEY_COLOR_RANGE)}"
    }

    private fun videoTrack(ex: MediaExtractor): Int? =
        (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }

    private fun durationSec(f: MediaFormat): Float =
        if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1e6f else 0f

    private const val TIMEOUT_US = 10_000L
    /** How long to wait for a decoded frame to reach the GPU texture. */
    private const val FRAME_WAIT_MS = 500L

    /** Shrinks a decoded frame's brightness to 640×360 by averaging blocks of pixels. */
    private class Shrinker {
        var format: MediaFormat? = null
        private var row = ByteArray(0)
        private var acc = IntArray(FootageMotion.W)
        private var cols = IntArray(0)
        private var colsFor = -1

        fun fromImage(img: Image, out: ByteArray): Boolean {
            val y = img.planes.getOrNull(0) ?: return false
            val crop = img.cropRect
            return shrink(y.buffer, y.rowStride, y.pixelStride, crop.left, crop.top, crop.width(), crop.height(), out)
        }

        /** Older decoders without images: the brightness plane comes first in the buffer. */
        fun fromBuffer(buf: ByteBuffer?, info: MediaCodec.BufferInfo, out: ByteArray): Boolean {
            val f = format ?: return false
            buf ?: return false
            val w = f.getInteger(MediaFormat.KEY_WIDTH)
            val h = f.getInteger(MediaFormat.KEY_HEIGHT)
            val stride = if (f.containsKey(MediaFormat.KEY_STRIDE)) f.getInteger(MediaFormat.KEY_STRIDE).coerceAtLeast(w) else w
            if (info.size < stride * h) return false
            buf.position(info.offset)
            val slice = buf.slice()
            return shrink(slice, stride, 1, 0, 0, w, h, out)
        }

        private fun shrink(buf: ByteBuffer, rowStride: Int, pixelStride: Int, left: Int, top: Int, w: Int, h: Int, out: ByteArray): Boolean {
            if (w < FootageMotion.W / 4 || h < FootageMotion.H / 4) return false
            val tw = FootageMotion.W; val th = FootageMotion.H
            // Which source columns feed each target column: at most 4 a side, spread over the block.
            val perX = (w / tw).coerceIn(1, 4)
            val perY = (h / th).coerceIn(1, 4)
            if (colsFor != w * 31 + pixelStride) {
                cols = IntArray(tw * perX)
                for (tx in 0 until tw) {
                    val x0 = tx * w / tw
                    val span = ((tx + 1) * w / tw - x0).coerceAtLeast(1)
                    for (k in 0 until perX) cols[tx * perX + k] = (left + x0 + k * span / perX) * pixelStride
                }
                colsFor = w * 31 + pixelStride
            }
            val need = ((left + w - 1) * pixelStride + 1).coerceAtLeast(1)
            if (row.size < need) row = ByteArray(need)
            val lim = buf.limit()
            for (ty in 0 until th) {
                java.util.Arrays.fill(acc, 0)
                val y0 = ty * h / th
                val span = ((ty + 1) * h / th - y0).coerceAtLeast(1)
                for (k in 0 until perY) {
                    val sy = top + y0 + k * span / perY
                    val start = sy * rowStride
                    if (start + need > lim) return false
                    buf.position(start)
                    buf.get(row, 0, need)
                    var i = 0
                    for (tx in 0 until tw) {
                        var s = 0
                        for (j in 0 until perX) { s += row[cols[i++]].toInt() and 0xFF }
                        acc[tx] += s
                    }
                }
                val n = perX * perY
                val o = ty * tw
                for (tx in 0 until tw) out[o + tx] = (acc[tx] / n).toByte()
            }
            return true
        }
    }
}
