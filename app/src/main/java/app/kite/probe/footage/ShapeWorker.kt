package app.kite.probe.footage

import android.content.Context
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.domain.usecase.RoadTables
import app.kite.probe.domain.usecase.StandingFinder
import app.kite.probe.domain.usecase.SurroundShape
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The depth model for the surround view's shape (D131), off the drawing thread: the drawing
 * thread fills [rgba] with one flat view and calls [submit]; the standing things found come back
 * through [take]. One view at a time, with a short rest after each, so the video stays smooth.
 * [onDone] is called from the worker when a view is done.
 */
internal class ShapeWorker(private val context: Context, private val onDone: () -> Unit) {
    /** The view to measure, [DepthViews.W] × [DepthViews.H] RGBA; written only while [idle]. */
    val rgba: ByteBuffer = ByteBuffer.allocateDirect(DepthModel.N * 4).order(ByteOrder.nativeOrder())

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "kite-shape") }
    private val busy = AtomicBoolean(false)
    @Volatile private var ready = false
    @Volatile private var failed = false

    private var model: DepthModel? = null
    private val road by lazy { RoadTables() }
    private val fit by lazy { RoadScale(road.capacity) }
    private val disp = FloatArray(DepthModel.N)
    private val finder = StandingFinder()
    private val points = FloatArray(2 * SurroundShape.MAX_POINTS)
    private var found = 0
    private var view = 0
    private var x = 0f; private var y = 0f; private var heading = 0f; private var sec = 0f
    private var views = 0; private var fitted = 0; private var modelMs = 0L

    /** True when [rgba] may be filled with the next view. */
    fun idle(): Boolean = !failed && !busy.get() && !ready

    fun submit(viewIndex: Int, carX: Float, carY: Float, headingDeg: Float, atSec: Float) {
        view = viewIndex; x = carX; y = carY; heading = headingDeg; sec = atSec
        busy.set(true)
        thread.execute {
            try {
                measure()
            } catch (t: Throwable) {
                // Without the model the surface keeps its fixed bowl.
                failed = true
                AppLog.i("reality", "Surround shape off: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                busy.set(false)
                onDone()
            }
        }
    }

    private fun measure() {
        val m = model ?: DepthModel.open(context, THREADS).also { model = it }
        m.run(rgba, disp)
        val ok = fit.fit(disp, road.idx[view], road.invZ[view], road.count[view])
        found = if (ok) finder.find(DepthViews.ALL[view], disp, fit, rgba, points) else 0
        views++
        if (ok) fitted++
        modelMs += m.lastMs
        if (views % LOG_EVERY == 0) AppLog.i("reality", "Surround shape: $views views measured, road found in $fitted, model ${modelMs / views} ms a view")
        ready = true
        Thread.sleep((m.lastMs / 2).coerceAtMost(MAX_REST_MS))
    }

    /** The last view's standing things into [shape], if there is a new one. */
    fun take(shape: SurroundShape) {
        if (!ready || busy.get()) return
        shape.put(view, points, found, x, y, heading, sec)
        ready = false
    }

    fun close() {
        thread.execute { model?.close(); model = null }
        thread.shutdown()
    }

    private companion object {
        const val THREADS = 2
        const val MAX_REST_MS = 60L
        const val LOG_EVERY = 120
    }
}
