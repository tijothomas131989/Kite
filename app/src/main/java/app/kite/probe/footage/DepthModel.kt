package app.kite.probe.footage

import android.content.Context
import app.kite.probe.BuildConfig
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
    private val px = ByteArray(N * 4)
    private val flt = FloatArray(N * 3)

    /** Time of the last [run] inside the model, ms. */
    var lastMs = 0L; private set
    /** Time of the last [run] spent making the model's input, ns. */
    var lastPrepNs = 0L; private set

    /** Depth of [rgba] (N × 4 bytes) into [out] (N floats). */
    fun run(rgba: ByteBuffer, out: FloatArray) {
        val t0 = System.nanoTime()
        // In bulk, through arrays made once (D125), not a buffer call per byte.
        rgba.position(0)
        rgba.get(px, 0, N * 4)
        rgba.position(0)
        val f = flt
        var o = 0
        var i = 0
        while (i < N * 4) {
            f[o] = ((px[i].toInt() and 0xFF) * INV_255 - M0) * S0
            f[o + 1] = ((px[i + 1].toInt() and 0xFF) * INV_255 - M1) * S1
            f[o + 2] = ((px[i + 2].toInt() and 0xFF) * INV_255 - M2) * S2
            o += 3; i += 4
        }
        inF.clear()
        inF.put(f, 0, N * 3)
        input.rewind()
        output.rewind()
        val t = System.nanoTime()
        lastPrepNs = t - t0
        interpreter.run(input, output)
        lastMs = (System.nanoTime() - t) / 1_000_000
        outF.clear()
        outF.get(out, 0, N)
    }

    override fun close() = interpreter.close()

    companion object {
        /** The model file in assets/depth; DepthModelFileTest checks it against app/depth-model.sha256. */
        const val FILE = "kite-depth-s50-${DepthViews.W}x${DepthViews.H}.tflite"
        const val ASSET = "depth/$FILE"
        const val N = DepthViews.W * DepthViews.H
        private const val INV_255 = 1f / 255f
        // −1..1, MobileNetV2's own input range, as the model was trained (tools/depth/student).
        private const val M0 = 0.5f; private const val M1 = 0.5f; private const val M2 = 0.5f
        private const val S0 = 2f; private const val S1 = 2f; private const val S2 = 2f

        /** False in a build made without the model (D164): nothing may then load or run it. */
        val ON: Boolean = BuildConfig.DEPTH_MODEL

        /** Loads the model from the app; throws when it is off, missing, or LiteRT cannot run it. */
        fun open(context: Context, threads: Int = 4): DepthModel {
            check(ON) { "the depth model is off in this version" }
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
