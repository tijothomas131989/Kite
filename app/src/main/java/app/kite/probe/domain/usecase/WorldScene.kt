package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Shapes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * The world view on Home (D76): a chase camera behind the car over the offline map,
 * drawn as flat-shaded polygons. No textures, no GPU code and no library: the scene
 * is a list of screen polygons, back to front, which the app paints with a Canvas.
 * Everything here is plain Kotlin, unit-tested on the JVM, and allocates nothing per frame.
 *
 * Map metres: x east, y north, z up (LocalProjection). Headings: degrees from north, clockwise.
 */

/** Filled polygons in screen pixels, in paint order. Preallocated and reused every frame. */
class DisplayList(maxPoints: Int = 80_000, maxPolygons: Int = 16_000) {
    val xy = FloatArray(maxPoints * 2)
    /** Polygon i has points [start]\[i] until [start]\[i+1]. */
    val start = IntArray(maxPolygons + 1)
    val color = IntArray(maxPolygons)
    var count = 0
        private set
    /** True when the list ran out of room this frame (the rest was left out). */
    var full = false
        private set

    fun clear() {
        count = 0
        start[0] = 0
        full = false
    }

    /** Adds [n] points from [src] (x, y pairs) as one polygon. */
    fun add(src: FloatArray, n: Int, argb: Int) {
        if (n < 3) return
        val at = start[count]
        if (count >= color.size || at + n > xy.size / 2) { full = true; return }
        System.arraycopy(src, 0, xy, at * 2, n * 2)
        color[count] = argb
        count++
        start[count] = at + n
    }
}

/**
 * A pinhole camera behind and above the car, looking along its heading, tilted down a little.
 * [aim] places the horizon and the car at fixed heights on the screen, so the layout over
 * the picture (status bar on top, gauges at the bottom) never hides the car.
 */
class ChaseCamera {
    var eyeX = 0f; private set
    var eyeY = 0f; private set
    var eyeZ = 0f; private set
    var focal = 1f; private set
    var cx = 0f; private set
    var cy = 0f; private set
    var horizonY = 0f; private set
    var headingDeg = 0f; private set
    var width = 0f; private set
    var height = 0f; private set
    /** Forward and right unit vectors on the ground. */
    var fx = 0f; private set
    var fy = 1f; private set
    var rx = 1f; private set
    var ry = 0f; private set
    /** Cosine and sine of the downward tilt. */
    var cp = 1f; private set
    var sp = 0f; private set

    /**
     * Aims at a car at [carX], [carY] heading [heading]. The camera sits [back] metres behind it,
     * [up] metres high, tilted down by [pitchDeg]; the horizon lands at [horizonFrac] of the
     * screen height and the car's ground point at [carFrac].
     */
    fun aim(
        carX: Float, carY: Float, heading: Float, w: Float, h: Float,
        horizonFrac: Float = 0.34f, carFrac: Float = 0.60f,
        back: Float = 7.5f, up: Float = 3.0f, pitchDeg: Float = 7f,
    ) {
        width = w; height = h; headingDeg = heading
        val p = pitchDeg * PI.toFloat() / 180f
        val a = atan(up / back)
        cp = cos(p); sp = sin(p)
        focal = ((carFrac - horizonFrac) * h / (tan(a - p) + tan(p))).coerceAtLeast(1f)
        horizonY = horizonFrac * h
        cy = horizonY + focal * tan(p)
        cx = w / 2
        val hr = heading * PI.toFloat() / 180f
        fx = sin(hr); fy = cos(hr)
        rx = cos(hr); ry = -sin(hr)
        eyeX = carX - fx * back
        eyeY = carY - fy * back
        eyeZ = up
    }

    /** Lifts the camera by [dz] metres (the ground's height, for the GPU view on real terrain, D84). */
    fun raise(dz: Float) {
        eyeZ += dz
    }

    /** Distance in front of the camera along its view axis (negative: behind). */
    fun depth(x: Float, y: Float, z: Float): Float {
        val f = (x - eyeX) * fx + (y - eyeY) * fy
        return f * cp - (z - eyeZ) * sp
    }

    /** Camera space into [out] at [o]: right, up, depth. */
    fun toCamera(x: Float, y: Float, z: Float, out: FloatArray, o: Int) {
        val dx = x - eyeX
        val dy = y - eyeY
        val f = dx * fx + dy * fy
        val u = z - eyeZ
        out[o] = dx * rx + dy * ry
        out[o + 1] = f * sp + u * cp
        out[o + 2] = f * cp - u * sp
    }

    fun screenX(right: Float, depth: Float) = cx + focal * right / depth
    fun screenY(up: Float, depth: Float) = cy - focal * up / depth

    /** Screen point of a world point into [out] (x, y); false when it is behind the near plane. */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        toCamera(x, y, z, tmp, 0)
        if (tmp[2] < NEAR) return false
        out[0] = screenX(tmp[0], tmp[2])
        out[1] = screenY(tmp[1], tmp[2])
        return true
    }

    private val tmp = FloatArray(3)

    /**
     * The same view as a GL view matrix (column-major), with world positions taken relative to
     * [ox], [oy] (the GPU keeps coordinates small that way). World: x east, y north, z up.
     */
    fun viewMatrix(out: FloatArray, ox: Float, oy: Float) {
        // Camera axes in the world: right, up, and back (GL looks down −z).
        val r0 = rx; val r1 = ry; val r2 = 0f
        val u0 = fx * sp; val u1 = fy * sp; val u2 = cp
        val b0 = -fx * cp; val b1 = -fy * cp; val b2 = sp
        val ex = eyeX - ox; val ey = eyeY - oy; val ez = eyeZ
        out[0] = r0; out[4] = r1; out[8] = r2; out[12] = -(r0 * ex + r1 * ey + r2 * ez)
        out[1] = u0; out[5] = u1; out[9] = u2; out[13] = -(u0 * ex + u1 * ey + u2 * ez)
        out[2] = b0; out[6] = b1; out[10] = b2; out[14] = -(b0 * ex + b1 * ey + b2 * ez)
        out[3] = 0f; out[7] = 0f; out[11] = 0f; out[15] = 1f
    }

    /** A GL projection matrix (column-major) that puts points where [project] does. */
    fun projectionMatrix(out: FloatArray, near: Float, far: Float) {
        java.util.Arrays.fill(out, 0f)
        out[0] = 2f * focal / width
        out[5] = 2f * focal / height
        out[8] = 1f - 2f * cx / width
        out[9] = 2f * cy / height - 1f
        out[10] = -(far + near) / (far - near)
        out[11] = -1f
        out[14] = -2f * far * near / (far - near)
    }

    companion object {
        /** Nothing closer than this is drawn (metres). */
        const val NEAR = 0.4f
    }
}

/**
 * The map's roads, buildings, areas and waterways bucketed in cells, so a frame only looks at what
 * is near the car. Made once per map file, off the main thread.
 */
class WorldIndex(val pack: MapPack, private val cell: Float = 200f) {
    val proj = LocalProjection(pack.lat0, pack.lon0)
    private val minX = proj.x(pack.west)
    private val minY = proj.y(pack.south)
    private val cols = max(1, ((proj.x(pack.east) - minX) / cell).toInt() + 1)
    private val rows = max(1, ((proj.y(pack.north) - minY) / cell).toInt() + 1)
    private val cells = cols * rows

