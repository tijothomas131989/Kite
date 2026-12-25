package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The live depth mesh (D108). The views of one moment become one continuous surface each:
 * the model's depth on a [GW] × [GH] grid per view (every [STEP]-th view pixel), joined into
 * triangles, and the reality view paints it from the cameras' picture of the moment being
 * watched. Splats (D95) look like a patchwork of blobs; the mesh carries the camera's own detail
 * on true 3D shapes. Triangles are cut where the depth jumps (more than [JUMP] of the nearer
 * range): there the model blends a near thing and what is behind it.
 *
 * A moment ([MeshMoment]) holds only the ranges (cm, 0 where nothing was seen); [MeshGeometry]
 * turns one into vertices and triangles when it is drawn.
 */
object LiveMesh {
    const val STEP = 4
    const val GW = DepthViews.W / STEP
    const val GH = DepthViews.H / STEP
    const val CELLS = GW * GH
    val VIEWS = DepthViews.ALL.size
    val RANGES = VIEWS * CELLS

    /** Farther than this (m) the grid is too coarse to be a surface. */
    const val MAX_RANGE = 30f
    /** Lower than this (m) under the road is the model's error. */
    const val MAX_BELOW = 0.5f
    /** A triangle whose ranges differ more than this share of the nearest is cut. */
    const val JUMP = 0.08f

    /** Most vertices a moment can have (fits unsigned 16-bit indices). */
    val MAX_VERTS = RANGES
    /** Most indices a moment can have: two triangles a grid square. */
    val MAX_INDICES = VIEWS * (GW - 1) * (GH - 1) * 6
    /** Floats a vertex: x, y, z (track frame), camera. */
    const val VERT_FLOATS = 4

    private val ray = FloatArray(3)

    /**
     * The ranges of view [vi] ([v], its depth [disp] with the road line [scale] and picture
     * [rgba]) into [m]. Left out (0), as in the splats: pixels outside the fisheye picture or
     * behind our car (alpha < 128), our car's box, farther than [MAX_RANGE], lower than [MAX_BELOW].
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
                    if (range < MAX_RANGE && h > -MAX_BELOW && !car) cm = (range * 100f).roundToInt()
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
 * per vertex x, y, z in the track frame and the camera that saw it; unsigned 16-bit indices.
 */
class MeshGeometry {
    private val rays = FloatArray(LiveMesh.RANGES * 3)
    private val vmap = IntArray(LiveMesh.CELLS)
    private val world = FloatArray(2)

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
    fun build(m: MeshMoment, verts: FloatBuffer, indices: ShortBuffer): Int {
        verts.clear(); indices.clear()
        val hr = Math.toRadians(m.heading.toDouble())
        val ch = cos(hr).toFloat(); val sh = sin(hr).toFloat()
        var n = 0
        for (vi in 0 until LiveMesh.VIEWS) {
            val v = DepthViews.ALL[vi]
            val c = v.cam
            val base = vi * LiveMesh.CELLS
            for (k in 0 until LiveMesh.CELLS) {
                val cm = m.ranges[base + k].toInt() and 0xFFFF
                if (cm == 0) { vmap[k] = -1; continue }
                val range = cm / 100f
                val q = (base + k) * 3
                val x = c.px + rays[q] * range; val y = c.py + rays[q + 1] * range; val z = c.pz + rays[q + 2] * range
                verts.put(m.x + x * ch + y * sh).put(m.y - x * sh + y * ch).put(z).put(v.camIndex.toFloat())
                vmap[k] = n++
            }
            for (j in 0 until LiveMesh.GH - 1) for (i in 0 until LiveMesh.GW - 1) {
                val a = j * LiveMesh.GW + i; val b = a + 1; val cc = a + LiveMesh.GW; val d = cc + 1
                tri(m, base, a, b, cc, indices)
                tri(m, base, b, d, cc, indices)
            }
        }
        vertices = n
        return indices.position()
    }

    private fun tri(m: MeshMoment, base: Int, a: Int, b: Int, c: Int, out: ShortBuffer) {
        val va = vmap[a]; val vb = vmap[b]; val vc = vmap[c]
        if (va < 0 || vb < 0 || vc < 0) return
        val ra = m.ranges[base + a].toInt() and 0xFFFF
        val rb = m.ranges[base + b].toInt() and 0xFFFF
        val rc = m.ranges[base + c].toInt() and 0xFFFF
        val lo = min(ra, min(rb, rc)); val hi = max(ra, max(rb, rc))
        if (hi - lo > LiveMesh.JUMP * lo) return
        out.put(va.toShort()).put(vb.toShort()).put(vc.toShort())
    }
}
