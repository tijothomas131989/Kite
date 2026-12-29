package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Shapes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Geometry for the realistic world view (D77): triangles for the GPU, built from the offline map
 * around one point, off the main thread, about once per 400 m of driving. Every surface carries a
 * material number; the shaders paint asphalt, grass, walls with windows, roof tiles and leaves
 * from it, with light, shadows and haze. No picture files: nothing to licence.
 *
 * Vertex: x, y, z (metres from the origin; x east, y north, z up), normal, u, v, material, extra.
 */

/** Material numbers shared with the shaders (the .glsl files in assets/world). Keep in step. */
object Mat {
    const val GROUND = 0f
    const val ROAD = 1f
    const val SHOULDER = 2f
    const val WALL = 3f
    const val ROOF_TILE = 4f
    const val ROOF_FLAT = 5f
    const val TRUNK = 6f
    const val PALM = 7f
    const val CANOPY = 8f
    const val PAINT = 9f
    const val GLASS = 10f
    const val TYRE = 11f
    const val RIM = 12f
    const val TAIL = 13f
    const val PLATE = 14f
    const val TRIM = 15f
    const val HEADLIGHT = 16f
    const val CHEVRON = 17f
    const val HILLS = 18f
    const val WATER = 19f
    const val ROUTE = 20f
}

/** A growable list of vertices (10 floats each). Used while building, never per frame. */
/**
 * Triangles as 10 floats a vertex (position, normal, uv, material, extra), kept in fixed-size
 * chunks: growing never copies, and the GPU upload goes chunk by chunk, so a world build needs
 * about its own size in memory and no more (a budget car unit has a small Java heap).
 */
class MeshBuilder(private val chunkVertices: Int = 4096) {
    private val chunks = ArrayList<FloatArray>()
    private var cur = FloatArray(chunkVertices * STRIDE).also { chunks.add(it) }
    private var pos = 0
    var vertices = 0
        private set

    val chunkCount: Int get() = chunks.size
    fun chunk(i: Int): FloatArray = chunks[i]
    /** Floats in use in chunk [i]. */
    fun floatsIn(i: Int): Int = if (i < chunks.size - 1) chunks[i].size else pos

    fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float, v: Float, mat: Float, extra: Float) {
        if (pos == cur.size) {
            cur = FloatArray(chunkVertices * STRIDE)
            chunks.add(cur)
            pos = 0
        }
        val d = cur
        val o = pos
        d[o] = x; d[o + 1] = y; d[o + 2] = z
        d[o + 3] = nx; d[o + 4] = ny; d[o + 5] = nz
        d[o + 6] = u; d[o + 7] = v; d[o + 8] = mat; d[o + 9] = extra
        pos += STRIDE
        vertices++
    }

    /** A quad a-b-c-d (counter-clockwise seen from the front) as two triangles, one normal. */
    fun quad(
        ax: Float, ay: Float, az: Float, au: Float, av: Float,
        bx: Float, by: Float, bz: Float, bu: Float, bv: Float,
        cx: Float, cy: Float, cz: Float, cu: Float, cv: Float,
        dx: Float, dy: Float, dz: Float, du: Float, dv: Float,
        nx: Float, ny: Float, nz: Float, mat: Float, extra: Float,
    ) {
        vertex(ax, ay, az, nx, ny, nz, au, av, mat, extra)
        vertex(bx, by, bz, nx, ny, nz, bu, bv, mat, extra)
        vertex(cx, cy, cz, nx, ny, nz, cu, cv, mat, extra)
        vertex(ax, ay, az, nx, ny, nz, au, av, mat, extra)
        vertex(cx, cy, cz, nx, ny, nz, cu, cv, mat, extra)
        vertex(dx, dy, dz, nx, ny, nz, du, dv, mat, extra)
    }

    fun triangle(
        ax: Float, ay: Float, az: Float, au: Float, av: Float,
        bx: Float, by: Float, bz: Float, bu: Float, bv: Float,
        cx: Float, cy: Float, cz: Float, cu: Float, cv: Float,
        nx: Float, ny: Float, nz: Float, mat: Float, extra: Float,
    ) {
        vertex(ax, ay, az, nx, ny, nz, au, av, mat, extra)
        vertex(bx, by, bz, nx, ny, nz, bu, bv, mat, extra)
        vertex(cx, cy, cz, nx, ny, nz, cu, cv, mat, extra)
    }

    /** All vertices in one array (small meshes and tests). */
    fun toArray(): FloatArray {
        val out = FloatArray(vertices * STRIDE)
        var o = 0
        for (i in chunks.indices) {
            val n = floatsIn(i)
            System.arraycopy(chunks[i], 0, out, o, n)
            o += n
        }
        return out
    }

    companion object {
        const val STRIDE = 10
    }
}

/**
 * What the ground is made of around the origin, one byte per cell ([LandRaster.CELL] metres):
 * an [AreaKind], [ROAD] under roads, [BUILDING] under houses, or [NONE] (plain ground).
 * The ground shader reads it as a texture; the tree planter reads it to keep trees off roads and roofs.
 */
class LandRaster(val size: Int = 512, val cell: Float = 2.4f) {
    val kind = ByteArray(size * size) { NONE }
    /** Metres from the origin to the raster's west and south edge. */
    val half = size * cell / 2

    fun at(x: Float, y: Float): Int {
        val c = ((x + half) / cell).toInt()
        val r = ((y + half) / cell).toInt()
        if (c !in 0 until size || r !in 0 until size) return NONE.toInt() and 0xFF
        return kind[r * size + c].toInt() and 0xFF
    }

    /** Fills a polygon (points relative to the origin) with [value], even-odd, by rows. */
    fun fill(xs: FloatArray, ys: FloatArray, n: Int, value: Byte) {
        var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (k in 0 until n) { y0 = min(y0, ys[k]); y1 = max(y1, ys[k]) }
        val r0 = max(0, ((y0 + half) / cell).toInt())
        val r1 = min(size - 1, ((y1 + half) / cell).toInt())
        for (r in r0..r1) {
            val yc = -half + (r + 0.5f) * cell
            var hits = 0
            for (k in 0 until n) {
                val ax = xs[k]; val ay = ys[k]
                val bx = xs[(k + 1) % n]; val by = ys[(k + 1) % n]
                if ((ay <= yc) != (by <= yc)) {
                    if (hits < cross.size) cross[hits++] = ax + (yc - ay) / (by - ay) * (bx - ax)
                }
            }
            java.util.Arrays.sort(cross, 0, hits)
            var h = 0
            while (h + 1 < hits) {
                val c0 = max(0, ((cross[h] + half) / cell + 0.5f).toInt())
                val c1 = min(size - 1, ((cross[h + 1] + half) / cell - 0.5f).toInt())
                for (c in c0..c1) kind[r * size + c] = value
                h += 2
            }
        }
    }

