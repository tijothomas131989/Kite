package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The live depth mesh (D108). The views of one moment become one continuous surface each:
 * the model's depth on a [GW] × [GH] grid per view (every [STEP]-th view pixel), joined into
 * triangles (D109: every 2nd pixel, half the cameras' own detail), and the reality view paints it from the cameras' picture of the moment being
 * watched. Splats (D95) look like a patchwork of blobs; the mesh carries the camera's own detail
 * on true 3D shapes. Only what stands up is meshed (D110): the road (below [GROUND_TOL]) is left
 * to the ground memory, which remembers each spot from when a camera saw it close. Triangles are
 * cut where the depth jumps ([JUMP] of the nearer range and [JUMP_INV] of 1/range a view pixel,
 * as a flat surface's 1/range changes evenly) and where the camera sees them edge-on ([GRAZE]):
 * there the model blends a near thing and what is behind it into a curtain. Far points above
 * the horizon and bright sky are left out ([HORIZON], [SKY_LUMA]): the model squeezes them.
 *
 * A moment ([MeshMoment]) holds only the ranges (cm, 0 where nothing was seen); [MeshGeometry]
 * turns one into vertices and triangles when it is drawn.
 */
object LiveMesh {
    const val STEP = 2
    const val GW = DepthViews.W / STEP
    const val GH = DepthViews.H / STEP
    const val CELLS = GW * GH
    val VIEWS = DepthViews.ALL.size
    val RANGES = VIEWS * CELLS

    /** Farther than this (m) the grid is too coarse to be a surface. */
    const val MAX_RANGE = 20f
    /** Lower than this (m) under the road is the model's error. */
    const val MAX_BELOW = 0.5f
    /** A triangle whose ranges differ more than this share of the nearest is cut. */
    const val JUMP = 0.05f
    /** …and whose 1/range differs more than this a view pixel (1/m). */
    const val JUMP_INV = 0.015f
    /** A triangle facing its camera less than this (cosine) is a curtain, unless it is low and flat. */
    const val GRAZE = 0.15f
    /** Flat (normal's height above this) and lower than [LOW]: never cut as edge-on. */
    const val FLAT = 0.7f
    const val LOW = 0.3f
    /** Triangles lower than this (m) everywhere are road: the ground memory draws it. */
    const val GROUND_TOL = 0.15f
    /** Rays steeper up than this (sine) seeing farther than [HORIZON_M] are left out. */
    const val HORIZON = 0.03f
    const val HORIZON_M = 12f
    /** Rays looking up that see something brighter than this are sky. */
    const val SKY_LUMA = 165f

    /** Most vertices a moment can have. */
    val MAX_VERTS = RANGES
    /** Most indices a moment can have: two triangles a grid square. */
    val MAX_INDICES = VIEWS * (GW - 1) * (GH - 1) * 6
    /** Cells over which the mesh fades out at its edges. */
    const val FADE = 3
    /** Floats a vertex: x, y, z (track frame), camera + 0.5 × how solid (0..1). */
    const val VERT_FLOATS = 4

    private val ray = FloatArray(3)

    /**
     * The ranges of view [vi] ([v], its depth [disp] with the road line [scale] and picture
     * [rgba]) into [m]. Left out (0), as in the splats: pixels outside the fisheye picture or
     * behind our car (alpha < 128), our car's box, farther than [MAX_RANGE], lower than [MAX_BELOW],
     * far above the horizon, sky.
     * Not thread-safe (one builder).
     */
    fun fill(vi: Int, v: DepthView, disp: FloatArray, scale: RoadScale, rgba: ByteBuffer, m: MeshMoment): Int {
        val c = v.cam
        val base = vi * CELLS
        var n = 0
        for (j in 0 until GH) for (i in 0 until GW) {
            val px = i * STEP + STEP / 2; val py = j * STEP + STEP / 2
            val p = py * DepthViews.W + px
            var cm = 0
            if ((rgba.get(p * 4 + 3).toInt() and 0xFF) >= 128) {
                val z = scale.depth(disp[p])
                if (z > 0f) {
                    val range = z / v.ray(px, py, ray)
                    val x = c.px + ray[0] * range; val y = c.py + ray[1] * range; val h = c.pz + ray[2] * range
                    val car = abs(x) < QuadRig.BODY_X + 0.1f && abs(y) < QuadRig.BODY_Y + 0.1f && h < QuadRig.BODY_Z1 + 0.1f
                    val far = ray[2] > HORIZON && range > HORIZON_M
                    val q = p * 4
                    val sky = ray[2] > 0f && 0.299f * (rgba.get(q).toInt() and 0xFF) + 0.587f * (rgba.get(q + 1).toInt() and 0xFF) + 0.114f * (rgba.get(q + 2).toInt() and 0xFF) > SKY_LUMA
                    if (range < MAX_RANGE && h > -MAX_BELOW && !car && !far && !sky) cm = (range * 100f).roundToInt()
                }
            }
            m.ranges[base + j * GW + i] = cm.toShort()
            if (cm > 0) n++
        }
        if (n > 0) m.views++
        return n
    }
}

/** One moment's ranges for the [LiveMesh]: where the car was, and per view and grid cell the range in cm (0 = none). */
class MeshMoment {
    var time = 0f
    var x = 0f
    var y = 0f
    var heading = 0f
    /** Views with any range. */
    var views = 0
    val ranges = ShortArray(LiveMesh.RANGES)

    fun begin(time: Float, x: Float, y: Float, heading: Float) {
        this.time = time; this.x = x; this.y = y; this.heading = heading
        views = 0
        ranges.fill(0)
    }
}

/**
 * Vertices and triangles of a [MeshMoment] (D108), into buffers made once by the caller:
 * per vertex x, y, z in the track frame and the camera that saw it; 32-bit indices.
 */
class MeshGeometry {
    private val rays = FloatArray(LiveMesh.RANGES * 3)
    private val vmap = IntArray(LiveMesh.CELLS)
    /** The view's points, car frame (for the edge-on test). */
    private val pts = FloatArray(LiveMesh.CELLS * 3)
    private var camX = 0f; private var camY = 0f; private var camZ = 0f
    /** Triangles drawn round each cell, and its distance (cells) to the mesh's edge. */
    private val cnt = IntArray(LiveMesh.CELLS)
    private val dist = IntArray(LiveMesh.CELLS)

    init {
        val r = FloatArray(3)
        for (vi in 0 until LiveMesh.VIEWS) {
            val v = DepthViews.ALL[vi]
            for (j in 0 until LiveMesh.GH) for (i in 0 until LiveMesh.GW) {
                v.ray(i * LiveMesh.STEP + LiveMesh.STEP / 2, j * LiveMesh.STEP + LiveMesh.STEP / 2, r)
                val k = (vi * LiveMesh.CELLS + j * LiveMesh.GW + i) * 3
                rays[k] = r[0]; rays[k + 1] = r[1]; rays[k + 2] = r[2]
            }
        }
    }

    /** Vertices written by the last [build]. */
    var vertices = 0; private set

    /** Builds [m] into [verts] and [indices] (both cleared first, left at their ends). Returns the index count. */
    fun build(m: MeshMoment, verts: FloatBuffer, indices: IntBuffer): Int {
        verts.clear(); indices.clear()
        val hr = Math.toRadians(m.heading.toDouble())
        val ch = cos(hr).toFloat(); val sh = sin(hr).toFloat()
        var n = 0
        for (vi in 0 until LiveMesh.VIEWS) {
            val v = DepthViews.ALL[vi]
            val c = v.cam
            val base = vi * LiveMesh.CELLS
            camX = c.px; camY = c.py; camZ = c.pz
            for (k in 0 until LiveMesh.CELLS) {
                cnt[k] = 0
                val cm = m.ranges[base + k].toInt() and 0xFFFF
                if (cm == 0) { vmap[k] = -1; continue }
                val range = cm / 100f
                val q = (base + k) * 3
                pts[k * 3] = c.px + rays[q] * range; pts[k * 3 + 1] = c.py + rays[q + 1] * range; pts[k * 3 + 2] = c.pz + rays[q + 2] * range
                vmap[k] = n++
            }
            for (j in 0 until LiveMesh.GH - 1) for (i in 0 until LiveMesh.GW - 1) {
                val a = j * LiveMesh.GW + i; val b = a + 1; val cc = a + LiveMesh.GW; val d = cc + 1
                tri(m, base, a, b, cc, indices)
                tri(m, base, b, d, cc, indices)
            }
            // How far each vertex is from the mesh's edge (an inner one has all 6 triangles round
            // it): the last [FADE] cells fade out, so the mesh ends softly, not in steps (D111).
            for (k in 0 until LiveMesh.CELLS) dist[k] = if (cnt[k] == 6) LiveMesh.FADE else 0
            for (pass in 1 until LiveMesh.FADE) {
                for (k in 0 until LiveMesh.CELLS) {
                    if (dist[k] <= pass) continue
                    val i = k % LiveMesh.GW
                    val near = (i > 0 && dist[k - 1] < pass) || (i < LiveMesh.GW - 1 && dist[k + 1] < pass) ||
                        (k >= LiveMesh.GW && dist[k - LiveMesh.GW] < pass) || (k < LiveMesh.CELLS - LiveMesh.GW && dist[k + LiveMesh.GW] < pass)
                    if (near) dist[k] = pass
                }
            }
            for (k in 0 until LiveMesh.CELLS) {
                if (vmap[k] < 0) continue
                val x = pts[k * 3]; val y = pts[k * 3 + 1]
                // The camera in the whole part, how solid the vertex is (0..1) halved in the fraction.
                verts.put(m.x + x * ch + y * sh).put(m.y - x * sh + y * ch).put(pts[k * 3 + 2])
                    .put(v.camIndex + 0.5f * dist[k] / LiveMesh.FADE)
            }
        }
        vertices = n
        return indices.position()
    }

    private fun tri(m: MeshMoment, base: Int, a: Int, b: Int, c: Int, out: IntBuffer) {
        val va = vmap[a]; val vb = vmap[b]; val vc = vmap[c]
        if (va < 0 || vb < 0 || vc < 0) return
        val ra = m.ranges[base + a].toInt() and 0xFFFF
        val rb = m.ranges[base + b].toInt() and 0xFFFF
        val rc = m.ranges[base + c].toInt() and 0xFFFF
        val lo = min(ra, min(rb, rc)); val hi = max(ra, max(rb, rc))
        // A jump: 1/range too, as on a flat surface far away the range grows fast but 1/range evenly.
        if (hi - lo > LiveMesh.JUMP * lo && 100f / lo - 100f / hi > LiveMesh.JUMP_INV * LiveMesh.STEP) return
        val ax = pts[a * 3]; val ay = pts[a * 3 + 1]; val az = pts[a * 3 + 2]
        val bx = pts[b * 3] - ax; val by = pts[b * 3 + 1] - ay; val bz = pts[b * 3 + 2] - az
        val cx = pts[c * 3] - ax; val cy = pts[c * 3 + 1] - ay; val cz = pts[c * 3 + 2] - az
        val top = max(az, max(pts[b * 3 + 2], pts[c * 3 + 2]))
        // The road: the ground memory draws it.
        if (top < LiveMesh.GROUND_TOL) return
        var nx = by * cz - bz * cy; var ny = bz * cx - bx * cz; var nz = bx * cy - by * cx
        val nl = sqrt(nx * nx + ny * ny + nz * nz)
        if (nl < 1e-9f) return
        nx /= nl; ny /= nl; nz /= nl
        // Edge-on to its camera: a curtain, unless it lies low and flat.
        val mx = ax + (bx + cx) / 3f - camX; val my = ay + (by + cy) / 3f - camY; val mz = az + (bz + cz) / 3f - camZ
        val ml = sqrt(mx * mx + my * my + mz * mz)
        val facing = abs(nx * mx + ny * my + nz * mz) / max(ml, 1e-6f)
        if (facing < LiveMesh.GRAZE && (abs(nz) < LiveMesh.FLAT || top > LiveMesh.LOW)) return
        out.put(va).put(vb).put(vc)
        cnt[a]++; cnt[b]++; cnt[c]++
    }
}
