package app.kite.probe.footage

import android.content.Context
import android.net.Uri
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.log.AppLog
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Debug-build check of the device's own video path (D95): the decoder, the GPU frames and
 * [FootageMotion], on a video in the app's files. CI runs it on an emulator with the
 * development clip (tools/footage_check.sh) and compares with the same clip read on a computer:
 * the speed second by second, and two grey frames as the motion code sees them.
 *
 * Logs under tag "motioncheck"; frames go to files/shot/gray_<frame>.pgm.
 */
object MotionCheck {
    /** Frames whose grey picture is saved for the comparison. */
    private val DUMP = intArrayOf(50, 300)

    fun start(context: Context, file: File) {
        Thread({
            runCatching { run(context.applicationContext, file) }
                .onFailure { AppLog.i("motioncheck", "Motion check failed: ${it.javaClass.simpleName}: ${it.message}") }
        }, "kite-motion-check").start()
    }

    private fun run(context: Context, file: File) = runBlocking {
        AppLog.i("motioncheck", "Motion check of ${file.name} (${file.length()} bytes)")
        val gl = GlFrames()
        try {
            FrameDecoder(context, Uri.fromFile(file), gl).use { dec ->
                AppLog.i("motioncheck", "Reading ${dec.description}")
                val motion = FootageMotion()
                val gray = ByteArray(FootageMotion.W * FootageMotion.H)
                var frame = 0
                var second = 0; var vSum = 0.0; var yawSum = 0.0; var n = 0
                val started = System.nanoTime()
                while (true) {
                    val sec = dec.next(null)
                    if (sec < 0) break
                    gl.gray(gray)
                    if (frame in DUMP) pgm(File(file.parentFile, "gray_%03d.pgm".format(frame)), gray)
                    if (frame < 5 || frame % 100 == 0) AppLog.i("motioncheck", "frame $frame at ${"%.3f".format(sec)} s, mean ${gray.sumOf { it.toInt() and 0xFF } / gray.size}")
                    motion.push(gray, sec)
                    while (sec >= second + 1) {
                        if (n > 0) AppLog.i("motioncheck", "second $second: ${"%.1f".format(vSum / n * 3.6)} km/h, yaw ${"%.1f".format(yawSum / n)}°/s")
                        second++; vSum = 0.0; yawSum = 0.0; n = 0
                    }
                    vSum += motion.speedMps; yawSum += motion.yawDps; n++
                    frame++
                }
                if (n > 0) AppLog.i("motioncheck", "second $second: ${"%.1f".format(vSum / n * 3.6)} km/h, yaw ${"%.1f".format(yawSum / n)}°/s")
                AppLog.i("motioncheck", "Motion check done: $frame frames in ${(System.nanoTime() - started) / 1_000_000} ms, missed ${dec.missed}")
            }
        } finally {
            gl.release()
        }
    }

    private fun pgm(f: File, gray: ByteArray) {
        f.outputStream().use { o ->
            o.write("P5\n${FootageMotion.W} ${FootageMotion.H}\n255\n".toByteArray())
            o.write(gray, 0, FootageMotion.W * FootageMotion.H)
        }
    }
}