    /** A thick line (a river, or a road for the tree planter). */
    fun line(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, value: Byte) {
        val len = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
        val steps = max(1, (len / (cell * 0.5f)).toInt())
        val rad = max(cell * 0.5f, width / 2)
        val rc = (rad / cell).toInt() + 1
        for (s in 0..steps) {
            val x = x0 + (x1 - x0) * s / steps
            val y = y0 + (y1 - y0) * s / steps
            val cc = ((x + half) / cell).toInt()
            val cr = ((y + half) / cell).toInt()
            for (r in cr - rc..cr + rc) {
                if (r !in 0 until size) continue
                for (c in cc - rc..cc + rc) {
                    if (c !in 0 until size) continue
                    val px = -half + (c + 0.5f) * cell - x
                    val py = -half + (r + 0.5f) * cell - y
                    if (px * px + py * py <= rad * rad) kind[r * size + c] = value
                }
            }
        }
    }

    private val cross = FloatArray(256)

    companion object {
        const val NONE: Byte = -1 // 255
        const val ROAD: Byte = 100
        const val BUILDING: Byte = 101
    }
}

/** One built piece of world: the triangles and the land raster around [ox], [oy]. */
class WorldBuild(
    val ox: Float,
    val oy: Float,
    val mesh: MeshBuilder,
    val land: LandRaster,
    val trees: Int,
    val buildings: Int,
    /**
     * The first vertices are the flat layers (ground, shoulders, roads), in drawing order: draw
     * them first without the depth test, then the rest with it. No depth fight on any GPU.
     */
    val flatVertices: Int,
    /** A short-reach first build: replace it with a full one at once. */
    val quick: Boolean = false,
    /** The ground's shape (D84); flat when the map has no height data. */
    val terrain: Terrain = Terrain.flat(),
    /**
     * With real terrain, the first [groundVertices] are the ground: draw them with the depth
     * test, then the shoulders and roads up to [flatVertices] in order, tested but not written,
     * pulled slightly toward the eye (polygon offset), so hills hide the roads behind them.
     */
    val groundVertices: Int = 0,
)

/** Builds the world's triangles around a point from the map (D77). */
object WorldGeometry {
    const val ROAD_RANGE = 800f
    const val BUILDING_RANGE = 520f
    const val TREE_RANGE = 380f
    /** How far a quick build reaches, as a share of the full one. */
    const val QUICK = 0.35f
    const val GROUND_RANGE = 3000f

    /**
     * How far the 3D world may reach, as a share of the full distance, for an app heap of
     * [heapBytes]. The full build takes about 12 MB of heap in a town: a small heap gets less
     * of it rather than running out.
     */
    fun maxReach(heapBytes: Long): Float = when {
        heapBytes < 32L shl 20 -> 0.15f
        heapBytes < 96L shl 20 -> QUICK
        else -> 1f
    }

    /**
     * Builds the world around [ox], [oy]. A [quick] build reaches about a third as far (fast, for
     * the first picture); the view follows it with a full one.
     */
    fun build(index: WorldIndex, ox: Float, oy: Float, quick: Boolean = false, maxReach: Float = 1f): WorldBuild {
        val reach = min(maxReach, if (quick) QUICK else 1f)
        val roadRange = ROAD_RANGE * reach
        val buildingRange = BUILDING_RANGE * reach
        val mb = MeshBuilder()
        val land = LandRaster()
        val pack = index.pack
        val xs = FloatArray(4096)
        val ys = FloatArray(4096)
        val ground = Terrain.build(pack.ground, index.proj, ox, oy)
        // Roads cut into points about every [ROAD_STEP] m, so they follow the ground's shape.
        val dx = if (ground.real) FloatArray(MAX_ROAD_POINTS) else xs
        val dy = if (ground.real) FloatArray(MAX_ROAD_POINTS) else ys
        val lift = if (ground.real) TERRAIN_LIFT else 0f

        // Land use into the raster, in paint order (water last).
        val order = intArrayOf(
            AreaKind.OTHER, AreaKind.RESIDENTIAL, AreaKind.COMMERCIAL, AreaKind.INDUSTRIAL, AreaKind.FARMLAND,
            AreaKind.PLANTATION, AreaKind.GRASS, AreaKind.PARK, AreaKind.FOREST, AreaKind.WETLAND, AreaKind.WATER,
        )
        val h = land.half
        val areaIds = IntArray(pack.areas.count)
        var areas = 0
        index.areas.near(ox - h, oy - h, ox + h, oy + h) { i -> areaIds[areas++] = i }
        for (k in order) {
            for (q in 0 until areas) {
                val i = areaIds[q]
                if (pack.areas.kind[i].toInt() != k) continue
                val n = copyRing(pack.areas, i, ox, oy, xs, ys)
                if (n >= 3) land.fill(xs, ys, n, k.toByte())
            }
        }
        val ww = pack.waterways
        index.waterways.near(ox - h, oy - h, ox + h, oy + h) { i ->
            val width = WATER_W[ww.kind[i].toInt().coerceIn(0, WATER_W.size - 1)]
            for (k in ww.starts[i] until ww.starts[i + 1] - 1) {
                land.line(ww.xy[k * 2] - ox, ww.xy[k * 2 + 1] - oy, ww.xy[k * 2 + 2] - ox, ww.xy[k * 2 + 3] - oy, width, AreaKind.WATER.toByte())
            }
        }

        // Ground: the shader reads the raster for what it is made of. Flat maps: one big plane.
        if (ground.real) {
            terrainMesh(mb, ground)
        } else {
            val g = GROUND_RANGE
            mb.quad(-g, -g, 0f, -g, -g, g, -g, 0f, g, -g, g, g, 0f, g, g, -g, g, 0f, -g, g, 0f, 0f, 1f, Mat.GROUND, 0f)
        }
        val groundVertices = if (ground.real) mb.vertices else 0

        // Roads lie flat on the ground, so they are drawn in order instead of by depth (see
        // [WorldBuild.flatVertices]): every shoulder first, then the roads, small classes first,
        // so big roads cross over small ones. Small heights keep them off the ground for shadows.
        val roads = pack.roads
        val roadIds = IntArray(roads.count)
        var nr = 0
        index.roads.near(ox - roadRange, oy - roadRange, ox + roadRange, oy + roadRange) { i -> roadIds[nr++] = i }
        for (pass in 0..1) {
            for (cls in RoadClass.COUNT - 1 downTo 0) {
                if (cls >= RoadClass.PATH || (pass == 0 && cls > RoadClass.RESIDENTIAL)) continue
                for (q in 0 until nr) {
                    val i = roadIds[q]
                    if (roads.cls[i].toInt() != cls) continue
                    val w = RoadStyle.widthM(cls, roads.widthDm[i])
                    var n = copyLine(roads, i, ox, oy, xs, ys)
                    if (n < 2) continue
                    if (ground.real) n = densify(xs, ys, n, dx, dy)
                    val zRoad = lift + 0.06f + (RoadClass.COUNT - cls) * 0.012f
                    if (pass == 0) {
                        strip(mb, dx, dy, n, w + 2.2f, zRoad - 0.03f, Mat.SHOULDER, (w + 2.2f) * 80f, ground)
                        continue
                    }
                    val oneWay = (roads.flags[i].toInt() and 1) != 0
                    var flags = 0
                    if (!oneWay && w >= 5.5f && cls <= RoadClass.RESIDENTIAL) flags = flags or 1 // centre dashes
                    if (cls <= RoadClass.TERTIARY && w >= 6f) flags = flags or 2 // edge lines
                    if (oneWay && w >= 6.5f) flags = flags or 4 // lane dashes
                    val extra = (w * 10f).toInt() * 8f + flags
                    strip(mb, dx, dy, n, w, zRoad, Mat.ROAD, extra, ground)
                    for (k in 0 until n - 1) land.line(dx[k], dy[k], dx[k + 1], dy[k + 1], w + 3f, LandRaster.ROAD)
                }
            }
        }
        val flat = mb.vertices

        // Buildings: walls with windows (shader), tiled hip roofs on small houses, flat roofs on the rest.
        var nb = 0
        val b = pack.buildings
        index.buildings.near(ox - buildingRange, oy - buildingRange, ox + buildingRange, oy + buildingRange) { i ->
            val n = copyRing(b, i, ox, oy, xs, ys)
            if (n < 3 || n > 400) return@near
            land.fill(xs, ys, n, LandRaster.BUILDING)
            // On a slope the house stands on its lowest corner; the uphill walls go into the ground.
            if (ground.real) {
                var base = Float.MAX_VALUE
                for (k in 0 until n) base = min(base, ground.at(xs[k], ys[k]))
                building(mb, b.heightDm[i], b.levels[i].toInt() and 0xFF, i, xs, ys, n, base - 0.3f, 0.3f)
            } else {
                building(mb, b.heightDm[i], b.levels[i].toInt() and 0xFF, i, xs, ys, n)
            }
            nb++
        }

        // Trees: along roads and in yards, plantations and woods, never on a road or a roof.
        val trees = plant(mb, land, roads, roadIds, nr, ox, oy, xs, ys, TREE_RANGE * reach, ground)

        // Far hills all round, beyond the map's detail.
        hills(mb, ground)
        // Quick only when a further-reaching build is to follow.
        return WorldBuild(ox, oy, mb, land, trees, nb, flat, quick && reach < maxReach, ground, groundVertices)
    }