    /** One layer: feature boxes, and the features of each cell (by box centre) with the cell's union box. */
    inner class Layer(val s: Shapes) {
        val box = FloatArray(s.count * 4)
        val cellStart = IntArray(cells + 1)
        val items = IntArray(s.count)
        val cellBox = FloatArray(cells * 4)

        init {
            val cellOf = IntArray(s.count)
            for (i in 0 until s.count) {
                var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                for (k in s.starts[i] until s.starts[i + 1]) {
                    val x = s.xy[k * 2]; val y = s.xy[k * 2 + 1]
                    if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                }
                box[i * 4] = x0; box[i * 4 + 1] = y0; box[i * 4 + 2] = x1; box[i * 4 + 3] = y1
                val c = if (x0 > x1) 0 else cellAt((x0 + x1) / 2, (y0 + y1) / 2)
                cellOf[i] = c
                cellStart[c + 1]++
            }
            for (c in 0 until cells) cellStart[c + 1] += cellStart[c]
            val fill = cellStart.copyOf()
            for (c in 0 until cells) {
                cellBox[c * 4] = Float.MAX_VALUE; cellBox[c * 4 + 1] = Float.MAX_VALUE
                cellBox[c * 4 + 2] = -Float.MAX_VALUE; cellBox[c * 4 + 3] = -Float.MAX_VALUE
            }
            for (i in 0 until s.count) {
                val c = cellOf[i]
                items[fill[c]++] = i
                if (box[i * 4] > box[i * 4 + 2]) continue
                cellBox[c * 4] = min(cellBox[c * 4], box[i * 4]); cellBox[c * 4 + 1] = min(cellBox[c * 4 + 1], box[i * 4 + 1])
                cellBox[c * 4 + 2] = max(cellBox[c * 4 + 2], box[i * 4 + 2]); cellBox[c * 4 + 3] = max(cellBox[c * 4 + 3], box[i * 4 + 3])
            }
        }

        /** Calls [action] for every feature whose box meets the box x0..x1, y0..y1. */
        inline fun near(x0: Float, y0: Float, x1: Float, y1: Float, action: (Int) -> Unit) {
            for (c in 0 until cellStart.size - 1) {
                if (cellBox[c * 4] > x1 || cellBox[c * 4 + 2] < x0 || cellBox[c * 4 + 1] > y1 || cellBox[c * 4 + 3] < y0) continue
                for (k in cellStart[c] until cellStart[c + 1]) {
                    val i = items[k]
                    if (box[i * 4] > x1 || box[i * 4 + 2] < x0 || box[i * 4 + 1] > y1 || box[i * 4 + 3] < y0) continue
                    action(i)
                }
            }
        }
    }

    private fun cellAt(x: Float, y: Float): Int {
        val c = ((x - minX) / cell).toInt().coerceIn(0, cols - 1)
        val r = ((y - minY) / cell).toInt().coerceIn(0, rows - 1)
        return r * cols + c
    }

    val roads = Layer(pack.roads)
    val buildings = Layer(pack.buildings)
    val areas = Layer(pack.areas)
    val waterways = Layer(pack.waterways)
}

/** Where the car sits on the road: the nearest drivable road that runs its way. */
class RoadSnap {
    /** Road index, or -1 when no road is near. */
    var road = -1; private set
    var x = 0f; private set
    var y = 0f; private set
    /** Distance along the road from its first point, metres. */
    var along = 0f; private set
    /** +1 when the car drives in the road's point order, −1 against it. */
    var sign = 1; private set
    var distance = 0f; private set

    /**
     * Finds the road within [maxM] of [px], [py] that best fits [heading] (null heading: nearest).
     * Tracks and paths are left out.
     */
    fun find(index: WorldIndex, px: Float, py: Float, heading: Float?, maxM: Float = 15f): Boolean {
        road = -1
        val roads = index.pack.roads
        var best = Float.MAX_VALUE
        val hx = heading?.let { sin(it * PI.toFloat() / 180f) } ?: 0f
        val hy = heading?.let { cos(it * PI.toFloat() / 180f) } ?: 0f
        index.roads.near(px - maxM, py - maxM, px + maxM, py + maxM) { i ->
            if (roads.cls[i] >= RoadClass.TRACK) return@near
            var run = 0f
            for (k in roads.starts[i] until roads.starts[i + 1] - 1) {
                val x0 = roads.xy[k * 2]; val y0 = roads.xy[k * 2 + 1]
                val dx = roads.xy[k * 2 + 2] - x0; val dy = roads.xy[k * 2 + 3] - y0
                val len2 = dx * dx + dy * dy
                val len = sqrt(len2)
                if (len2 > 0f) {
                    val t = (((px - x0) * dx + (py - y0) * dy) / len2).coerceIn(0f, 1f)
                    val fx = x0 + dx * t; val fy = y0 + dy * t
                    val d = sqrt((px - fx) * (px - fx) + (py - fy) * (py - fy))
                    if (d <= maxM) {
                        val align = if (heading == null) 1f else (dx * hx + dy * hy) / len
                        // Distance plus a penalty for a road that crosses the car's way.
                        val score = d + 10f * (1f - abs(align))
                        if (score < best) {
                            best = score; road = i; x = fx; y = fy; along = run + len * t; distance = d
                            sign = if (align >= 0f) 1 else -1
                            if ((roads.flags[i].toInt() and 1) != 0) sign = 1
                        }
                    }
                }
                run += len
            }
        }
        return road >= 0
    }
}

/** Colours of the world for day or night, as ARGB. */
class WorldColors(val night: Boolean) {
    val skyTop = if (night) 0xFF04060C.toInt() else 0xFF3E7CC4.toInt()
    val skyLow = if (night) 0xFF1B2436.toInt() else 0xFFC9DDEB.toInt()
    val fog = skyLow
    val ground = if (night) 0xFF0F1712.toInt() else 0xFF7FA05A.toInt()
    val treeline = if (night) 0xFF0A110C.toInt() else 0xFF3F6B3A.toInt()
    val road = if (night) 0xFF2A2E34.toInt() else 0xFF5C6168.toInt()
    val roadMinor = if (night) 0xFF30343A.toInt() else 0xFF767A80.toInt()
    val roadEdge = if (night) 0xFF8A8F96.toInt() else 0xFFE9ECEF.toInt()
    val marking = if (night) 0xFFB9BDC2.toInt() else 0xFFF4F4F0.toInt()
    val water = if (night) 0xFF0E2238.toInt() else 0xFF4A86B8.toInt()
    val chevron = 0xE02D8CFF.toInt()
    val shadow = 0x4D000000
    val trunk = if (night) 0xFF2A2018.toInt() else 0xFF6B5034.toInt()
    val leaf = if (night) 0xFF13261A.toInt() else 0xFF2F6E35.toInt()
    val leafLight = if (night) 0xFF1A3322.toInt() else 0xFF4C8F45.toInt()
    val palm = if (night) 0xFF17301C.toInt() else 0xFF3E7D3A.toInt()
    val roofTile = if (night) 0xFF4A2318.toInt() else 0xFFB4553A.toInt()
    val tail = if (night) 0xFFFF3B30.toInt() else 0xFFC8231C.toInt()
    val glass = if (night) 0xFF0A0E14.toInt() else 0xFF1E2833.toInt()
    val plate = 0xFFF2F2EE.toInt()
    val tyre = 0xFF141414.toInt()
    /** Kerala houses: cream, pale yellow, pale green, sky blue, peach, white. */
    val walls = if (night) {
        intArrayOf(0xFF3A3A36.toInt(), 0xFF3A382C.toInt(), 0xFF2F3A32.toInt(), 0xFF2C3540.toInt(), 0xFF3E3430.toInt(), 0xFF404244.toInt())
    } else {
        intArrayOf(0xFFEDE6D6.toInt(), 0xFFF1E3A6.toInt(), 0xFFCFE3C8.toInt(), 0xFFC6DCEB.toInt(), 0xFFF0CDB4.toInt(), 0xFFF5F5F2.toInt())
    }

