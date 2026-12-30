package app.kite.probe.domain.usecase

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Road pixels of every flat view, worked out once (D93, V3.2): which pixels see the road, and
 * the road's true inverse depth there, to fit each depth picture's scale ([RoadScale]).
 */
class RoadTables(val stride: Int = 4) {
    val capacity = (DepthViews.W / stride + 1) * (DepthViews.H / stride + 1)
    val idx = Array(DepthViews.ALL.size) { IntArray(capacity) }
    val invZ = Array(DepthViews.ALL.size) { FloatArray(capacity) }
    val count = IntArray(DepthViews.ALL.size) { DepthViews.ALL[it].roadPixels(stride, idx[it], invZ[it]) }
}

/**
 * Which video moments go into the world (D93, V3.3): the first, then each time the car has
 * moved [minM] metres or turned [minDeg] degrees since the last one. Standing still adds
 * nothing new to the world's shape, so it adds no moments.
 */
class KeyPicker(var minM: Float = 1.0f, private val minDeg: Float = 10f) {
    private var has = false

    /** After a jump in the video: the next moment is a key. */
    fun reset() { has = false }
    private var lx = 0f; private var ly = 0f; private var lh = 0f

    fun take(x: Float, y: Float, headingDeg: Float): Boolean {
        var dh = abs(headingDeg - lh) % 360f
        if (dh > 180f) dh = 360f - dh
        if (has && hypot(x - lx, y - ly) < minM && dh < minDeg) return false
        has = true; lx = x; ly = y; lh = headingDeg
        return true
    }
}

/**
 * How many flat views a moment gets (D103): the depth model takes about a second a view on a
 * budget tablet, twelve views a moment, so the world fell ever further behind the video (owner's
 * test: "14 % built" for the whole of a three-minute video). While the build is behind the
 * viewer, a moment gets only as many views as fit in the time the car takes to reach the next
 * moment, the most useful first: each side camera straight out (the hedges and cars beside us),
 * then front and rear straight, then the turned views. Ahead of the viewer, or paused, all of
 * them. Pure logic; [record] is fed each run's time.
 */
class ViewBudget(private val all: Int = DepthViews.ALL.size) {
    /** View indices, most useful first. */
    val order: IntArray = PRIORITY.filter { it < all }.toIntArray()

    /** Smoothed time of one view (model and cut-out), ms; 0 until measured. */
    var msPerView = 0f; private set

    fun record(ms: Float) {
        msPerView = if (msPerView <= 0f) ms else msPerView * 0.8f + ms * 0.2f
    }

    /**
     * Views for the next moment: all of them when paused or well ahead of the viewer
     * ([aheadS] over [AMPLE_S]); else as many as fit in the time the car takes to drive [keyM]
     * metres at [speedKmh] (at least [MIN_VIEWS]), so the build moves on as fast as the video.
     * D106: "behind the viewer" alone was wrong: the builder works up to 40 s ahead, so it took
     * all 12 views there and the viewer passed it before it was done (owner's test: "12 of 12").
     */
    fun count(playing: Boolean, aheadS: Float, speedKmh: Float, keyM: Float): Int {
        if (!playing || aheadS > AMPLE_S || msPerView <= 0f) return order.size
        val mps = maxOf(kotlin.math.abs(speedKmh) / 3.6f, MIN_MPS)
        val fit = (keyM / mps * 1000f / msPerView).toInt()
        return fit.coerceIn(MIN_VIEWS, order.size)
    }

    companion object {
        /** Fewer views fuse too little to show (D106: 2 side views gave 4,347 splats on clip B, 4 views 36,170). */
        const val MIN_VIEWS = 4
        /** Seconds ahead of the viewer from which the build can afford every view. */
        const val AMPLE_S = 10f
        /** Below this speed (m/s) the car is treated as creeping, not standing. */
        const val MIN_MPS = 1f
        // DepthViews.ALL: camera (front, rear, left, right) × yaw (−50, 0, +50).
        private val PRIORITY = intArrayOf(10, 7, 1, 4, 9, 11, 6, 8, 0, 2, 3, 5)
    }
}