    /** A feature's points relative to the origin; drops a closing duplicate point. Returns the count. */
    private fun copyRing(s: Shapes, i: Int, ox: Float, oy: Float, xs: FloatArray, ys: FloatArray): Int {
        val a = s.starts[i]
        var n = min(s.points(i), xs.size)
        for (k in 0 until n) { xs[k] = s.xy[(a + k) * 2] - ox; ys[k] = s.xy[(a + k) * 2 + 1] - oy }
        if (n > 3 && xs[0] == xs[n - 1] && ys[0] == ys[n - 1]) n--
        return n
    }

    private fun copyLine(s: Shapes, i: Int, ox: Float, oy: Float, xs: FloatArray, ys: FloatArray): Int {
        val a = s.starts[i]
        val n = min(s.points(i), xs.size)
        var m = 0
        for (k in 0 until n) {
            val x = s.xy[(a + k) * 2] - ox; val y = s.xy[(a + k) * 2 + 1] - oy
            if (m > 0 && abs(x - xs[m - 1]) < 0.05f && abs(y - ys[m - 1]) < 0.05f) continue
            xs[m] = x; ys[m] = y; m++
        }
        return m
    }

    /**
     * A flat band along a line with mitred joins. u runs 0..1 across (left to right), v is metres
     * along, so lane marks stay continuous round bends.
     */
    private fun strip(mb: MeshBuilder, xs: FloatArray, ys: FloatArray, n: Int, width: Float, z: Float, mat: Float, extra: Float, ground: Terrain) {
        if (ground.real) { slopedStrip(mb, xs, ys, n, width, z, mat, extra, ground); return }
        val hw = width / 2
        var run = 0f
        var plx = 0f; var ply = 0f; var prx = 0f; var pry = 0f; var pv = 0f
        for (k in 0 until n) {
            // Unit normals of the segments before and after this point.
            var nx = 0f; var ny = 0f
            if (k > 0) {
                val dx = xs[k] - xs[k - 1]; val dy = ys[k] - ys[k - 1]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                nx += -dy / l; ny += dx / l
            }
            if (k < n - 1) {
                val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                nx += -dy / l; ny += dx / l
            }
            val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-4f)
            nx /= nl; ny /= nl
            // Mitre: longer at bends, at most twice the half width.
            var scale = 1f
            if (k > 0 && k < n - 1) {
                val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                val c = (nx * (-dy / l) + ny * (dx / l)).coerceAtLeast(0.5f)
                scale = 1f / c
            }
            if (k > 0) run += sqrt((xs[k] - xs[k - 1]) * (xs[k] - xs[k - 1]) + (ys[k] - ys[k - 1]) * (ys[k] - ys[k - 1]))
            val lx = xs[k] + nx * hw * scale; val ly = ys[k] + ny * hw * scale
            val rx = xs[k] - nx * hw * scale; val ry = ys[k] - ny * hw * scale
            if (k > 0) {
                mb.quad(
                    plx, ply, z, 0f, pv,
                    prx, pry, z, 1f, pv,
                    rx, ry, z, 1f, run,
                    lx, ly, z, 0f, run,
                    0f, 0f, 1f, mat, extra,
                )
            }
            plx = lx; ply = ly; prx = rx; pry = ry; pv = run
        }
    }

    /** A house on the ground at [z0]: walls from [z0], roof [sink] + its height above it. */
    /**
     * The ground as triangles on the terrain grid (D84), normals per point for soft light.
     * Cells beyond [Terrain.RANGE] from the middle are left out (the haze hides that far anyway).
     */
    private fun terrainMesh(mb: MeshBuilder, t: Terrain) {
        val w = t.nx
        val n = FloatArray(3)
        val nrm = FloatArray(w * t.ny * 3)
        for (j in 0 until t.ny) for (i in 0 until w) {
            t.normalAt(i, j, n)
            val o = (j * w + i) * 3
            nrm[o] = n[0]; nrm[o + 1] = n[1]; nrm[o + 2] = n[2]
        }
        val r2 = Terrain.RANGE * Terrain.RANGE
        for (j in 0 until t.ny - 1) {
            for (i in 0 until w - 1) {
                val cx = (t.xs[i] + t.xs[i + 1]) / 2; val cy = (t.ys[j] + t.ys[j + 1]) / 2
                if (cx * cx + cy * cy > r2) continue
                val a = j * w + i; val b = a + 1; val c = a + w + 1; val d = a + w
                groundVertex(mb, t, nrm, a, i, j)
                groundVertex(mb, t, nrm, b, i + 1, j)
                groundVertex(mb, t, nrm, c, i + 1, j + 1)
                groundVertex(mb, t, nrm, a, i, j)
                groundVertex(mb, t, nrm, c, i + 1, j + 1)
                groundVertex(mb, t, nrm, d, i, j + 1)
            }
        }
    }

    private fun groundVertex(mb: MeshBuilder, t: Terrain, nrm: FloatArray, k: Int, i: Int, j: Int) {
        val x = t.xs[i]; val y = t.ys[j]
        mb.vertex(x, y, t.z[k], nrm[k * 3], nrm[k * 3 + 1], nrm[k * 3 + 2], x, y, Mat.GROUND, 0f)
    }

    /** Copies a line into [ox], [oy] with extra points so no piece is longer than [ROAD_STEP]. Returns the count. */
    private fun densify(xs: FloatArray, ys: FloatArray, n: Int, ox: FloatArray, oy: FloatArray): Int {
        var m = 0
        for (k in 0 until n) {
            if (k > 0) {
                val dx = xs[k] - xs[k - 1]; val dy = ys[k] - ys[k - 1]
                val parts = (sqrt(dx * dx + dy * dy) / ROAD_STEP).toInt()
                for (p in 1..parts) {
                    if (m >= ox.size - 1) break
                    val f = p.toFloat() / (parts + 1)
                    ox[m] = xs[k - 1] + dx * f; oy[m] = ys[k - 1] + dy * f; m++
                }
            }
            if (m >= ox.size) break
            ox[m] = xs[k]; oy[m] = ys[k]; m++
        }
        return m
    }

    /** [strip] on real ground: every point at the ground's height plus [z], tilted with the ground. */
    private fun slopedStrip(mb: MeshBuilder, xs: FloatArray, ys: FloatArray, n: Int, width: Float, z: Float, mat: Float, extra: Float, ground: Terrain) {
        val hw = width / 2
        var run = 0f
        val nl0 = FloatArray(3); val nr0 = FloatArray(3); val nl1 = FloatArray(3); val nr1 = FloatArray(3)
        var plx = 0f; var ply = 0f; var plz = 0f; var prx = 0f; var pry = 0f; var prz = 0f; var pv = 0f
        for (k in 0 until n) {
            var nx = 0f; var ny = 0f
            if (k > 0) {
                val dx = xs[k] - xs[k - 1]; val dy = ys[k] - ys[k - 1]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                nx += -dy / l; ny += dx / l
            }
            if (k < n - 1) {
                val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                nx += -dy / l; ny += dx / l
            }
            val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-4f)
            nx /= nl; ny /= nl
            var scale = 1f
            if (k > 0 && k < n - 1) {
                val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]
                val l = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-4f)
                val c = (nx * (-dy / l) + ny * (dx / l)).coerceAtLeast(0.5f)
                scale = 1f / c
            }
            if (k > 0) run += sqrt((xs[k] - xs[k - 1]) * (xs[k] - xs[k - 1]) + (ys[k] - ys[k - 1]) * (ys[k] - ys[k - 1]))
            val lx = xs[k] + nx * hw * scale; val ly = ys[k] + ny * hw * scale
            val rx = xs[k] - nx * hw * scale; val ry = ys[k] - ny * hw * scale
            // Each edge on the ground under it, so nothing floats on a side slope.
            val lz = ground.at(lx, ly) + z
            val rz = ground.at(rx, ry) + z
            ground.normal(lx, ly, nl1); ground.normal(rx, ry, nr1)
            if (k > 0) {
                mb.vertex(plx, ply, plz, nl0[0], nl0[1], nl0[2], 0f, pv, mat, extra)
                mb.vertex(prx, pry, prz, nr0[0], nr0[1], nr0[2], 1f, pv, mat, extra)
                mb.vertex(rx, ry, rz, nr1[0], nr1[1], nr1[2], 1f, run, mat, extra)
                mb.vertex(plx, ply, plz, nl0[0], nl0[1], nl0[2], 0f, pv, mat, extra)
                mb.vertex(rx, ry, rz, nr1[0], nr1[1], nr1[2], 1f, run, mat, extra)
                mb.vertex(lx, ly, lz, nl1[0], nl1[1], nl1[2], 0f, run, mat, extra)
            }
            plx = lx; ply = ly; plz = lz; prx = rx; pry = ry; prz = rz; pv = run
            nl1.copyInto(nl0); nr1.copyInto(nr0)
        }
    }

    private fun building(mb: MeshBuilder, heightDm: Int, levels: Int, i: Int, xs: FloatArray, ys: FloatArray, n: Int, z0: Float = 0f, sink: Float = 0f) {
        var area2 = 0f
        var gx = 0f; var gy = 0f
        for (k in 0 until n) {
            val k1 = (k + 1) % n
            area2 += xs[k] * ys[k1] - xs[k1] * ys[k]
            gx += xs[k]; gy += ys[k]
        }
        gx /= n; gy /= n
        val ccw = area2 > 0f
        val areaM2 = abs(area2) / 2
        val hash = WorldScene.mixHash(i)
        val mapped = BuildingHeight.heightM(heightDm, levels)
        val hM0 = mapped ?: if (areaM2 > 400f) 7f + (hash and 3) * 3.2f else if ((hash and 7) < 3) 6.4f else 3.4f
        // From here on heights are absolute: walls run from z0, the roof sits at hM.
        val hM = z0 + sink + hM0
        val seed = (hash ushr 3 and 255).toFloat()
        // Walls. u: metres along the wall (continuing round the house), v: metres up.
        var run = 0f
        for (k in 0 until n) {
            val k1 = (k + 1) % n
            val x0 = xs[k]; val y0 = ys[k]; val x1 = xs[k1]; val y1 = ys[k1]
            val len = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
            if (len < 0.05f) continue
            var nx = (y1 - y0) / len; var ny = -(x1 - x0) / len
            if (!ccw) { nx = -nx; ny = -ny }
            // Front face counter-clockwise from outside.
            if (ccw) {
                mb.quad(x0, y0, z0, run, -sink, x1, y1, z0, run + len, -sink, x1, y1, hM, run + len, hM0, x0, y0, hM, run, hM0, nx, ny, 0f, Mat.WALL, seed)
            } else {
                mb.quad(x1, y1, z0, run + len, -sink, x0, y0, z0, run, -sink, x0, y0, hM, run, hM0, x1, y1, hM, run + len, hM0, nx, ny, 0f, Mat.WALL, seed)
            }
            run += len
        }
        val hip = mapped == null && areaM2 < 260f && n <= 12
        if (hip) {
            // Hip roof with a small overhang: a face from each edge up to the middle.
            val rise = min(2.6f, sqrt(areaM2) * 0.24f)
            val over = 0.45f
            for (k in 0 until n) {
                val k1 = (k + 1) % n
                var x0 = xs[k]; var y0 = ys[k]; var x1 = xs[k1]; var y1 = ys[k1]
                // Push the eaves outward from the middle.
                val d0 = sqrt((x0 - gx) * (x0 - gx) + (y0 - gy) * (y0 - gy)).coerceAtLeast(0.1f)
                val d1 = sqrt((x1 - gx) * (x1 - gx) + (y1 - gy) * (y1 - gy)).coerceAtLeast(0.1f)
                x0 += (x0 - gx) / d0 * over; y0 += (y0 - gy) / d0 * over
                x1 += (x1 - gx) / d1 * over; y1 += (y1 - gy) / d1 * over
                val ez = hM - 0.15f
                // Normal: (b − a) × (apex − a), turned upward.
                val ax = x1 - x0; val ay = y1 - y0
                val bx = gx - x0; val by = gy - y0; val bz = hM + rise - ez
                var nx = ay * bz; var ny = -ax * bz; var nz = ax * by - ay * bx
                if (nz < 0f) { nx = -nx; ny = -ny; nz = -nz }
                val nl = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
                val edge = sqrt(ax * ax + ay * ay)
                // v: metres down the slope from the ridge, for tile rows.
                val slope = sqrt(((x0 + x1) / 2 - gx).let { it * it } + ((y0 + y1) / 2 - gy).let { it * it } + rise * rise)
                if (ccw) {
                    mb.triangle(x0, y0, ez, 0f, slope, x1, y1, ez, edge, slope, gx, gy, hM + rise, edge / 2, 0f, nx / nl, ny / nl, nz / nl, Mat.ROOF_TILE, seed)
                } else {
                    mb.triangle(x1, y1, ez, edge, slope, x0, y0, ez, 0f, slope, gx, gy, hM + rise, edge / 2, 0f, nx / nl, ny / nl, nz / nl, Mat.ROOF_TILE, seed)
                }
            }
        } else {
            // Flat concrete roof (fan from the middle: fine for the mostly convex outlines of houses).
            for (k in 0 until n) {
                val k1 = (k + 1) % n
                if (ccw) {
                    mb.triangle(xs[k], ys[k], hM, xs[k], ys[k], xs[k1], ys[k1], hM, xs[k1], ys[k1], gx, gy, hM, gx, gy, 0f, 0f, 1f, Mat.ROOF_FLAT, seed)
                } else {
                    mb.triangle(xs[k1], ys[k1], hM, xs[k1], ys[k1], xs[k], ys[k], hM, xs[k], ys[k], gx, gy, hM, gx, gy, 0f, 0f, 1f, Mat.ROOF_FLAT, seed)
                }
            }
        }
    }

    /** Coconut palms and leafy trees. Returns how many. */
    private fun plant(
        mb: MeshBuilder, land: LandRaster, roads: app.kite.probe.domain.model.Roads, roadIds: IntArray, nr: Int,
        ox: Float, oy: Float, xs: FloatArray, ys: FloatArray, treeRange: Float, ground: Terrain,
    ): Int {
        var count = 0
        // Along roads (both sides), at fixed places.
        for (q in 0 until nr) {
            val i = roadIds[q]
            val cls = roads.cls[i].toInt()
            if (cls < RoadClass.TRUNK || cls > RoadClass.SERVICE) continue
            val hw = RoadStyle.widthM(cls, roads.widthDm[i]) / 2
            val n = copyLine(roads, i, ox, oy, xs, ys)
            var run = 0f
            for (k in 0 until n - 1) {
                val dx = xs[k + 1] - xs[k]; val dy = ys[k + 1] - ys[k]
                val len = sqrt(dx * dx + dy * dy)
                if (len < 0.01f) continue
                val mx = xs[k] + dx / 2; val my = ys[k] + dy / 2
                if (mx * mx + my * my > treeRange * treeRange) { run += len; continue }
                val ux = dx / len; val uy = dy / len
                var d = (STEP - run % STEP) % STEP
                while (d < len) {
                    val slot = ((run + d) / STEP).toInt()
                    for (side in 0..1) {
                        val hsh = WorldScene.mixHash(i * 7919 + slot * 2 + side)
                        if ((hsh and 15) >= 6) continue
                        val off = hw + 2.6f + (hsh ushr 4 and 15) * 0.3f
                        val sg = if (side == 0) 1f else -1f
                        val tx = xs[k] + ux * d - uy * off * sg
                        val ty = ys[k] + uy * d + ux * off * sg
                        val here = land.at(tx, ty)
                        if (here == LandRaster.ROAD.toInt() || here == LandRaster.BUILDING.toInt() || here == AreaKind.WATER) continue
                        tree(mb, tx, ty, hsh, palm = (hsh ushr 8 and 3) != 0, base = baseOf(ground, tx, ty))
                        count++
                    }
                    d += STEP
                }
                run += len
            }
        }
        // In yards, plantations, parks and woods: a jittered grid, denser in woods.
        val r = treeRange
        var y = -r
        while (y < r) {
            var x = -r
            while (x < r) {
                val hsh = WorldScene.mixHash((floor((x + ox) / GRID).toInt() * 73856093) xor (floor((y + oy) / GRID).toInt() * 19349663))
                val tx = x + ((hsh and 255) / 255f - 0.5f) * GRID * 0.8f
                val ty = y + ((hsh ushr 8 and 255) / 255f - 0.5f) * GRID * 0.8f
                if (tx * tx + ty * ty < r * r) {
                    val k = land.at(tx, ty)
                    val chance = when (k) {
                        AreaKind.FOREST -> 11
                        AreaKind.PLANTATION -> 10
                        AreaKind.PARK -> 5
                        AreaKind.RESIDENTIAL, LandRaster.NONE.toInt() and 0xFF -> 4
                        AreaKind.FARMLAND, AreaKind.GRASS -> 1
                        else -> 0
                    }
                    if ((hsh ushr 16 and 15) < chance && clear(land, tx, ty)) {
                        val palm = when (k) {
                            AreaKind.FOREST, AreaKind.PARK -> (hsh ushr 20 and 3) == 0
                            else -> (hsh ushr 20 and 3) != 0
                        }
                        tree(mb, tx, ty, hsh, palm, baseOf(ground, tx, ty))
                        count++
                    }
                }
                x += GRID
            }
            y += GRID
        }
        return count
    }

    /** Free of roads and roofs within about 2 m. */
    private fun clear(land: LandRaster, x: Float, y: Float): Boolean {
        for (dy in -1..1) for (dx in -1..1) {
            val k = land.at(x + dx * 2f, y + dy * 2f)
            if (k == LandRaster.ROAD.toInt() || k == LandRaster.BUILDING.toInt() || k == AreaKind.WATER) return false
        }
        return true
    }

    /**
     * One tree: a trunk (four thin sides) and crossed cards that the shader cuts into fronds
     * or leaves. extra carries the seed, so each tree looks a little different.
     */
    private fun baseOf(ground: Terrain, x: Float, y: Float): Float = if (ground.real) ground.at(x, y) - 0.2f else 0f

    private fun tree(mb: MeshBuilder, x: Float, y: Float, hsh: Int, palm: Boolean, base: Float = 0f) {
        val seed = (hsh ushr 10 and 255).toFloat()
        val height = if (palm) 8f + (hsh ushr 12 and 7) * 0.9f else 6f + (hsh ushr 12 and 7) * 0.7f
        val tw = if (palm) 0.17f else 0.24f
        // Palms lean a little.
        val la = (hsh ushr 15 and 255) / 255f * 2f * PI.toFloat()
        val lean = if (palm) 0.6f + (hsh ushr 23 and 3) * 0.35f else 0f
        val topX = x + cos(la) * lean; val topY = y + sin(la) * lean
        val trunkTop = base + if (palm) height else height * 0.45f
        for (s in 0 until 4) {
            val a0 = s * PI.toFloat() / 2 + PI.toFloat() / 4
            val a1 = a0 + PI.toFloat() / 2
            val nx = cos(a0 + PI.toFloat() / 4); val ny = sin(a0 + PI.toFloat() / 4)
            val bw = tw * 1.3f
            mb.quad(
                x + cos(a0) * bw, y + sin(a0) * bw, base, 0f, 0f,
                x + cos(a1) * bw, y + sin(a1) * bw, base, 1f, 0f,
                topX + cos(a1) * tw * 0.7f, topY + sin(a1) * tw * 0.7f, trunkTop, 1f, trunkTop - base,
                topX + cos(a0) * tw * 0.7f, topY + sin(a0) * tw * 0.7f, trunkTop, 0f, trunkTop - base,
                nx, ny, 0f, Mat.TRUNK, seed,
            )
        }
        // Crown: three crossed vertical cards (and one flat card for palms seen from above).
        val r = if (palm) 4.2f + (hsh ushr 26 and 3) * 0.4f else 3.0f + (hsh ushr 26 and 3) * 0.5f
        val cz = if (palm) trunkTop else base + height * 0.62f
        val z0 = if (palm) cz - r * 0.75f else cz - r
        val z1 = if (palm) cz + r * 0.55f else cz + r
        val mat = if (palm) Mat.PALM else Mat.CANOPY
        val turn = (hsh ushr 4 and 63) / 63f * PI.toFloat()
        for (c in 0 until 3) {
            val a = turn + c * PI.toFloat() / 3
            val dx = cos(a) * r; val dy = sin(a) * r
            // Normal sideways; the shader lights cards as round shapes.
            mb.quad(
                topX - dx, topY - dy, z0, 0f, 0f,
                topX + dx, topY + dy, z0, 1f, 0f,
                topX + dx, topY + dy, z1, 1f, 1f,
                topX - dx, topY - dy, z1, 0f, 1f,
                -sin(a), cos(a), 0f, mat, seed,
            )
        }
        if (palm) {
            mb.quad(
                topX - r, topY - r, cz + 0.2f, 0f, 0f,
                topX + r, topY - r, cz + 0.2f, 1f, 0f,
                topX + r, topY + r, cz + 0.2f, 1f, 1f,
                topX - r, topY + r, cz + 0.2f, 0f, 1f,
                0f, 0f, 1f, mat, seed + 256f,
            )
        }
    }

    /**
     * A ring of soft hills 2.5–3 km away, so the horizon is never a flat line. With real terrain
     * the ring starts where the drawn ground ends, at the ground's height there.
     */
    private fun hills(mb: MeshBuilder, ground: Terrain) {
        val n = 96
        val rIn = if (ground.real) Terrain.RANGE - 60f else 2400f
        val rOut = rIn + 500f
        for (k in 0 until n) {
            val a0 = k * 2 * PI.toFloat() / n
            val a1 = (k + 1) * 2 * PI.toFloat() / n
            val b0 = if (ground.real) ground.at(cos(a0) * rIn, sin(a0) * rIn) else 0f
            val b1 = if (ground.real) ground.at(cos(a1) * rIn, sin(a1) * rIn) else 0f
            val h0 = b0 + hill(a0); val h1 = b1 + hill(a1)
            mb.quad(
                cos(a0) * rIn, sin(a0) * rIn, b0 - 2f, a0, 0f,
                cos(a1) * rIn, sin(a1) * rIn, b1 - 2f, a1, 0f,
                cos(a1) * rOut, sin(a1) * rOut, h1, a1, 1f,
                cos(a0) * rOut, sin(a0) * rOut, h0, a0, 1f,
                -cos(a0) * HILL_N, -sin(a0) * HILL_N, 0.6f * HILL_N, Mat.HILLS, 0f,
            )
        }
    }

    private fun hill(a: Float): Float {
        val t = a * 180f / PI.toFloat()
        return 40f + 160f * (WorldScene.noise(t / 9f) * 0.65f + WorldScene.noise(t / 3f + 17f) * 0.35f)
    }

    /** Scales the hills' inward-leaning normal (−cos, −sin, 0.6) to unit length. */
    private val HILL_N = 1f / sqrt(1.36f)
    private const val STEP = 11f
    /** Longest piece of a road on real ground, metres. */
    private const val ROAD_STEP = 6f
    private const val MAX_ROAD_POINTS = 16384
    /** Roads and shoulders ride this far above real ground (on top of their usual small heights). */
    const val TERRAIN_LIFT = 0.12f
    private const val GRID = 7f
    private val WATER_W = floatArrayOf(14f, 9f, 3f, 1.5f)
}

