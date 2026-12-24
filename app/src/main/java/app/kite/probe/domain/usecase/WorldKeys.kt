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
