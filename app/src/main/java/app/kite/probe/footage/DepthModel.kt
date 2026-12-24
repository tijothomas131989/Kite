package app.kite.probe.footage

import android.content.Context
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.log.AppLog
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Depth Anything V2 Small on the device (D93, REALITY-PLAN V3.2), through LiteRT. One flat
 * camera view in ([DepthViews.W] × [DepthViews.H] RGBA, top row first), relative inverse depth
 * out (bigger is nearer; [app.kite.probe.domain.usecase.RoadScale] makes it metres). The model
 * files are in the app (assets/depth, memory-mapped, never downloaded).
 *
 * Two ways to run it (D104): on the GPU (16-bit model file, LiteRT's GPU runtime), or on the CPU
 * (8-bit weights, XNNPACK). [open] tries both on this device and keeps the faster; the other is
 * closed. [backend] says which, for the page and the log.
 *
 * Buffers are made once (rule 7). Not thread-safe: one thread at a time, the thread that opened
 * it (the GPU runtime needs that). Call [close] when done.
 */
class DepthModel private constructor(
    private val interpreter: Interpreter,
    private val gpu: GpuDelegate?,
    backend: String,
) : AutoCloseable {
    /** "GPU" or "CPU", and the time a view took when they were compared. */
    var backend: String = backend; private set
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
        val t = System.nanoTime()
        invoke()
        lastMs = (System.nanoTime() - t) / 1_000_000
        outF.clear()
        outF.get(out, 0, N)
    }

    private fun invoke() {
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
    }

    /** Time of one run on a grey picture, ms (the first, slow one, is not counted). */
    private fun time(runs: Int): Long {
        inF.clear(); while (inF.hasRemaining()) inF.put(0f)
        invoke()
        val t = System.nanoTime()
        repeat(runs) { invoke() }
        return (System.nanoTime() - t) / 1_000_000 / runs
    }

    override fun close() {
        interpreter.close()
        gpu?.close()
    }

    companion object {
        const val ASSET = "depth/depth-v2s-${DepthViews.W}x${DepthViews.H}.tflite"
        const val ASSET_GPU = "depth/depth-v2s-${DepthViews.W}x${DepthViews.H}-f16.tflite"
        const val N = DepthViews.W * DepthViews.H
        private const val INV_255 = 1f / 255f
        // ImageNet mean and spread, as the model was trained (tools/depth/build_model.py).
        private const val M0 = 0.485f; private const val M1 = 0.456f; private const val M2 = 0.406f
        private const val S0 = 1f / 0.229f; private const val S1 = 1f / 0.224f; private const val S2 = 1f / 0.225f
        /** Runs timed for each way when they are compared. */
        private const val TIMING_RUNS = 2
        /** The GPU is kept only if it is at least this much faster (it also draws the view). */
        private const val GPU_MARGIN = 0.85f

        /** How the model ran on this device the last time it was opened, for the page. */
        @Volatile var lastBackend: String = ""; private set

        private fun map(context: Context, asset: String): MappedByteBuffer {
            val fd = context.assets.openFd(asset)
            return fd.use { d ->
                FileInputStream(d.fileDescriptor).use { s ->
                    s.channel.map(FileChannel.MapMode.READ_ONLY, d.startOffset, d.declaredLength)
                }
            }
        }

        private fun cpu(context: Context, threads: Int): DepthModel =
            DepthModel(Interpreter(map(context, ASSET), Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true)), null, "CPU")

        private fun gpu(context: Context): DepthModel? {
            val compat = runCatching { CompatibilityList() }.getOrNull() ?: return null
            if (!compat.isDelegateSupportedOnThisDevice) {
                AppLog.i("world", "Depth on the GPU: not supported on this device")
                return null
            }
            var delegate: GpuDelegate? = null
            return try {
                delegate = GpuDelegate(
                    compat.bestOptionsForThisDevice
                        .setPrecisionLossAllowed(true)
                        .setInferencePreference(GpuDelegate.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED),
                )
                DepthModel(Interpreter(map(context, ASSET_GPU), Interpreter.Options().addDelegate(delegate)), delegate, "GPU")
            } catch (e: Throwable) {
                AppLog.i("world", "Depth on the GPU not started: ${e.javaClass.simpleName}: ${e.message}")
                runCatching { delegate?.close() }
                null
            }
        }

        /**
         * Loads the model from the app, on the GPU or the CPU, whichever runs a view faster here;
         * throws when neither can run it. [preferCpu] skips the GPU (tests, and devices where it
         * failed before).
         */
        fun open(context: Context, threads: Int = 4, preferCpu: Boolean = false): DepthModel {
            val g = if (preferCpu) null else gpu(context)
            val gMs = g?.let { m -> runCatching { m.time(TIMING_RUNS) }.onFailure { AppLog.i("world", "Depth on the GPU failed its first run: ${it.message}") }.getOrNull() }
            if (g != null && gMs == null) g.close()
            val c = cpu(context, threads)
            val cMs = c.time(TIMING_RUNS)
            val pick = if (g != null && gMs != null && gMs < cMs * GPU_MARGIN) { c.close(); g } else { if (gMs != null) g?.close(); c }
            val why = "GPU ${gMs?.let { "$it ms" } ?: "not available"}, CPU $cMs ms a view"
            lastBackend = "${pick.backend}, $why"
            AppLog.i("world", "Depth model ${DepthViews.W}x${DepthViews.H} runs on the ${pick.backend}: $why")
            pick.backend = "${pick.backend}, $why"
            return pick
        }
    }
}