/**
 * A small hatchback as triangles, in the car's own frame: x right, y forward, z up, metres,
 * the middle of the car at the origin. Body shells are rounded with a few sections; the
 * paint shader adds the gloss and reflections. Built once.
 */
object CarModel {
    const val LENGTH = 3.85f
    const val WIDTH = 1.74f

    fun build(): FloatArray {
        val mb = MeshBuilder(1024)
        // Lower body: a rounded box from the bumpers to the bonnet line.
        // Sections along y: (y, half width, bottom z, top z).
        val body = arrayOf(
            floatArrayOf(-1.92f, 0.80f, 0.26f, 0.88f),
            floatArrayOf(-1.80f, 0.86f, 0.22f, 0.95f),
            floatArrayOf(-1.20f, 0.87f, 0.20f, 0.97f),
            floatArrayOf(0.80f, 0.87f, 0.20f, 0.95f),
            floatArrayOf(1.55f, 0.85f, 0.22f, 0.84f),
            floatArrayOf(1.90f, 0.78f, 0.28f, 0.70f),
        )
        loft(mb, body, Mat.PAINT, roundness = 0.28f)
        // Cabin (the glass house), narrower and leaning: rear hatch steep, windscreen raked.
        val cabin = arrayOf(
            floatArrayOf(-1.78f, 0.80f, 0.95f, 0.97f),
            floatArrayOf(-1.55f, 0.72f, 0.96f, 1.47f),
            floatArrayOf(-0.20f, 0.70f, 0.96f, 1.52f),
            floatArrayOf(0.35f, 0.70f, 0.95f, 1.46f),
            floatArrayOf(0.95f, 0.80f, 0.94f, 0.96f),
        )
        loft(mb, cabin, Mat.PAINT, roundness = 0.18f, glassFrom = 1.03f, glassTo = 1.42f)
        // Wheels: tyres and rims (as short cylinders) under the arches.
        for (fx in floatArrayOf(-1.22f, 1.24f)) for (side in floatArrayOf(-1f, 1f)) wheel(mb, side * 0.74f, fx, side)
        // Rear: tail lights, plate, bumper trim, mirrors are left out (too small to see).
        val back = -1.925f
        flat(mb, -0.84f, -0.56f, 0.66f, 0.88f, back, Mat.TAIL)
        flat(mb, 0.56f, 0.84f, 0.66f, 0.88f, back, Mat.TAIL)
        flat(mb, -0.26f, 0.26f, 0.42f, 0.55f, back - 0.005f, Mat.PLATE)
        flat(mb, -0.82f, 0.82f, 0.26f, 0.38f, back - 0.002f, Mat.TRIM)
        // Shadow-catching underside so the road under the car is dark.
        mb.quad(-0.86f, -1.85f, 0.19f, 0f, 0f, 0.86f, -1.85f, 0.19f, 1f, 0f, 0.86f, 1.85f, 0.19f, 1f, 1f, -0.86f, 1.85f, 0.19f, 0f, 1f, 0f, 0f, -1f, Mat.TRIM, 0f)
        return mb.toArray()
    }

