package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns one flat depth view into surface splats (D95). Every [STRIDE]-th pixel with a metric
 * depth ([RoadScale]) becomes a disc: its centre where the pixel's ray meets that depth, its
 * facing from the neighbouring pixels' points (so a wall faces out of the wall and the road
 * faces up), its size the pixel's own footprint there, and its colour the pixel's. The road
 * itself (within [GROUND_TOL] of the fitted ground) is left to the ground memory ([WorldGrid]):
 * only what stands above it becomes splats.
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
    private val qx = FloatArray(gw * gh); private val qy = FloatArray(gw * gh); private val qz = FloatArray(gw * gh)
    private val dep = FloatArray(gw * gh)
    private val ok = BooleanArray(gw * gh)
    private val ray = FloatArray(3)
    private val rays = FloatArray(gw * gh * 3)
    private val world = FloatArray(2)

    var views = 0; private set

    /**
     * Adds view [v] of one moment: [disp] the model's output, [scale] its fitted road line,
     * [rgba] the view's picture (W × H × 4, top row first), the car at ([carX], [carY]) heading
     * [headingDeg]. Returns how many discs went in.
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
            qx[k] = x; qy[k] = y; qz[k] = h; dep[k] = range
            rays[k * 3] = ray[0]; rays[k * 3 + 1] = ray[1]; rays[k * 3 + 2] = ray[2]
            ok[k] = true
        }
        // 2. Facing from the neighbours, edges left out, then into the world.
        val hr = Math.toRadians(headingDeg.toDouble())
        val ch = cos(hr).toFloat(); val sh = sin(hr).toFloat()
        val footprint = STRIDE / v.fx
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
            val ax = qx[r] - qx[l]; val ay = qy[r] - qy[l]; val az = qz[r] - qz[l]
            val bx = qx[d] - qx[u]; val by = qy[d] - qy[u]; val bz = qz[d] - qz[u]
            var fx = ay * bz - az * by; var fy = az * bx - ax * bz; var fz = ax * by - ay * bx
            val len = sqrt(fx * fx + fy * fy + fz * fz)
            if (len < 1e-9f) continue
            fx /= len; fy /= len; fz /= len
            // Facing the camera that saw it.
            val rx = rays[k * 3]; val ry = rays[k * 3 + 1]; val rz = rays[k * 3 + 2]
            val p = ((j * STRIDE + STRIDE / 2) * DepthViews.W + i * STRIDE + STRIDE / 2) * 4
            val cr = rgba.get(p).toInt() and 0xFF; val cg = rgba.get(p + 1).toInt() and 0xFF; val cb = rgba.get(p + 2).toInt() and 0xFF
            if (rz > SKY_UP && 0.299f * cr + 0.587f * cg + 0.114f * cb > SKY_LUMA) continue
            var cosV = fx * rx + fy * ry + fz * rz
            if (cosV > 0f) { fx = -fx; fy = -fy; fz = -fz; cosV = -cosV }
            // The pixel's footprint, longer on a surface seen at a slant (kept round, so the
            // longer side, but not past [MAX_STRETCH] times).
            // At least the depth's own uncertainty, so a noisy surface fuses into one layer.
            val radius = min(max(range * footprint * 0.5f * RADIUS_FILL / max(abs(cosV), 1f / MAX_STRETCH), range * DEPTH_NOISE), MAX_RADIUS)
            QuadRig.toWorld(qx[k], qy[k], carX, carY, headingDeg, world)
            val wx = fx * ch + fy * sh; val wy = -fx * sh + fy * ch
            cloud.add(world[0], world[1], qz[k], wx, wy, fz, radius, cr, cg, cb, 1f / ((0.5f + range) * (0.5f + range)))
            n++
        }
        views++
        return n
    }

    companion object {
        const val STRIDE = 2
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
        /** Discs a little wider than a sample's footprint, so neighbours overlap without gaps. */
        const val RADIUS_FILL = 1.6f
        const val MAX_STRETCH = 3f
        /** Share of its distance a disc is at least: about the depth model's own error there. */
        const val DEPTH_NOISE = 0.03f
        /** Rays steeper up than this (sine) that see something brighter than [SKY_LUMA] see sky. */
        const val SKY_UP = 0.2f
        const val SKY_LUMA = 170f
        const val MAX_RADIUS = 0.35f
    }
}