    fun area(kind: Int): Int = when (kind) {
        AreaKind.WATER, AreaKind.WETLAND -> water
        AreaKind.FOREST, AreaKind.PLANTATION -> if (night) 0xFF0C150F.toInt() else 0xFF5B8445.toInt()
        AreaKind.PARK, AreaKind.GRASS -> if (night) 0xFF122017.toInt() else 0xFF8DB565.toInt()
        AreaKind.FARMLAND -> if (night) 0xFF141E12.toInt() else 0xFF9CB86A.toInt()
        AreaKind.RESIDENTIAL -> if (night) 0xFF161B17.toInt() else 0xFF94A27A.toInt()
        AreaKind.COMMERCIAL, AreaKind.INDUSTRIAL -> if (night) 0xFF1A1C1E.toInt() else 0xFFA5A79A.toInt()
        else -> ground
    }
}

/**
 * Builds the picture for one frame: ground, areas, water, roads and markings, the blue arrows ahead,
 * then buildings, roadside trees and the car, far to near. Reads the map, never changes it.
 */
class WorldScene(val index: WorldIndex) {
    /** The frame's polygons (made on first use: the GPU view never needs them). */
    val out by lazy { DisplayList() }
    val camera = ChaseCamera()
    val snap = RoadSnap()
    var colors = WorldColors(false)

    /** The road under the car this frame, or -1. */
    val road get() = snap.road
    /** Speed limit of that road in km/h from the map, or null. */
    val speedLimit: Int? get() = snap.road.takeIf { it >= 0 }?.let { (index.pack.roads.maxSpeed[it].toInt() and 0xFF).takeIf { v -> v > 0 } }
    val roadName: String? get() = snap.road.takeIf { it >= 0 }?.let { index.pack.names.getOrNull(index.pack.roads.name[it]) }?.takeIf { it.isNotBlank() }

    // Work buffers: camera space (right, up, depth) and screen (x, y).
    private val cam = FloatArray(MAX_POLY * 3)
    private val clip = FloatArray(MAX_POLY * 3 + 6)
    private val scr = FloatArray(MAX_POLY * 2 + 4)
    private val w3 = FloatArray(16 * 3)
    private val tmp2 = FloatArray(2)

    // Objects sorted far to near: kind, index, depth.
    private val objKind = IntArray(MAX_OBJECTS)
    private val objIndex = IntArray(MAX_OBJECTS)
    private val objKey = FloatArray(MAX_OBJECTS)
    private var objects = 0
    private val visRoads = IntArray(MAX_ROADS)
    private var roadsShown = 0

    // Roadside trees for this frame.
    private val treeX = FloatArray(MAX_TREES)
    private val treeY = FloatArray(MAX_TREES)
    private val treeH = FloatArray(MAX_TREES)
    private val treePalm = BooleanArray(MAX_TREES)
    private val treeSeed = IntArray(MAX_TREES)
    private var trees = 0

    // Wall order inside one building.
    private val faceKey = FloatArray(MAX_POLY)
    private val faceIdx = IntArray(MAX_POLY)

    /** The car's pose used for drawing (after snapping to the lane). */
    var carX = 0f; private set
    var carY = 0f; private set
    var carHeading = 0f; private set
    var carColor = 0xFFB8BEC6.toInt()

    /**
     * Puts the car on its lane: the nearest road that runs its way, on the left half (India
     * drives on the left). Without a road near, the car stays where GPS put it.
     */
    fun place(x: Float, y: Float, heading: Float, onLane: Boolean = true) {
        carX = x; carY = y; carHeading = heading
        if (!snap.find(index, x, y, heading) || !onLane) return
        val roads = index.pack.roads
        val i = snap.road
        val wM = RoadStyle.widthM(roads.cls[i].toInt(), roads.widthDm[i])
        val oneWay = (roads.flags[i].toInt() and 1) != 0
        val h = Along.at(roads, i, snap.along, tmp2).let { if (snap.sign < 0) HeadingRules.norm(it + 180f) else it }
        val off = when {
            wM < 5f -> 0f
            oneWay -> if (wM >= 6.5f) min(wM / 4f, 1.9f) else 0f
            else -> min(wM / 4f, 1.9f)
        }
        val hr = h * PI.toFloat() / 180f
        // Left of the way: (−cos h, +sin h).
        carX = tmp2[0] - cos(hr) * off
        carY = tmp2[1] + sin(hr) * off
        carHeading = h
    }

    /** Builds the frame for a screen of [w] × [h] pixels. Call [place] first. */
    fun build(w: Float, h: Float, horizonFrac: Float = 0.34f, carFrac: Float = 0.62f) {
        out.clear()
        camera.aim(carX, carY, carHeading, w, h, horizonFrac, carFrac)
        val c = colors
        // Ground below the horizon, and a line of distant trees on it.
        scr[0] = -10f; scr[1] = camera.horizonY; scr[2] = w + 10f; scr[3] = camera.horizonY
        scr[4] = w + 10f; scr[5] = h + 10f; scr[6] = -10f; scr[7] = h + 10f
        out.add(scr, 4, c.ground)
        treeline(w, h)

        val ex = camera.eyeX; val ey = camera.eyeY
        // Areas and water first, then rivers, then roads by class (small under big).
        index.areas.near(ex - AREA_RANGE, ey - AREA_RANGE, ex + AREA_RANGE, ey + AREA_RANGE) { i ->
            val kind = index.pack.areas.kind[i].toInt()
            if (kind == AreaKind.OTHER) return@near
            if (!boxAhead(index.areas.box, i)) return@near
            groundPolygon(index.pack.areas, i, fogged(c.area(kind), boxDistance(index.areas.box, i)))
        }
        val ww = index.pack.waterways
        index.waterways.near(ex - ROAD_RANGE, ey - ROAD_RANGE, ex + ROAD_RANGE, ey + ROAD_RANGE) { i ->
            if (!boxAhead(index.waterways.box, i)) return@near
            val width = WATERWAY_W[ww.kind[i].toInt().coerceIn(0, WATERWAY_W.size - 1)]
            ribbon(ww, i, width, c.water, ROAD_RANGE)
        }
        roadsShown = 0
        index.roads.near(ex - ROAD_RANGE, ey - ROAD_RANGE, ex + ROAD_RANGE, ey + ROAD_RANGE) { i ->
            if (roadsShown < MAX_ROADS && boxAhead(index.roads.box, i)) visRoads[roadsShown++] = i
        }
        val roads = index.pack.roads
        for (cls in RoadClass.COUNT - 1 downTo 0) {
            for (k in 0 until roadsShown) {
                val i = visRoads[k]
                if (roads.cls[i].toInt() != cls) continue
                val wM = RoadStyle.widthM(cls, roads.widthDm[i])
                if (cls <= RoadClass.SECONDARY) ribbon(roads, i, wM + 0.45f, c.roadEdge, ROAD_RANGE)
                ribbon(roads, i, wM, if (cls >= RoadClass.SERVICE) c.roadMinor else c.road, ROAD_RANGE)
            }
        }
        for (k in 0 until roadsShown) {
            val i = visRoads[k]
            val cls = roads.cls[i].toInt()
            val wM = RoadStyle.widthM(cls, roads.widthDm[i])
            if (cls <= RoadClass.RESIDENTIAL && wM >= 5.5f) dashes(i)
        }
        chevrons()
        shadow()

        // Buildings, trees and the car, far to near.
        objects = 0
        val b = index.pack.buildings
        index.buildings.near(ex - BUILDING_RANGE, ey - BUILDING_RANGE, ex + BUILDING_RANGE, ey + BUILDING_RANGE) { i ->
            if (objects >= MAX_OBJECTS || b.points(i) < 3 || !boxAhead(index.buildings.box, i)) return@near
            val bx = (index.buildings.box[i * 4] + index.buildings.box[i * 4 + 2]) / 2
            val by = (index.buildings.box[i * 4 + 1] + index.buildings.box[i * 4 + 3]) / 2
            addObject(KIND_BUILDING, i, camera.depth(bx, by, 0f))
        }
        plantTrees()
        for (t in 0 until trees) {
            val d = camera.depth(treeX[t], treeY[t], 0f)
            if (d > CameraNear && objects < MAX_OBJECTS) addObject(KIND_TREE, t, d)
        }
        if (objects < MAX_OBJECTS) addObject(KIND_CAR, 0, camera.depth(carX, carY, 0f))
        sortObjects()
        for (o in 0 until objects) {
            when (objKind[o]) {
                KIND_BUILDING -> building(objIndex[o])
                KIND_TREE -> tree(objIndex[o], objKey[o])
                else -> car()
            }
        }
    }

