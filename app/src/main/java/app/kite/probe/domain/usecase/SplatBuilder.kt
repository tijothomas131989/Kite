package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Feeds one flat depth view into the fused surface (D95, D97). Every [STRIDE]-th pixel with a
 * metric depth ([RoadScale]) is a sample: the camera saw something that far along the pixel's
 * ray, in the pixel's colour ([SplatCloud.addRay] votes it into the grid). The road itself
 * (within [GROUND_TOL] of the fitted ground) is left to the ground memory ([WorldGrid]): only
 * what stands above it goes in.
 *
 * Left out, as in the measured world before: pixels the view could not see (alpha < 128: outside
 * the fisheye picture or behind our car), our own car's box, anything farther than [MAX_RANGE],
 * anything higher than [MAX_HEIGHT], sky seen through leaves (bright, looking up: the model
 * gives it the leaves' depth), and pixels on a depth edge (a jump of more than [EDGE_JUMP] of their depth to a neighbour):
 * there the model blends the near thing and what is behind it, which would hang in the air as
 * streaks along the camera's rays.
 *
 * Buffers are made once ([DepthViews.W] / [STRIDE] × [DepthViews.H] / [STRIDE] points).
 */
class SplatBuilder(val cloud: SplatCloud) {
    private val gw = DepthViews.W / STRIDE
    private val gh = DepthViews.H / STRIDE
    private val qz = FloatArray(gw * gh)
    private val dep = FloatArray(gw * gh)
    private val ok = BooleanArray(gw * gh)
    private val ray = FloatArray(3)
    private val rays = FloatArray(gw * gh * 3)
    private val world = FloatArray(2)

    var views = 0; private set

    /**
     * Adds view [v] of one moment: [disp] the model's output, [scale] its fitted road line,
     * [rgba] the view's picture (W × H × 4, top row first), the car at ([carX], [carY]) heading
     * [headingDeg]. Returns how many samples went in.
     */
    fun addView(v: DepthView, disp: FloatArray, scale: RoadScale, rgba: ByteBuffer, carX: Float, carY: Float, headingDeg: Float): Int {
        val c = v.cam
        // 1. A point per sample, car frame.
        for (j in 0 until gh) for (i in 0 until gw) {
            val k = j * gw + i
            val px = i * STRIDE + STRIDE / 2; val py = j * STRIDE + STRIDE / 2
            val p = py * DepthViews.W + px
            ok[k] = false
            if ((rgba.get(p * 4 + 3).toInt() and 0xFF) < 128) continue
            val z = scale.depth(disp[p])
            if (z <= 0f) continue
            val cosAx = v.ray(px, py, ray)
            val range = z / cosAx
            if (range >= MAX_RANGE) continue
            val x = c.px + ray[0] * range; val y = c.py + ray[1] * range; val h = c.pz + ray[2] * range
            if (abs(x) < QuadRig.BODY_X + 0.1f && abs(y) < QuadRig.BODY_Y + 0.1f && h < QuadRig.BODY_Z1 + 0.1f) continue
            if (h < -MAX_BELOW || h > MAX_HEIGHT) continue
            qz[k] = h; dep[k] = range
            rays[k * 3] = ray[0]; rays[k * 3 + 1] = ray[1]; rays[k * 3 + 2] = ray[2]
            ok[k] = true
        }
        // 2. Edges left out, then each sample along its ray in the track frame.
        val hr = Math.toRadians(headingDeg.toDouble())
        val ch = cos(hr).toFloat(); val sh = sin(hr).toFloat()
        QuadRig.toWorld(c.px, c.py, carX, carY, headingDeg, world)
        val camX = world[0]; val camY = world[1]
        var n = 0
        for (j in 1 until gh - 1) for (i in 1 until gw - 1) {
            val k = j * gw + i
            if (!ok[k]) continue
            val l = k - 1; val r = k + 1; val u = k - gw; val d = k + gw
            if (!ok[l] || !ok[r] || !ok[u] || !ok[d]) continue
            val range = dep[k]
            val lim = range * EDGE_JUMP
            if (abs(dep[l] - range) > lim || abs(dep[r] - range) > lim || abs(dep[u] - range) > lim || abs(dep[d] - range) > lim) continue
            if (qz[k] < GROUND_TOL) continue
            val rx = rays[k * 3]; val ry = rays[k * 3 + 1]; val rz = rays[k * 3 + 2]
            val p = ((j * STRIDE + STRIDE / 2) * DepthViews.W + i * STRIDE + STRIDE / 2) * 4
            // The lens's fall-off towards its rim undone (D122), as the view and the world grid do.
            val gain = QuadRig.lensGain(acos((rx * c.d[0] + ry * c.d[1] + rz * c.d[2]).coerceIn(-1f, 1f)))
            val cr = lit(rgba.get(p), gain); val cg = lit(rgba.get(p + 1), gain); val cb = lit(rgba.get(p + 2), gain)
            if (rz > SKY_UP && 0.299f * cr + 0.587f * cg + 0.114f * cb > SKY_LUMA) continue
            cloud.addRay(camX, camY, c.pz, rx * ch + ry * sh, -rx * sh + ry * ch, rz, range, cr, cg, cb)
            n++
        }
        cloud.viewDone()
        views++
        return n
    }

    private fun lit(b: Byte, gain: Float): Int = min(((b.toInt() and 0xFF) * gain + 0.5f).toInt(), 255)

    companion object {
        /**
         * Every pixel of a view feeds the surface (D105): with 280 × 210 views every 2nd pixel
         * gave a third of the splats (clip B: 37,604 against 93,305 for 12 views; 14,577 against
         * 36,170 for the 4 a slow device uses), as fewer cells got votes from two moments. The
         * fusing costs far less than the depth model per view.
         */
        const val STRIDE = 1
        /**
         * Metres: points farther from the camera are left out. Far away the model's depth is
         * least sure and each sample covers a big disc; the car passes most things closer.
         */
        const val MAX_RANGE = 8f
        /** Metres above the road: higher up (treetops, wires) the drone view looks down past it. */
        const val MAX_HEIGHT = 3.5f
        /** Metres below the road a point may lie (depth noise) before it is left out. */
        const val MAX_BELOW = 0.3f
        /** Share of its own depth by which a point may differ from a neighbour's. */
        const val EDGE_JUMP = 0.08f
        /** Below this height a point is road, the ground memory's (a little over [RoadScale]'s fit tolerance). */
        const val GROUND_TOL = 0.15f
        /** Rays steeper up than this (sine) that see something brighter than [SKY_LUMA] see sky. */
        const val SKY_UP = 0.2f
        const val SKY_LUMA = 170f
    }
}