    /**
     * Joins cross-sections (y, half width, bottom, top) into a shell. Each section is a rounded
     * rectangle of 12 points; [roofMat] paints the top band (the roof over the glass).
     */
    private fun loft(mb: MeshBuilder, sec: Array<FloatArray>, mat: Float, roundness: Float, glassFrom: Float = 99f, glassTo: Float = -99f) {
        val ring = 16
        val px = Array(sec.size) { FloatArray(ring) }
        val pz = Array(sec.size) { FloatArray(ring) }
        for (s in sec.indices) {
            val hw = sec[s][1]; val z0 = sec[s][2]; val z1 = sec[s][3]
            val hz = (z1 - z0) / 2; val mz = (z0 + z1) / 2
            for (k in 0 until ring) {
                // Superellipse: |x|^p + |z|^p = 1, p from the roundness.
                val a = k * 2 * PI.toFloat() / ring
                val c = cos(a); val sn = sin(a)
                val p = 2f / (roundness.coerceIn(0.05f, 1f))
                val ex = Math.pow(abs(c).toDouble(), 2.0 / p).toFloat() * (if (c < 0) -1 else 1)
                val ez = Math.pow(abs(sn).toDouble(), 2.0 / p).toFloat() * (if (sn < 0) -1 else 1)
                px[s][k] = ex * hw
                pz[s][k] = mz + ez * hz
            }
        }
        for (s in 0 until sec.size - 1) {
            val y0 = sec[s][0]; val y1 = sec[s + 1][0]
            for (k in 0 until ring) {
                val k1 = (k + 1) % ring
                // Windows: the band between the waist and the roof.
                val mz = (pz[s][k] + pz[s][k1] + pz[s + 1][k] + pz[s + 1][k1]) / 4
                val m = if (mz in glassFrom..glassTo) Mat.GLASS else mat
                face(mb, px[s][k], y0, pz[s][k], px[s][k1], y0, pz[s][k1], px[s + 1][k1], y1, pz[s + 1][k1], px[s + 1][k], y1, pz[s + 1][k], m)
            }
        }
        // End caps (back and front) as fans.
        for (end in 0..1) {
            val s = if (end == 0) 0 else sec.size - 1
            val y = sec[s][0]
            val mz = (sec[s][2] + sec[s][3]) / 2
            val ny = if (end == 0) -1f else 1f
            for (k in 0 until ring) {
                val k1 = (k + 1) % ring
                val zMid = (pz[s][k] + pz[s][k1] + mz) / 3
                val capMat = if (zMid in glassFrom..glassTo) Mat.GLASS else mat
                if (end == 0) {
                    mb.triangle(0f, y, mz, 0.5f, 0.5f, px[s][k1], y, pz[s][k1], 0f, 0f, px[s][k], y, pz[s][k], 0f, 0f, 0f, ny, 0f, capMat, 1f)
                } else {
                    mb.triangle(0f, y, mz, 0.5f, 0.5f, px[s][k], y, pz[s][k], 0f, 0f, px[s][k1], y, pz[s][k1], 0f, 0f, 0f, ny, 0f, capMat, 1f)
                }
            }
        }
    }