    // ------------------------------------------------------------ helpers

    private fun addObject(kind: Int, i: Int, key: Float) {
        objKind[objects] = kind; objIndex[objects] = i; objKey[objects] = key; objects++
    }

    /** Insertion sort is fine for a few hundred nearly sorted items, and allocates nothing. */
    private fun sortObjects() {
        for (a in 1 until objects) {
            val k = objKey[a]; val kind = objKind[a]; val idx = objIndex[a]
            var b = a - 1
            while (b >= 0 && objKey[b] < k) {
                objKey[b + 1] = objKey[b]; objKind[b + 1] = objKind[b]; objIndex[b + 1] = objIndex[b]; b--
            }
            objKey[b + 1] = k; objKind[b + 1] = kind; objIndex[b + 1] = idx
        }
    }

    /** False when the whole box is behind the camera or well outside the sides of the view. */
    private fun boxAhead(box: FloatArray, i: Int): Boolean {
        val x0 = box[i * 4]; val y0 = box[i * 4 + 1]; val x1 = box[i * 4 + 2]; val y1 = box[i * 4 + 3]
        if (x0 > x1) return false
        var ahead = false
        var left = 0; var right = 0
        val slope = (camera.width / 2) / camera.focal * 1.15f + 0.05f
        for (corner in 0 until 4) {
            val x = if ((corner and 1) == 0) x0 else x1
            val y = if ((corner and 2) == 0) y0 else y1
            val dx = x - camera.eyeX; val dy = y - camera.eyeY
            val f = dx * camera.fx + dy * camera.fy
            val r = dx * camera.rx + dy * camera.ry
            if (f > CameraNear) ahead = true
            val fa = max(f, 0.01f)
            if (r < -slope * fa - 4f) left++
            if (r > slope * fa + 4f) right++
        }
        return ahead && left < 4 && right < 4
    }

    private fun boxDistance(box: FloatArray, i: Int): Float {
        val dx = max(0f, max(box[i * 4] - camera.eyeX, camera.eyeX - box[i * 4 + 2]))
        val dy = max(0f, max(box[i * 4 + 1] - camera.eyeY, camera.eyeY - box[i * 4 + 3]))
        return sqrt(dx * dx + dy * dy)
    }

    private fun fogged(argb: Int, d: Float): Int {
        val t = ((d - FOG_START) / (FOG_END - FOG_START)).coerceIn(0f, 1f)
        return if (t <= 0f) argb else mix(argb, colors.fog, t * t * (3 - 2 * t) * 0.85f)
    }

    /** Clips the camera-space polygon in [cam] ([n] points) to the near plane, projects it, adds it. */
    private fun emit(n: Int, argb: Int) {
        var m = 0
        for (k in 0 until n) {
            val a = k * 3
            val b = ((k + 1) % n) * 3
            val da = cam[a + 2]; val db = cam[b + 2]
            val ina = da >= CameraNear
            if (ina) {
                if (m >= MAX_POLY) break
                clip[m * 3] = cam[a]; clip[m * 3 + 1] = cam[a + 1]; clip[m * 3 + 2] = da; m++
            }
            if (ina != (db >= CameraNear)) {
                if (m >= MAX_POLY) break
                val t = (CameraNear - da) / (db - da)
                clip[m * 3] = cam[a] + (cam[b] - cam[a]) * t
                clip[m * 3 + 1] = cam[a + 1] + (cam[b + 1] - cam[a + 1]) * t
                clip[m * 3 + 2] = CameraNear
                m++
            }
        }
        if (m < 3) return
        for (k in 0 until m) {
            scr[k * 2] = camera.screenX(clip[k * 3], clip[k * 3 + 2])
            scr[k * 2 + 1] = camera.screenY(clip[k * 3 + 1], clip[k * 3 + 2])
        }
        out.add(scr, m, argb)
    }

    /** A flat polygon on the ground (an area). Very long outlines are thinned to fit the buffer. */
    private fun groundPolygon(s: Shapes, i: Int, argb: Int) {
        val a = s.starts[i]; val n = s.points(i)
        val step = (n + MAX_POLY / 2 - 1) / (MAX_POLY / 2)
        var m = 0
        var k = 0
        while (k < n) {
            camera.toCamera(s.xy[(a + k) * 2], s.xy[(a + k) * 2 + 1], 0f, cam, m * 3); m++
            k += step
        }
        emit(m, argb)
    }

    /** A band of [width] metres along a line, one quad per segment, stretched a little to close the joins. */
    private fun ribbon(s: Shapes, i: Int, width: Float, argb: Int, range: Float) {
        val hw = width / 2
        for (k in s.starts[i] until s.starts[i + 1] - 1) {
            var x0 = s.xy[k * 2]; var y0 = s.xy[k * 2 + 1]
            var x1 = s.xy[k * 2 + 2]; var y1 = s.xy[k * 2 + 3]
            val dx = x1 - x0; val dy = y1 - y0
            val len = sqrt(dx * dx + dy * dy)
            if (len < 0.01f) continue
            val mx = (x0 + x1) / 2 - camera.eyeX; val my = (y0 + y1) / 2 - camera.eyeY
            val dist = sqrt(mx * mx + my * my)
            if (dist - len / 2 > range) continue
            if (camera.depth(x0, y0, 0f) < CameraNear && camera.depth(x1, y1, 0f) < CameraNear) continue
            val ux = dx / len; val uy = dy / len
            x0 -= ux * hw * 0.5f; y0 -= uy * hw * 0.5f; x1 += ux * hw * 0.5f; y1 += uy * hw * 0.5f
            val nx = -uy * hw; val ny = ux * hw
            camera.toCamera(x0 + nx, y0 + ny, 0f, cam, 0)
            camera.toCamera(x1 + nx, y1 + ny, 0f, cam, 3)
            camera.toCamera(x1 - nx, y1 - ny, 0f, cam, 6)
            camera.toCamera(x0 - nx, y0 - ny, 0f, cam, 9)
            emit(4, fogged(argb, max(0f, dist - len / 2)))
        }
    }

