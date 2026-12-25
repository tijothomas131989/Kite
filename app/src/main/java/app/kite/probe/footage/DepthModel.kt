package app.kite.probe.footage

import android.content.Context
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.log.AppLog
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Kite's own small depth model on the device (D107), through LiteRT on the CPU (XNNPACK). A
 * MobileNetV2 network taught by Depth Anything V2 Small (D93) on views of the car's own cameras
 * (tools/depth/student): about 15 times less work a view, for a world made as the video plays.
 * One flat camera view in ([DepthViews.W] × [DepthViews.H] RGBA, top
 * row first), relative inverse depth out (bigger is nearer;
 * [app.kite.probe.domain.usecase.RoadScale] makes it metres). The model file is in the app
 * (assets/depth, memory-mapped, never downloaded).
 *
 * The GPU was tried (D104) and dropped (D106): on the car unit's Mali-G52 it took 1008 ms a view
 * against 530 ms on the CPU.
 *
 * Buffers are made once (rule 7). Not thread-safe: one thread at a time. Call [close] when done.
 */
class DepthModel private constructor(private val interpreter: Interpreter) : AutoCloseable {
    private val input = ByteBuffer.allocateDirect(N * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(N * 4).order(ByteOrder.nativeOrder())
    private val inF = input.asFloatBuffer()
    private val outF = output.asFloatBuffer()

    /** Time of the last [run] inside the model, ms. */
    var lastMs = 0L; private set

    /** Depth of [rgba] (N × 4 bytes) into [out] (N floats). */
    fun run(rgba: ByteBuffer, out: FloatArray) {
        val fin = inF
        fin.clear()
        rgba.position(0)
        for (i in 0 until N) {
            val r = (rgba.get().toInt() and 0xFF) * INV_255
            val g = (rgba.get().toInt() and 0xFF) * INV_255
            val b = (rgba.get().toInt() and 0xFF) * INV_255
            rgba.get()
            fin.put((r - M0) * S0); fin.put((g - M1) * S1); fin.put((b - M2) * S2)
        }
        input.rewind()
        output.rewind()
        val t = System.nanoTime()
        interpreter.run(input, output)
        lastMs = (System.nanoTime() - t) / 1_000_000
        outF.clear()
        outF.get(out, 0, N)
    }

    override fun close() = interpreter.close()

    companion object {
        const val ASSET = "depth/$FILE"
        /** The model file (assets/depth), fetched by the build from the release "models" and checked by sha256. */
        const val FILE = "kite-depth-s50-${DepthViews.W}x${DepthViews.H}.tflite"
        const val N = DepthViews.W * DepthViews.H
        private const val INV_255 = 1f / 255f
        // −1..1, MobileNetV2's own input range, as the model was trained (tools/depth/student).
        private const val M0 = 0.5f; private const val M1 = 0.5f; private const val M2 = 0.5f
        private const val S0 = 2f; private const val S1 = 2f; private const val S2 = 2f

        /** Loads the model from the app; throws when it is missing or LiteRT cannot run it. */
        fun open(context: Context, threads: Int = 4): DepthModel {
            val fd = context.assets.openFd(ASSET)
            val map = fd.use { d ->
                FileInputStream(d.fileDescriptor).use { s ->
                    s.channel.map(FileChannel.MapMode.READ_ONLY, d.startOffset, d.declaredLength)
                }
            }
            AppLog.i("world", "Depth model ${DepthViews.W}x${DepthViews.H} on the CPU, $threads threads")
            return DepthModel(Interpreter(map, Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true)))
        }
    }
}