    /** A quad with its own flat normal, outward from the car's middle line. */
    private fun face(
        mb: MeshBuilder,
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float,
        cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float, mat: Float,
    ) {
        val e1x = bx - ax; val e1y = by - ay; val e1z = bz - az
        val e2x = dx - ax; val e2y = dy - ay; val e2z = dz - az
        var nx = e1y * e2z - e1z * e2y
        var ny = e1z * e2x - e1x * e2z
        var nz = e1x * e2y - e1y * e2x
        // Outward: away from the car's centre line.
        val mx = (ax + bx + cx + dx) / 4; val mz = (az + bz + cz + dz) / 4 - 0.7f
        if (nx * mx + nz * mz < 0f) { nx = -nx; ny = -ny; nz = -nz }
        val l = sqrt(nx * nx + ny * ny + nz * nz)
        if (l < 1e-6f) return
        mb.quad(ax, ay, az, 0f, 0f, bx, by, bz, 1f, 0f, cx, cy, cz, 1f, 1f, dx, dy, dz, 0f, 1f, nx / l, ny / l, nz / l, mat, 0f)
    }

    private fun wheel(mb: MeshBuilder, x: Float, y: Float, side: Float) {
        val r = 0.31f; val w = 0.2f
        val n = 14
        val xo = x + side * w / 2; val xi = x - side * w / 2
        for (k in 0 until n) {
            val a0 = k * 2 * PI.toFloat() / n; val a1 = (k + 1) * 2 * PI.toFloat() / n
            val y0 = y + cos(a0) * r; val z0 = r + sin(a0) * r
            val y1 = y + cos(a1) * r; val z1 = r + sin(a1) * r
            val ny = cos((a0 + a1) / 2); val nz = sin((a0 + a1) / 2)
            mb.quad(xi, y0, z0, 0f, 0f, xo, y0, z0, 1f, 0f, xo, y1, z1, 1f, 1f, xi, y1, z1, 0f, 1f, 0f, ny, nz, Mat.TYRE, 0f)
            // Outer face: rim in the middle, tyre round it.
            mb.triangle(xo, y, r, 0.5f, 0.5f, xo, y0, z0, 0f, 0f, xo, y1, z1, 1f, 1f, side, 0f, 0f, Mat.RIM, 0f)
        }
    }