    /** White centre dashes: 3 m paint, 6 m gap, near the car only. */
    private fun dashes(i: Int) {
        val s = index.pack.roads
        var run = 0f
        for (k in s.starts[i] until s.starts[i + 1] - 1) {
            val x0 = s.xy[k * 2]; val y0 = s.xy[k * 2 + 1]
            val dx = s.xy[k * 2 + 2] - x0; val dy = s.xy[k * 2 + 3] - y0
            val len = sqrt(dx * dx + dy * dy)
            if (len < 0.01f) continue
            val mx = x0 + dx / 2 - camera.eyeX; val my = y0 + dy / 2 - camera.eyeY
            if (sqrt(mx * mx + my * my) - len / 2 > MARK_RANGE) { run += len; continue }
            val ux = dx / len; val uy = dy / len
            var d = (DASH_PERIOD - run % DASH_PERIOD) % DASH_PERIOD
            while (d < len) {
                val e = min(len, d + DASH_LEN)
                val ax = x0 + ux * d; val ay = y0 + uy * d
                val bx = x0 + ux * e; val by = y0 + uy * e
                if (camera.depth(bx, by, 0f) > CameraNear) {
                    val nx = -uy * 0.09f; val ny = ux * 0.09f
                    camera.toCamera(ax + nx, ay + ny, 0.01f, cam, 0)
                    camera.toCamera(bx + nx, by + ny, 0.01f, cam, 3)
                    camera.toCamera(bx - nx, by - ny, 0.01f, cam, 6)
                    camera.toCamera(ax - nx, ay - ny, 0.01f, cam, 9)
                    val ddx = ax - camera.eyeX; val ddy = ay - camera.eyeY
                    emit(4, fogged(colors.marking, sqrt(ddx * ddx + ddy * ddy)))
                }
                d += DASH_PERIOD
            }
            run += len
        }
    }

    /** Three blue arrows on the lane ahead, following the road when the car is on one. */
    private fun chevrons() {
        val roads = index.pack.roads
        for (n in 0 until 3) {
            val ahead = 6.5f + n * 4.2f
            var x: Float; var y: Float; var h: Float
            if (snap.road >= 0) {
                val len = Along.lengthM(roads, snap.road)
                val at = snap.along + snap.sign * ahead
                if (at < 0f || at > len) break
                h = Along.at(roads, snap.road, at, tmp2).let { if (snap.sign < 0) HeadingRules.norm(it + 180f) else it }
                // Keep the car's sideways offset from the road's middle.
                val hr0 = carHeading * PI.toFloat() / 180f
                val side = (carX - snap.x) * cos(hr0) - (carY - snap.y) * sin(hr0)
                val hr = h * PI.toFloat() / 180f
                x = tmp2[0] + cos(hr) * side; y = tmp2[1] - sin(hr) * side
            } else {
                val hr = carHeading * PI.toFloat() / 180f
                x = carX + sin(hr) * ahead; y = carY + cos(hr) * ahead; h = carHeading
            }
            val hr = h * PI.toFloat() / 180f
            val fx = sin(hr); val fy = cos(hr); val rx = cos(hr); val ry = -sin(hr)
            // A "^" made of six points: tip, right arm, inner notch, left arm.
            val pts = CHEVRON
            for (p in 0 until pts.size / 2) {
                val f = pts[p * 2 + 1]; val r = pts[p * 2]
                camera.toCamera(x + fx * f + rx * r, y + fy * f + ry * r, 0.02f, cam, p * 3)
            }
            val alpha = (0xE0 - n * 0x30) shl 24
            emit(pts.size / 2, (colors.chevron and 0x00FFFFFF) or alpha)
        }
    }

    private fun shadow() {
        val hr = carHeading * PI.toFloat() / 180f
        val fx = sin(hr); val fy = cos(hr); val rx = cos(hr); val ry = -sin(hr)
        val l = CAR_L / 2 + 0.1f; val w = CAR_W / 2 + 0.12f
        camera.toCamera(carX + fx * l + rx * w, carY + fy * l + ry * w, 0.03f, cam, 0)
        camera.toCamera(carX + fx * l - rx * w, carY + fy * l - ry * w, 0.03f, cam, 3)
        camera.toCamera(carX - fx * l - rx * w, carY - fy * l - ry * w, 0.03f, cam, 6)
        camera.toCamera(carX - fx * l + rx * w, carY - fy * l + ry * w, 0.03f, cam, 9)
        emit(4, colors.shadow)
    }

    /** A soft line of hills and trees on the horizon that turns with the car. */
    private fun treeline(w: Float, h: Float) {
        val n = 48
        val hy = camera.horizonY + 1.5f
        for (k in 0 until n) {
            val sx = -10f + (w + 20f) * k / (n - 1)
            val az = camera.headingDeg + atan((sx - camera.cx) / camera.focal) * 180f / PI.toFloat()
            val v = noise(az / 7f) * 0.65f + noise(az / 2.3f + 40f) * 0.35f
            scr[k * 2] = sx
            scr[k * 2 + 1] = hy - h * (0.008f + 0.035f * v)
        }
        scr[n * 2] = w + 10f; scr[n * 2 + 1] = hy
        scr[n * 2 + 2] = -10f; scr[n * 2 + 3] = hy
        out.add(scr, n + 2, mix(colors.treeline, colors.fog, 0.45f))
    }

    // ------------------------------------------------------------ objects

