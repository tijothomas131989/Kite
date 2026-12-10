package app.kite.probe.graphics

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.view.Surface
import app.kite.probe.report.Codec
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Measures how many instances of one codec can run at once: opens, configures
 * and starts instances one by one until one fails, a step hangs, or [limit] is
 * reached. Everything is released at the end. Cheap tablets can be fragile
 * here, so there is a hard limit and a per-step timeout.
 */
class CodecInstanceTester(
    private val limit: Int = 16,
    private val stepTimeoutMs: Long = 3_000,
) {

    fun test(codec: Codec): Codec {
        val fullHd = (codec.maxWidth ?: 0) >= 1920 && (codec.maxHeight ?: 0) >= 1080
        val width = if (fullHd) 1920 else 1280
        val height = if (fullHd) 1080 else 720

        val executor = Executors.newSingleThreadExecutor()
        val running = ArrayList<MediaCodec>()
        val surfaces = ArrayList<Surface>()
        var reason = "reached the test limit of $limit"
        try {
            for (i in 1..limit) {
                val step = executor.submit(Callable { open(codec, width, height, surfaces) })
                try {
                    running += step.get(stepTimeoutMs, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    step.cancel(true)
                    reason = "instance $i did not open within $stepTimeoutMs ms"
                    break
                } catch (e: ExecutionException) {
                    val cause = e.cause ?: e
                    reason = "instance $i failed: ${cause.javaClass.simpleName}" +
                        (cause.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
                    break
                }
            }
        } finally {
            for (mc in running) {
                runCatching { mc.stop() }
                runCatching { mc.release() }
            }
            synchronized(surfaces) { surfaces.forEach { runCatching { it.release() } } }
            executor.shutdownNow()
        }
        return codec.copy(
            instancesOpened = running.size,
            instancesTestSize = "${width}x$height",
            instancesStopReason = reason,
        )
    }

    private fun open(codec: Codec, width: Int, height: Int, surfaces: MutableList<Surface>): MediaCodec {
        val mc = MediaCodec.createByCodecName(codec.name)
        try {
            val format = MediaFormat.createVideoFormat(codec.mime, width, height)
            if (codec.encoder) {
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                format.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                mc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val input = mc.createInputSurface()
                synchronized(surfaces) { surfaces += input }
            } else {
                mc.configure(format, null, null, 0)
            }
            mc.start()
            return mc
        } catch (e: Exception) {
            mc.release()
            throw e
        }
    }
}