    /**
     * Blue arrows on the road ahead of the car (in the car's frame, drawn with its matrix):
     * [CHEVRONS] quads; the shader cuts the arrow shape out of each.
     */
    fun chevrons(): FloatArray {
        val mb = MeshBuilder(CHEVRONS * 6)
        for (k in 0 until CHEVRONS) {
            val y = 8f + k * 4.5f
            val w = 0.9f; val l = 1.3f; val z = 0.32f
            mb.quad(-w, y, z, 0f, 0f, w, y, z, 1f, 0f, w, y + l, z, 1f, 1f, -w, y + l, z, 0f, 1f, 0f, 0f, 1f, Mat.CHEVRON, 0f)
        }
        return mb.toArray()
    }

    const val CHEVRONS = 3

    /** A flat panel on the back of the car (it faces −y). */
    private fun flat(mb: MeshBuilder, x0: Float, x1: Float, z0: Float, z1: Float, y: Float, mat: Float) {
        mb.quad(x1, y, z0, 1f, 0f, x0, y, z0, 0f, 0f, x0, y, z1, 0f, 1f, x1, y, z1, 1f, 1f, 0f, -1f, 0f, mat, 0f)
    }
}

/**
 * Light for the realistic view: a warm afternoon sun from the south-west by day, a pale moon at
 * night, sky and ground light, haze. Colours are linear (the shaders tone-map them).
 */
