package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Puts measured depth into the world grid (D93, REALITY-PLAN V3.3). For one flat view: every
 * [STRIDE]-th pixel with a metric depth (from [RoadScale]) becomes a point in the car frame,
 * then in the track's frame at the car's pose, and goes into the [WorldGrid] with its colour.
 * Pixels the view could not see (alpha 0: outside the fisheye picture or behind our car), the
 * sky and anything farther than [MAX_RANGE] are left out: far pixels are blurred and their
 * depth is the least sure. So are pixels on a depth edge ([EDGE_JUMP]): there the model blends
 * the near thing and what is behind it, and such "flying pixels" would stand in the air between
 * the two as streaks along the camera's rays. Pure Kotlin; nothing is allocated per pixel.
 */
class WorldBuilder(val grid: WorldGrid) {
    private val ray = FloatArray(3)
    private val world = FloatArray(2)

    var views = 0; private set

    /**
     * Adds view [v] of one moment: [disp] the model's output, [scale] its fitted road line,
     * [rgba] the view's picture (W × H × 4, top row first), the car at ([carX], [carY]) heading
     * [headingDeg] (clockwise from +y). Returns how many points went in.
     */
    fun addView(v: DepthView, disp: FloatArray, scale: RoadScale, rgba: ByteBuffer, carX: Float, carY: Float, headingDeg: Float): Int {
        val c = v.cam
        var n = 0
        var py = STRIDE / 2
        while (py < DepthViews.H) {
            var px = STRIDE / 2
            while (px < DepthViews.W) {
                val i = py * DepthViews.W + px
                if ((rgba.get(i * 4 + 3).toInt() and 0xFF) >= 128) {
                    val z = scale.depth(disp[i])
                    if (z > 0f && !onEdge(disp, scale, px, py, z)) {
                        val cosAx = v.ray(px, py, ray)
                        val range = z / cosAx
                        if (range < MAX_RANGE) {
                            val x = c.px + ray[0] * range; val y = c.py + ray[1] * range; val h = c.pz + ray[2] * range
                            val onCar = abs(x) < QuadRig.BODY_X + 0.1f && abs(y) < QuadRig.BODY_Y + 0.1f && h < QuadRig.BODY_Z1 + 0.1f
                            if (!onCar && h > -MAX_BELOW) {
                                QuadRig.toWorld(x, y, carX, carY, headingDeg, world)
                                // The lens's fall-off towards its rim undone (D122), as the view does.
                                val cosTh = (ray[0] * c.d[0] + ray[1] * c.d[1] + ray[2] * c.d[2]).coerceIn(-1f, 1f)
                                val gain = QuadRig.lensGain(acos(cosTh))
                                grid.addPoint(
                                    world[0], world[1], h,
                                    lit(rgba.get(i * 4), gain), lit(rgba.get(i * 4 + 1), gain), lit(rgba.get(i * 4 + 2), gain),
                                    range, colourShare(x, y, rgba, px, py),
                                )
                                n++
                            }
                        }
                    }
                }
                px += STRIDE
            }
            py += STRIDE
        }
        views++
        return n
    }

    /**
     * How far a road point's colour may count (D117): hardly at all beside our car's body, where
     * the car's own shade and dark sills lie, rising to full [NEAR_M1] metres away; and hardly at all
     * within [MASK_ERODE] pixels of the unseen part of the view (the lens's rim, our car's mask),
     * where the picture mixes in our dark body and the rim. Each key moment stamped those darker
     * bands on the road a key apart.
     */
    private fun colourShare(x: Float, y: Float, rgba: ByteBuffer, px: Int, py: Int): Float {
        val dx = max(abs(x) - QuadRig.BODY_X, 0f); val dy = max(abs(y) - QuadRig.BODY_Y, 0f)
        val u = ((sqrt(dx * dx + dy * dy) - NEAR_M0) / (NEAR_M1 - NEAR_M0)).coerceIn(0f, 1f)
        val near = max(u * u * (3f - 2f * u), MIN_SHARE)
        for (e in 1..MASK_ERODE) {
            if (unseen(rgba, px - e, py) || unseen(rgba, px + e, py) || unseen(rgba, px, py - e) || unseen(rgba, px, py + e)) return near * MIN_SHARE
        }
        return near
    }

    private fun lit(b: Byte, gain: Float): Int = min(((b.toInt() and 0xFF) * gain + 0.5f).toInt(), 255)

    /** True when (px, py) is outside the view or a pixel it could not see; nothing is allocated. */
    private fun unseen(rgba: ByteBuffer, px: Int, py: Int): Boolean =
        px < 0 || py < 0 || px >= DepthViews.W || py >= DepthViews.H || (rgba.get((py * DepthViews.W + px) * 4 + 3).toInt() and 0xFF) < 128

    /** True when depth [z] at (px, py) differs from a neighbour's by more than [EDGE_JUMP] of itself. */
    private fun onEdge(disp: FloatArray, scale: RoadScale, px: Int, py: Int, z: Float): Boolean {
        val row = py * DepthViews.W
        return jump(disp, scale, row + maxOf(px - 1, 0), z) || jump(disp, scale, row + minOf(px + 1, DepthViews.W - 1), z) ||
            jump(disp, scale, maxOf(py - 1, 0) * DepthViews.W + px, z) || jump(disp, scale, minOf(py + 1, DepthViews.H - 1) * DepthViews.W + px, z)
    }

    private fun jump(disp: FloatArray, scale: RoadScale, i: Int, z: Float): Boolean {
        val zn = scale.depth(disp[i])
        return zn <= 0f || abs(zn - z) > z * EDGE_JUMP
    }

    companion object {
        /** Share of its own depth by which a pixel may differ from a neighbour's and still count. */
        const val EDGE_JUMP = 0.08f
        const val STRIDE = 2
        /** Metres from our car's body over which a road point's colour comes to count fully. */
        const val NEAR_M0 = 0.5f
        const val NEAR_M1 = 3f
        /** Pixels from the unseen part of a view within which a road point's colour hardly counts. */
        const val MASK_ERODE = 4
        /** The least share a road point's colour has, so a cell seen only there still gets one. */
        const val MIN_SHARE = 0.02f
        /** Metres: points farther from the camera are left out. */
        const val MAX_RANGE = 12f
        /** Metres below the road a point may lie (depth noise) before it is left out. */
        const val MAX_BELOW = 0.3f
    }
}