    private fun building(i: Int) {
        val b = index.pack.buildings
        val a = b.starts[i]
        var n = b.points(i)
        // Closed rings repeat the first point at the end.
        if (n > 3 && b.xy[a * 2] == b.xy[(a + n - 1) * 2] && b.xy[a * 2 + 1] == b.xy[(a + n - 1) * 2 + 1]) n--
        if (n < 3 || n > MAX_POLY / 2) return
        var area2 = 0f
        var gx = 0f; var gy = 0f
        for (k in 0 until n) {
            val x0 = b.xy[(a + k) * 2]; val y0 = b.xy[(a + k) * 2 + 1]
            val x1 = b.xy[(a + (k + 1) % n) * 2]; val y1 = b.xy[(a + (k + 1) % n) * 2 + 1]
            area2 += x0 * y1 - x1 * y0
            gx += x0; gy += y0
        }
        gx /= n; gy /= n
        val ccw = area2 > 0f
        val areaM2 = abs(area2) / 2
        val hash = mixHash(i)
        val mapped = BuildingHeight.heightM(b.heightDm[i], b.levels[i].toInt() and 0xFF)
        val hM = mapped ?: if (areaM2 > 400f) 7f + (hash and 3) * 1.6f else if ((hash and 7) < 3) 6.4f else 3.6f
        val wallBase = colors.walls[(hash ushr 4) % colors.walls.size]
        val dist = sqrt((gx - camera.eyeX) * (gx - camera.eyeX) + (gy - camera.eyeY) * (gy - camera.eyeY))
        // Walls that face the camera, far to near.
        var faces = 0
        for (k in 0 until n) {
            val x0 = b.xy[(a + k) * 2]; val y0 = b.xy[(a + k) * 2 + 1]
            val x1 = b.xy[(a + (k + 1) % n) * 2]; val y1 = b.xy[(a + (k + 1) % n) * 2 + 1]
            var nx = y1 - y0; var ny = -(x1 - x0)
            if (!ccw) { nx = -nx; ny = -ny }
            if (nx * (camera.eyeX - x0) + ny * (camera.eyeY - y0) <= 0f) continue
            faceIdx[faces] = k
            faceKey[faces] = camera.depth((x0 + x1) / 2, (y0 + y1) / 2, 0f)
            faces++
        }
        for (p in 1 until faces) {
            val kk = faceKey[p]; val ki = faceIdx[p]
            var q = p - 1
            while (q >= 0 && faceKey[q] < kk) { faceKey[q + 1] = faceKey[q]; faceIdx[q + 1] = faceIdx[q]; q-- }
            faceKey[q + 1] = kk; faceIdx[q + 1] = ki
        }
        for (p in 0 until faces) {
            val k = faceIdx[p]
            val x0 = b.xy[(a + k) * 2]; val y0 = b.xy[(a + k) * 2 + 1]
            val x1 = b.xy[(a + (k + 1) % n) * 2]; val y1 = b.xy[(a + (k + 1) % n) * 2 + 1]
            var nx = y1 - y0; var ny = -(x1 - x0)
            if (!ccw) { nx = -nx; ny = -ny }
            val nl = sqrt(nx * nx + ny * ny).coerceAtLeast(0.001f)
            val light = 0.70f + 0.30f * max(0f, (nx * SUN_X + ny * SUN_Y) / nl)
            camera.toCamera(x0, y0, 0f, cam, 0)
            camera.toCamera(x1, y1, 0f, cam, 3)
            camera.toCamera(x1, y1, hM, cam, 6)
            camera.toCamera(x0, y0, hM, cam, 9)
            emit(4, fogged(shade(wallBase, light), dist))
            if (dist < WINDOW_RANGE) windows(x0, y0, x1, y1, nx / nl, ny / nl, hM, light, dist, hash + k)
        }
        // Tiled hip roof on small houses whose height the map does not give; flat roofs on the rest.
        val hip = mapped == null && areaM2 < 260f && n <= 12
        if (hip) {
            val rise = min(2.4f, sqrt(areaM2) * 0.22f)
            faces = 0
            for (k in 0 until n) {
                val x0 = b.xy[(a + k) * 2]; val y0 = b.xy[(a + k) * 2 + 1]
                val x1 = b.xy[(a + (k + 1) % n) * 2]; val y1 = b.xy[(a + (k + 1) % n) * 2 + 1]
                val nz = normalZ(x0, y0, x1, y1, gx, gy, rise)
                val ex = camera.eyeX - x0; val ey = camera.eyeY - y0; val ez = camera.eyeZ - hM
                if (w3[0] * ex + w3[1] * ey + nz * ez <= 0f) continue
                faceIdx[faces] = k
                faceKey[faces] = camera.depth((x0 + x1 + gx) / 3, (y0 + y1 + gy) / 3, hM)
                faces++
            }
            for (p in 1 until faces) {
                val kk = faceKey[p]; val ki = faceIdx[p]
                var q = p - 1
                while (q >= 0 && faceKey[q] < kk) { faceKey[q + 1] = faceKey[q]; faceIdx[q + 1] = faceIdx[q]; q-- }
                faceKey[q + 1] = kk; faceIdx[q + 1] = ki
            }
            for (p in 0 until faces) {
                val k = faceIdx[p]
                val x0 = b.xy[(a + k) * 2]; val y0 = b.xy[(a + k) * 2 + 1]
                val x1 = b.xy[(a + (k + 1) % n) * 2]; val y1 = b.xy[(a + (k + 1) % n) * 2 + 1]
                val nz = normalZ(x0, y0, x1, y1, gx, gy, rise)
                val len = sqrt(w3[0] * w3[0] + w3[1] * w3[1] + nz * nz).coerceAtLeast(0.001f)
                val light = 0.62f + 0.38f * max(0f, (w3[0] * SUN_X + w3[1] * SUN_Y + nz * 0.6f) / len)
                camera.toCamera(x0, y0, hM, cam, 0)
                camera.toCamera(x1, y1, hM, cam, 3)
                camera.toCamera(gx, gy, hM + rise, cam, 6)
                emit(3, fogged(shade(colors.roofTile, light), dist))
            }
        } else if (camera.eyeZ > hM) {
            for (k in 0 until n) camera.toCamera(b.xy[(a + k) * 2], b.xy[(a + k) * 2 + 1], hM, cam, k * 3)
            emit(n, fogged(shade(wallBase, 0.85f), dist))
        }
    }

