package app.kite.probe.footage

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.log.AppLog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer

/**
 * One pass over a video's frames with Android's own decoder (D86, D93). With [gl], each frame is
 * drawn into its GPU texture (the same pixels the player shows) and [next] returns once it is
 * there, so the caller can read it back ([GlFrames.gray], [GlFrames.view]). Without, [next] fills
 * the grey frame from the decoder's brightness plane (fallback for devices where the GPU path
 * cannot start). Call [close] when done; the decoder and extractor are released.
 */
internal class FrameDecoder(context: Context, uri: Uri, private val gl: GlFrames?) : AutoCloseable {
    private val ex = MediaExtractor()
    private val codec: MediaCodec
    val durationSec: Float
    val description: String
    private val shrink = Shrinker()
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var ended = false
    /** Something has been given to the codec. */
    private var fed = false

    /** Frames the GPU did not receive in time (logged). */
    var missed = 0; private set

    init {
        var c: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val t = videoTrack(ex) ?: error("no video in this file")
            ex.selectTrack(t)
            val format = ex.getTrackFormat(t)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("unknown video type")
            durationSec = durationSec(format)
            if (gl == null) format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            c = MediaCodec.createDecoderByType(mime)
            c.configure(format, gl?.surface, null, 0)
            c.start()
            codec = c
            description = "$mime ${format.getInteger(MediaFormat.KEY_WIDTH)}x${format.getInteger(MediaFormat.KEY_HEIGHT)}, " +
                "${"%.1f".format(durationSec)} s with ${c.name}, ${if (gl != null) "frames via GPU" else "raw brightness plane"}; ${describe(format)}"
        } catch (e: Exception) {
            runCatching { c?.release() }
            ex.release()
            throw e
        }
    }

    /**
     * Goes to [sec]: decoding starts again at the key frame before it, so the frames from there
     * up to [sec] come first; [next] with `notBefore` skips them without drawing them.
     */
    fun seekTo(sec: Float) {
        // A codec that has been given nothing yet is not flushed: a flush just after start() can
        // throw away the stream's set-up data before the codec has read it, and it then stalls.
        if (fed) codec.flush()
        ex.seekTo((sec * 1e6).toLong().coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        inputDone = false
        ended = false
    }

    /**
     * Decodes up to the next frame and returns its time in seconds, or -1 at the end of the video.
     * With the GPU the frame is in [gl]; without, its brightness is in [gray] (640×360). Frames
     * before [notBefore] seconds are passed over (not drawn). -1 also when the decoder takes
     * nothing and gives nothing for [STALL_MS]: a stuck decoder must not hang its reader.
     */
    suspend fun next(gray: ByteArray?, notBefore: Double = -1.0): Double {
        var moved = System.nanoTime()
        while (!ended) {
            currentCoroutineContext().ensureActive()
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(TIMEOUT_US)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                    fed = true
                    moved = System.nanoTime()
                }
            }
            val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                shrink.format = codec.outputFormat
                AppLog.i("footage", "Decoder output: ${describe(codec.outputFormat)}")
                continue
            }
            if (o < 0) {
                if (System.nanoTime() - moved > STALL_MS * 1_000_000L) {
                    AppLog.i("footage", "Decoder stalled: nothing in or out for ${STALL_MS / 1000} s")
                    return -1.0
                }
                continue
            }
            moved = System.nanoTime()
            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) ended = true
            val sec = info.presentationTimeUs / 1e6
            val ok = if (info.size <= 0 || (sec < notBefore && !ended)) {
                codec.releaseOutputBuffer(o, false)
                false
            } else if (gl != null) {
                codec.releaseOutputBuffer(o, true)
                gl.await(FRAME_WAIT_MS).also { if (!it) missed++ }
            } else {
                val out = gray ?: ByteArray(0)
                val r = runCatching { codec.getOutputImage(o) }.getOrNull()?.use { shrink.fromImage(it, out) }
                    ?: shrink.fromBuffer(codec.getOutputBuffer(o), info, out)
                codec.releaseOutputBuffer(o, false)
                r
            }
            if (ok) return sec
        }
        return -1.0
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        ex.release()
    }

    companion object {
        private const val TIMEOUT_US = 10_000L
        /** A decoder that does nothing this long is given up on. */
        private const val STALL_MS = 10_000L
        /** How long to wait for a decoded frame to reach the GPU texture. */
        private const val FRAME_WAIT_MS = 500L

        fun videoTrack(ex: MediaExtractor): Int? =
            (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }

        fun durationSec(f: MediaFormat): Float =
            if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1e6f else 0f

        /** The format facts that decide how frames must be read: colour format, profile, bit depth, HDR transfer. */
        fun describe(f: MediaFormat): String {
            fun int(k: String) = if (f.containsKey(k)) runCatching { f.getInteger(k).toString() }.getOrDefault("?") else "-"
            return "colour format ${int(MediaFormat.KEY_COLOR_FORMAT)}, profile ${int(MediaFormat.KEY_PROFILE)}, " +
                "transfer ${int(MediaFormat.KEY_COLOR_TRANSFER)}, standard ${int(MediaFormat.KEY_COLOR_STANDARD)}, range ${int(MediaFormat.KEY_COLOR_RANGE)}"
        }
    }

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
