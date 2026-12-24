package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs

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
                                grid.addPoint(
                                    world[0], world[1], h,
                                    rgba.get(i * 4).toInt() and 0xFF, rgba.get(i * 4 + 1).toInt() and 0xFF, rgba.get(i * 4 + 2).toInt() and 0xFF,
                                    range,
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
        /** Metres: points farther from the camera are left out. */
        const val MAX_RANGE = 12f
        /** Metres below the road a point may lie (depth noise) before it is left out. */
        const val MAX_BELOW = 0.3f
    }
}