    /** Windows on one wall: about 1.1 m wide every 2.8 m, one row per floor. Lit at random at night. */
    private fun windows(x0: Float, y0: Float, x1: Float, y1: Float, nx: Float, ny: Float, hM: Float, light: Float, dist: Float, seed: Int) {
        val dx = x1 - x0; val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy)
        if (len < 2.6f) return
        val ux = dx / len; val uy = dy / len
        val ox = nx * 0.03f; val oy = ny * 0.03f
        val per = max(1, (len / 2.8f).toInt())
        val gap = len / per
        val floors = max(1, (hM / BuildingHeight.FLOOR_M).toInt())
        val day = if (colors.night) shade(colors.glass, 1.6f) else shade(mix(colors.glass, 0xFF7C93A8.toInt(), 0.45f), light)
        for (f in 0 until floors) {
            val z0 = f * BuildingHeight.FLOOR_M + 0.95f
            val z1 = z0 + 1.25f
            if (z1 > hM - 0.25f) break
            for (w in 0 until per) {
                val m = gap * (w + 0.5f)
                val a = m - 0.55f; val b = m + 0.55f
                val ax = x0 + ux * a + ox; val ay = y0 + uy * a + oy
                val bx = x0 + ux * b + ox; val by = y0 + uy * b + oy
                camera.toCamera(ax, ay, z0, cam, 0)
                camera.toCamera(bx, by, z0, cam, 3)
                camera.toCamera(bx, by, z1, cam, 6)
                camera.toCamera(ax, ay, z1, cam, 9)
                val lit = colors.night && (mixHash(seed * 31 + f * 7 + w) and 3) == 0
                emit(4, if (lit) 0xFFF3C969.toInt() else fogged(day, dist))
            }
        }
    }

    /** Outward normal of a roof face (edge x0,y0 → x1,y1, apex over gx,gy) into w3[0..1]; returns its z. */
    private fun normalZ(x0: Float, y0: Float, x1: Float, y1: Float, gx: Float, gy: Float, rise: Float): Float {
        val ax = x1 - x0; val ay = y1 - y0
        val bx = gx - x0; val by = gy - y0; val bz = rise
        // (a × b) with a = (ax, ay, 0), b = (bx, by, bz).
        var nx = ay * bz
        var ny = -ax * bz
        var nz = ax * by - ay * bx
        if (nz < 0f) { nx = -nx; ny = -ny; nz = -nz }
        w3[0] = nx; w3[1] = ny
        return nz
    }

    /** True when a point lies on (or right beside) any road drawn this frame. */
    private fun onRoad(x: Float, y: Float): Boolean {
        val roads = index.pack.roads
        val box = index.roads.box
        for (q in 0 until roadsShown) {
            val i = visRoads[q]
            if (x < box[i * 4] - 12f || x > box[i * 4 + 2] + 12f || y < box[i * 4 + 1] - 12f || y > box[i * 4 + 3] + 12f) continue
            val keep = RoadStyle.widthM(roads.cls[i].toInt(), roads.widthDm[i]) / 2 + 1.4f
            for (k in roads.starts[i] until roads.starts[i + 1] - 1) {
                val x0 = roads.xy[k * 2]; val y0 = roads.xy[k * 2 + 1]
                val dx = roads.xy[k * 2 + 2] - x0; val dy = roads.xy[k * 2 + 3] - y0
                val len2 = dx * dx + dy * dy
                if (len2 <= 0f) continue
                val t = (((x - x0) * dx + (y - y0) * dy) / len2).coerceIn(0f, 1f)
                val ex = x0 + dx * t - x; val ey = y0 + dy * t - y
                if (ex * ex + ey * ey < keep * keep) return true
            }
        }
        return false
    }

    /** Trees beside the smaller roads near the car, at fixed places so they never jump. */
    private fun plantTrees() {
        trees = 0
        val roads = index.pack.roads
        for (q in 0 until roadsShown) {
            val i = visRoads[q]
            val cls = roads.cls[i].toInt()
            if (cls < RoadClass.TRUNK || cls > RoadClass.SERVICE) continue
            val hw = RoadStyle.widthM(cls, roads.widthDm[i]) / 2
            var run = 0f
            for (k in roads.starts[i] until roads.starts[i + 1] - 1) {
                val x0 = roads.xy[k * 2]; val y0 = roads.xy[k * 2 + 1]
                val dx = roads.xy[k * 2 + 2] - x0; val dy = roads.xy[k * 2 + 3] - y0
                val len = sqrt(dx * dx + dy * dy)
                if (len < 0.01f) continue
                val mx = x0 + dx / 2 - camera.eyeX; val my = y0 + dy / 2 - camera.eyeY
                if (sqrt(mx * mx + my * my) - len / 2 > TREE_RANGE) { run += len; continue }
                val ux = dx / len; val uy = dy / len
                var d = (TREE_STEP - run % TREE_STEP) % TREE_STEP
                while (d < len && trees < MAX_TREES - 1) {
                    val slot = ((run + d) / TREE_STEP).toInt()
                    for (side in 0..1) {
                        val hsh = mixHash(i * 7919 + slot * 2 + side)
                        if ((hsh and 15) >= 5) continue
                        val off = hw + 2.2f + (hsh ushr 4 and 15) * 0.25f
                        val sgn = if (side == 0) 1f else -1f
                        val tx = x0 + ux * d - uy * off * sgn
                        val ty = y0 + uy * d + ux * off * sgn
                        val ddx = tx - carX; val ddy = ty - carY
                        if (ddx * ddx + ddy * ddy < 16f || onRoad(tx, ty)) continue
                        treeX[trees] = tx; treeY[trees] = ty; treeSeed[trees] = hsh
                        treePalm[trees] = (hsh ushr 8 and 1) != 0
                        treeH[trees] = if (treePalm[trees]) 6f + (hsh ushr 10 and 7) * 0.45f else 4.5f + (hsh ushr 10 and 7) * 0.4f
                        trees++
                        if (trees >= MAX_TREES) break
                    }
                    d += TREE_STEP
                }
                run += len
            }
            if (trees >= MAX_TREES - 1) break
        }
    }

    private fun tree(t: Int, depth: Float) {
        if (depth < 1.5f) return
        val x = treeX[t]; val y = treeY[t]; val h = treeH[t]
        val dist = sqrt((x - camera.eyeX) * (x - camera.eyeX) + (y - camera.eyeY) * (y - camera.eyeY))
        if (!camera.project(x, y, 0f, tmp2)) return
        val bx = tmp2[0]; val by = tmp2[1]
        val s = camera.focal / depth
        val trunkW = (if (treePalm[t]) 0.28f else 0.4f) * s
        val seed = treeSeed[t]
        val lean = if (treePalm[t]) (((seed ushr 14) and 7) - 3.5f) * 0.12f * s else 0f
        val topX = bx + lean
        val topY = by - h * s
        scr[0] = bx - trunkW / 2; scr[1] = by
        scr[2] = bx + trunkW / 2; scr[3] = by
        scr[4] = topX + trunkW / 3; scr[5] = topY
        scr[6] = topX - trunkW / 3; scr[7] = topY
        out.add(scr, 4, fogged(colors.trunk, dist))
        if (treePalm[t]) {
            // Seven fronds from the top, drooping.
            val r = 2.6f * s
            val c = fogged(colors.palm, dist)
            val c2 = fogged(shade(colors.palm, 0.8f), dist)
            for (f in 0 until 7) {
                val ang = (f * 51.4f + ((seed ushr 18) % 5) * 9f) * PI.toFloat() / 180f
                val ex = topX + cos(ang) * r
                val ey = topY + (0.15f + 0.5f * abs(sin(ang))) * r * 0.55f - sin(ang) * r * 0.25f
                val px = -sin(ang) * 0.22f * s; val py = cos(ang) * 0.22f * s
                scr[0] = topX + px; scr[1] = topY + py
                scr[2] = (topX + ex) / 2 + px * 1.4f; scr[3] = (topY + ey) / 2 - 0.25f * s + py
                scr[4] = ex; scr[5] = ey
                scr[6] = (topX + ex) / 2 - px * 1.4f; scr[7] = (topY + ey) / 2 - 0.25f * s - py
                scr[8] = topX - px; scr[9] = topY - py
                out.add(scr, 5, if (f % 2 == 0) c else c2)
            }
        } else {
            val r = (1.8f + ((seed ushr 18) % 3) * 0.5f) * s
            ellipse(topX, topY + r * 0.2f, r, r * 0.85f, fogged(colors.leaf, dist))
            ellipse(topX - r * 0.2f, topY - r * 0.05f, r * 0.62f, r * 0.55f, fogged(colors.leafLight, dist))
        }
    }

    private fun ellipse(x: Float, y: Float, rx: Float, ry: Float, argb: Int) {
        for (k in 0 until 12) {
            scr[k * 2] = x + COS12[k] * rx
            scr[k * 2 + 1] = y + SIN12[k] * ry
        }
        out.add(scr, 12, argb)
    }

    /** A small hatchback seen from behind, made of shaded boxes. */
    private fun car() {
        val c = colors
        val body = if (c.night) shade(carColor, 0.55f) else carColor
        // Wheels, body, cabin (narrower on top, the hatch glass leaning forward), then glass, lights and plate.
        carBox(0.95f, 1.55f, -0.88f, -0.66f, 0f, 0.62f, 0f, 0f, 0f, c.tyre)
        carBox(0.95f, 1.55f, 0.66f, 0.88f, 0f, 0.62f, 0f, 0f, 0f, c.tyre)
        carBox(-1.55f, -0.95f, -0.88f, -0.66f, 0f, 0.62f, 0f, 0f, 0f, c.tyre)
        carBox(-1.55f, -0.95f, 0.66f, 0.88f, 0f, 0.62f, 0f, 0f, 0f, c.tyre)
        carBox(-CAR_L / 2, CAR_L / 2, -CAR_W / 2, CAR_W / 2, 0.24f, 0.86f, 0f, 0f, 0f, body)
        carBox(-1.78f, 0.95f, -0.80f, 0.80f, 0.86f, 1.48f, -1.28f, 0.2f, 0.64f, body)
        if (camera.depth(carX, carY, 0f) <= CameraNear) return
        // Hatch glass inset in the cabin's back face (which runs from f −1.78 at z 0.86 to f −1.28 at z 1.48).
        carQuad(-1.745f, -0.66f, 0.93f, -1.335f, -0.54f, 1.43f, -1.335f, 0.54f, 1.43f, -1.745f, 0.66f, 0.93f, c.glass)
        // Tall tail lights at the corners, the number plate, a dark bumper.
        carQuad(-1.91f, -0.85f, 0.56f, -1.91f, -0.85f, 0.84f, -1.91f, -0.62f, 0.84f, -1.91f, -0.62f, 0.56f, c.tail)
        carQuad(-1.91f, 0.62f, 0.56f, -1.91f, 0.62f, 0.84f, -1.91f, 0.85f, 0.84f, -1.91f, 0.85f, 0.56f, c.tail)
        carQuad(-1.91f, -0.86f, 0.24f, -1.91f, -0.86f, 0.40f, -1.91f, 0.86f, 0.40f, -1.91f, 0.86f, 0.24f, shade(body, 0.42f))
        carQuad(-1.915f, -0.25f, 0.42f, -1.915f, -0.25f, 0.55f, -1.915f, 0.25f, 0.55f, -1.915f, 0.25f, 0.42f, c.plate)
    }

    /** A point in the car's frame (forward [f], right [r], up [z]) into camera space at [o]. */
    private fun carPoint(f: Float, r: Float, z: Float, o: Int) {
        val hr = carHeading * PI.toFloat() / 180f
        val fx = sin(hr); val fy = cos(hr); val rx = cos(hr); val ry = -sin(hr)
        camera.toCamera(carX + fx * f + rx * r, carY + fy * f + ry * r, z, cam, o)
    }

    private fun carQuad(
        f0: Float, r0: Float, z0: Float, f1: Float, r1: Float, z1: Float,
        f2: Float, r2: Float, z2: Float, f3: Float, r3: Float, z3: Float, argb: Int,
    ) {
        carPoint(f0, r0, z0, 0); carPoint(f1, r1, z1, 3); carPoint(f2, r2, z2, 6); carPoint(f3, r3, z3, 9)
        emit(4, argb)
    }

    /**
     * A box in the car's frame from forward f0..f1, right r0..r1, height z0..z1. When [topF0] < [topF1]
     * the top is narrower (forward topF0..topF1, right ±topR), for the cabin.
     */
    private fun carBox(
        f0: Float, f1: Float, r0: Float, r1: Float, z0: Float, z1: Float,
        topF0: Float, topF1: Float, topR: Float, argb: Int,
    ) {
        val tf0 = if (topF0 < topF1) topF0 else f0
        val tf1 = if (topF0 < topF1) topF1 else f1
        val tr0 = if (topF0 < topF1) -topR else r0
        val tr1 = if (topF0 < topF1) topR else r1
        // Corners: bottom 0..3 (f0r0, f1r0, f1r1, f0r1), top 4..7.
        val fs = BOX_F; val rs = BOX_R; val zs = BOX_Z
        fs[0] = f0; fs[1] = f1; fs[2] = f1; fs[3] = f0; fs[4] = tf0; fs[5] = tf1; fs[6] = tf1; fs[7] = tf0
        rs[0] = r0; rs[1] = r0; rs[2] = r1; rs[3] = r1; rs[4] = tr0; rs[5] = tr0; rs[6] = tr1; rs[7] = tr1
        for (k in 0 until 4) { zs[k] = z0; zs[k + 4] = z1 }
        val hr = carHeading * PI.toFloat() / 180f
        val fx = sin(hr); val fy = cos(hr); val rx = cos(hr); val ry = -sin(hr)
        val cf = (f0 + f1 + tf0 + tf1) / 4; val cr = (r0 + r1 + tr0 + tr1) / 4; val cz = (z0 + z1) / 2
        for (face in 0 until 6) {
            val q = BOX_FACES
            val a = q[face * 4]; val b = q[face * 4 + 1]; val cc = q[face * 4 + 2]; val d = q[face * 4 + 3]
            // Face normal in the car frame from two edges, turned outward.
            val e1f = fs[b] - fs[a]; val e1r = rs[b] - rs[a]; val e1z = zs[b] - zs[a]
            val e2f = fs[d] - fs[a]; val e2r = rs[d] - rs[a]; val e2z = zs[d] - zs[a]
            var nf = e1r * e2z - e1z * e2r
            var nr = e1z * e2f - e1f * e2z
            var nz = e1f * e2r - e1r * e2f
            val mf = (fs[a] + fs[b] + fs[cc] + fs[d]) / 4; val mr = (rs[a] + rs[b] + rs[cc] + rs[d]) / 4; val mz = (zs[a] + zs[b] + zs[cc] + zs[d]) / 4
            if (nf * (mf - cf) + nr * (mr - cr) + nz * (mz - cz) < 0f) { nf = -nf; nr = -nr; nz = -nz }
            // World normal and the view test.
            val wx = fx * nf + rx * nr; val wy = fy * nf + ry * nr
            val px = carX + fx * mf + rx * mr; val py = carY + fy * mf + ry * mr
            if (wx * (camera.eyeX - px) + wy * (camera.eyeY - py) + nz * (camera.eyeZ - mz) <= 0f) continue
            val len = sqrt(nf * nf + nr * nr + nz * nz).coerceAtLeast(0.0001f)
            val light = 0.78f + 0.3f * ((wx * SUN_X + wy * SUN_Y + nz * 0.8f) / len)
            for (k in 0 until 4) {
                val idx = q[face * 4 + k]
                carPoint(fs[idx], rs[idx], zs[idx], k * 3)
            }
            emit(4, shade(argb, light.coerceAtMost(1.15f)))
        }
    }

    private val BOX_F = FloatArray(8)
    private val BOX_R = FloatArray(8)
    private val BOX_Z = FloatArray(8)

    companion object {
        private const val MAX_POLY = 512
        private const val MAX_OBJECTS = 1500
        private const val MAX_ROADS = 3000
        private const val MAX_TREES = 500
        private const val KIND_BUILDING = 0
        private const val KIND_TREE = 1
        private const val KIND_CAR = 2
        private const val CameraNear = ChaseCamera.NEAR
        const val AREA_RANGE = 900f
        const val ROAD_RANGE = 600f
        const val BUILDING_RANGE = 280f
        const val TREE_RANGE = 170f
        const val MARK_RANGE = 120f
        const val WINDOW_RANGE = 110f
        private const val FOG_START = 120f
        private const val FOG_END = 650f
        private const val DASH_LEN = 3f
        private const val DASH_PERIOD = 9f
        private const val TREE_STEP = 12f
        const val CAR_L = 3.8f
        const val CAR_W = 1.72f
        /** Light from the south-east, low: unit vector on the ground. */
        private const val SUN_X = 0.62f
        private const val SUN_Y = -0.55f
        private val WATERWAY_W = floatArrayOf(14f, 9f, 3f, 1.5f)
        /** Arrow outline: (right, forward) pairs in metres. */
        private val CHEVRON = floatArrayOf(0f, 1.2f, 1.1f, -0.3f, 0.72f, -0.6f, 0f, 0.45f, -0.72f, -0.6f, -1.1f, -0.3f)
        /** Box faces as corner quads: bottom, top, the four sides (f0 side = back is face 3... see order). */
        private val BOX_FACES = intArrayOf(
            0, 1, 2, 3, // bottom
            4, 5, 6, 7, // top
            0, 1, 5, 4, // left side (r0)
            1, 2, 6, 5, // front (f1)
            2, 3, 7, 6, // right side (r1)
            3, 0, 4, 7, // back (f0)
        )
        private val COS12 = FloatArray(12) { cos(it * PI.toFloat() / 6f) }
        private val SIN12 = FloatArray(12) { sin(it * PI.toFloat() / 6f) }

        fun mixHash(v: Int): Int {
            var h = v * -0x61c88647
            h = h xor (h ushr 15)
            h *= 0x2c1b3c6d
            h = h xor (h ushr 12)
            return h and 0x7FFFFFFF
        }

        /** Smooth value noise in 0..1. */
        fun noise(x: Float): Float {
            val i = floor(x).toInt()
            val f = x - i
            val a = (mixHash(i) and 1023) / 1023f
            val b = (mixHash(i + 1) and 1023) / 1023f
            val t = f * f * (3 - 2 * f)
            return a + (b - a) * t
        }

        fun shade(argb: Int, k: Float): Int {
            val r = ((argb shr 16 and 0xFF) * k).toInt().coerceIn(0, 255)
            val g = ((argb shr 8 and 0xFF) * k).toInt().coerceIn(0, 255)
            val b = ((argb and 0xFF) * k).toInt().coerceIn(0, 255)
            return (argb and -0x1000000) or (r shl 16) or (g shl 8) or b
        }

        fun mix(c1: Int, c2: Int, t: Float): Int {
            val r = ((c1 shr 16 and 0xFF) + ((c2 shr 16 and 0xFF) - (c1 shr 16 and 0xFF)) * t).toInt()
            val g = ((c1 shr 8 and 0xFF) + ((c2 shr 8 and 0xFF) - (c1 shr 8 and 0xFF)) * t).toInt()
            val b = ((c1 and 0xFF) + ((c2 and 0xFF) - (c1 and 0xFF)) * t).toInt()
            return (c1 and -0x1000000) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        }

        /** Shortest turn from [from] to [to], degrees in −180..180. */
        fun turn(from: Float, to: Float): Float {
            var d = (to - from) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }
    }
}