class WorldLighting(val night: Boolean) {
    /** Unit vector toward the sun (x east, y north, z up). */
    val sun: FloatArray = if (night) unit(0.3f, 0.5f, 0.6f) else unit(-0.55f, -0.62f, 0.56f)
    val sunColor = if (night) floatArrayOf(0.10f, 0.12f, 0.18f) else floatArrayOf(2.0f, 1.85f, 1.6f)
    val skyLight = if (night) floatArrayOf(0.035f, 0.045f, 0.075f) else floatArrayOf(0.30f, 0.37f, 0.50f)
    val bounce = if (night) floatArrayOf(0.02f, 0.02f, 0.025f) else floatArrayOf(0.16f, 0.15f, 0.12f)
    val zenith = if (night) floatArrayOf(0.004f, 0.006f, 0.016f) else floatArrayOf(0.10f, 0.25f, 0.62f)
    val horizon = if (night) floatArrayOf(0.03f, 0.04f, 0.07f) else floatArrayOf(0.62f, 0.72f, 0.82f)
    val fog = if (night) floatArrayOf(0.03f, 0.04f, 0.065f) else floatArrayOf(0.60f, 0.69f, 0.78f)
    val fogDensity = if (night) 0.0024f else 0.0013f

    /**
     * The shadow camera: looks along the sunlight at [cx], [cy] (relative to the build origin)
     * and height [cz], covering ±[extent] metres. Column-major, for GL.
     */
    fun shadowMatrix(out: FloatArray, cx: Float, cy: Float, extent: Float = 90f, cz: Float = 0f) {
        val d = 300f
        // Light camera axes: back = toward the sun, right = up × back, up = back × right.
        val bx = sun[0]; val by = sun[1]; val bz = sun[2]
        var rx = -by; var ry = bx; var rz = 0f
        val rl = sqrt(rx * rx + ry * ry).coerceAtLeast(1e-4f)
        rx /= rl; ry /= rl
        val ux = by * rz - bz * ry; val uy = bz * rx - bx * rz; val uz = bx * ry - by * rx
        val ex = cx + bx * d; val ey = cy + by * d; val ez = cz + bz * d
        // Orthographic box: x, y in ±extent, depth 1..2d.
        val sx = 1f / extent; val sz = -2f / (2 * d - 1f); val tz = -(2 * d + 1f) / (2 * d - 1f)
        val tx = -(rx * ex + ry * ey + rz * ez); val ty = -(ux * ex + uy * ey + uz * ez); val tb = -(bx * ex + by * ey + bz * ez)
        out[0] = sx * rx; out[4] = sx * ry; out[8] = sx * rz; out[12] = sx * tx
        out[1] = sx * ux; out[5] = sx * uy; out[9] = sx * uz; out[13] = sx * ty
        out[2] = sz * bx; out[6] = sz * by; out[10] = sz * bz; out[14] = sz * tb + tz
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }

    private fun unit(x: Float, y: Float, z: Float): FloatArray {
        val l = sqrt(x * x + y * y + z * z)
        return floatArrayOf(x / l, y / l, z / l)
    }
}

/** Column-major 4 × 4 matrix helpers for the GPU, without android.opengl (so they are testable). */
object Mat4 {
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
    }

    /** Inverse of a general 4 × 4 matrix (for the sky's view rays). False when it has none. */
    fun invert(out: FloatArray, m: FloatArray): Boolean {
        val inv = FloatArray(16)
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10]
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10]
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9]
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9]
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10]
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10]
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9]
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9]
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6]
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6]
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5]
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5]
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6]
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6]
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5]
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5]
        val det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12]
        if (abs(det) < 1e-12f) return false
        for (i in 0 until 16) out[i] = inv[i] / det
        return true
    }

    /**
     * The car's model matrix: tilt nose up by [pitchDeg] and right side down by [rollDeg], turn
     * by [headingDeg] (car forward = +y in its own frame), then move to [x], [y], [z].
     */
    fun car(out: FloatArray, x: Float, y: Float, headingDeg: Float, z: Float = 0f, pitchDeg: Float = 0f, rollDeg: Float = 0f) {
        val h = headingDeg * PI.toFloat() / 180f
        val p = pitchDeg * PI.toFloat() / 180f
        val r = rollDeg * PI.toFloat() / 180f
        val ch = cos(h); val sh = sin(h); val cp = cos(p); val sp = sin(p); val cr = cos(r); val sr = sin(r)
        // M = H · Rx(pitch) · Ry(roll). H: car +x right → world (cos h, −sin h, 0), +y → (sin h, cos h, 0).
        // Rx·Ry columns: x → (cr, sp·sr, −cp·sr), y → (0, cp, sp), z → (sr, −sp·cr, cp·cr).
        fun col(o: Int, a: Float, b: Float, c: Float) {
            out[o] = ch * a + sh * b
            out[o + 1] = -sh * a + ch * b
            out[o + 2] = c
            out[o + 3] = 0f
        }
        col(0, cr, sp * sr, -cp * sr)
        col(4, 0f, cp, sp)
        col(8, sr, -sp * cr, cp * cr)
        out[12] = x; out[13] = y; out[14] = z; out[15] = 1f
    }

    /**
     * Turns a view matrix in place so the camera looks up by [deg] (down when negative):
     * view = Rx(−deg) · view, in camera space.
     */
    fun tiltView(view: FloatArray, deg: Float) {
        if (deg == 0f) return
        val a = -deg * PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        for (col in 0 until 4) {
            val y = view[col * 4 + 1]; val z = view[col * 4 + 2]
            view[col * 4 + 1] = c * y - s * z
            view[col * 4 + 2] = s * y + c * z
        }
    }
}
