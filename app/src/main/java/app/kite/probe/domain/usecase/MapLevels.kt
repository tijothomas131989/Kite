package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Shapes
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.model.WaterwayKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * What the map page draws at each zoom (owner, 23 Dec 2026; D91). The whole world's outline is
 * always under everything. Every map tile on the device is drawn in its own place on it, tile by
 * tile, so two districts side by side read as one map and nothing is ever drawn twice:
 * - far out ([Zoom.WORLD]): the countries, and the downloaded area as a coloured patch;
 * - between ([Zoom.OVERVIEW]): main roads, rivers and water of every tile in view;
 * - close in ([Zoom.DETAIL]): every road, building and place of the tiles in view.
 */
object MapLevels {
    enum class Zoom { WORLD, OVERVIEW, DETAIL }

    /** Pixels per metre where the overview starts (about 250 m a pixel). */
    const val OVERVIEW_PX_PER_M = 0.004f
    /** Pixels per metre where full detail starts (about 17 m a pixel). */
    const val DETAIL_PX_PER_M = 0.06f
    /** Most tiles drawn in full detail at once; more on screen and the overview is drawn. */
    const val MAX_DETAIL = 12
    /** Most tiles drawn as overview at once; more on screen and they show as coloured patches. */
    const val MAX_OVERVIEW = 160

    /** The zoom for [pxPerM] with [tilesInView] downloaded tiles on screen. */
    fun zoom(pxPerM: Float, tilesInView: Int): Zoom = when {
        pxPerM >= DETAIL_PX_PER_M && tilesInView <= MAX_DETAIL -> Zoom.DETAIL
        pxPerM >= OVERVIEW_PX_PER_M && tilesInView <= MAX_OVERVIEW -> Zoom.OVERVIEW
        else -> Zoom.WORLD
    }

    /**
     * Tiles of [installed] that touch the box (degrees), nearest the box centre first.
     * Walks the grid inside the box when that is shorter than the list on the device.
     */
    fun visible(installed: Set<String>, south: Double, west: Double, north: Double, east: Double): List<String> {
        if (installed.isEmpty() || north < south || east < west) return emptyList()
        val la0 = floor(south * 10 + 1e-9).toInt(); val la1 = floor(north * 10 - 1e-9).toInt()
        val lo0 = floor(west * 10 + 1e-9).toInt(); val lo1 = floor(east * 10 - 1e-9).toInt()
        val cells = (la1 - la0 + 1).toLong() * (lo1 - lo0 + 1)
        val out = ArrayList<String>()
        if (cells <= installed.size * 4L) {
            for (la in la0..la1) for (lo in lo0..lo1) TileGrid.id(la, lo).let { if (it in installed) out += it }
        } else {
            for (t in installed) {
                val c = TileGrid.parse(t) ?: continue
                if (c[0] in la0..la1 && c[1] in lo0..lo1) out += t
            }
        }
        val cy = (south + north) / 2 * 10 - 0.5
        val cx = (west + east) / 2 * 10 - 0.5
        return out.sortedBy { t -> TileGrid.parse(t)!!.let { (it[0] - cy) * (it[0] - cy) + (it[1] - cx) * (it[1] - cx) } }
    }

    /** South, west, north, east of all [tiles], or null when there are none. */
    fun bounds(tiles: Collection<String>): DoubleArray? {
        var s = Double.MAX_VALUE; var w = Double.MAX_VALUE; var n = -Double.MAX_VALUE; var e = -Double.MAX_VALUE
        for (t in tiles) {
            val b = TileGrid.box(t) ?: continue
            if (b[0] < s) s = b[0]; if (b[1] < w) w = b[1]; if (b[2] > n) n = b[2]; if (b[3] > e) e = b[3]
        }
        return if (s == Double.MAX_VALUE) null else doubleArrayOf(s, w, n, e)
    }

    /**
     * Where the map page's flat projection is centred: the middle of the downloaded tiles, else of
     * the map in use, else the car (whole degrees), else the middle of India. Rounded, so it stays
     * put while the same maps are on the device.
     */
    fun frame(installed: Collection<String>, packLat: Double?, packLon: Double?, carLat: Double?, carLon: Double?): DoubleArray {
        val b = bounds(installed)
        val (lat, lon) = when {
            b != null -> (b[0] + b[2]) / 2 to (b[1] + b[3]) / 2
            packLat != null && packLon != null -> packLat to packLon
            // The car moves: whole degrees, so the frame stays put while it drives.
            carLat != null && carLon != null -> return doubleArrayOf(carLat.roundToInt().toDouble(), carLon.roundToInt().toDouble())
            else -> 22.0 to 79.0
        }
        return doubleArrayOf((lat * 100).roundToInt() / 100.0, (lon * 100).roundToInt() / 100.0)
    }

    /**
     * Puts a map in another map's metres: x' = [0]·x + [1], y' = y + [2]. Exact for the flat
     * projection both use, so tiles stored around their own centres meet without a seam.
     */
    fun affine(fromLat0: Double, fromLon0: Double, toLat0: Double, toLon0: Double): FloatArray {
        val k = PI / 180 * LocalProjection.EARTH_R
        val c0 = cos(toLat0 * PI / 180)
        return floatArrayOf(
            (c0 / cos(fromLat0 * PI / 180)).toFloat(),
            ((fromLon0 - toLon0) * c0 * k).toFloat(),
            ((fromLat0 - toLat0) * k).toFloat(),
        )
    }

    /**
     * The overview of one tile: main roads, rivers and canals, and areas larger than
     * [minAreaM] across. No buildings, places or ground: a district of these fits in a few MB.
     */
    fun overview(p: MapPack, minAreaM: Float = 300f): MapPack {
        val r = p.roads
        val keepR = (0 until r.count).filter { r.cls[it] <= RoadClass.TERTIARY }
        val roads = pick(r, keepR).let { (st, xy) ->
            Roads(
                keepR.size, st, xy,
                ByteArray(keepR.size) { r.cls[keepR[it]] }, ByteArray(keepR.size) { r.flags[keepR[it]] },
                IntArray(keepR.size) { r.widthDm[keepR[it]] }, ByteArray(keepR.size) { r.lanes[keepR[it]] },
                ByteArray(keepR.size) { r.maxSpeed[keepR[it]] }, IntArray(keepR.size) { r.name[keepR[it]] },
            )
        }
        val ww = p.waterways
        val keepW = (0 until ww.count).filter { ww.kind[it] <= WaterwayKind.CANAL }
        val water = pick(ww, keepW).let { (st, xy) ->
            Waterways(keepW.size, st, xy, ByteArray(keepW.size) { ww.kind[keepW[it]] }, IntArray(keepW.size) { ww.name[keepW[it]] })
        }
        val ar = p.areas
        val keepA = (0 until ar.count).filter { span(ar, it) >= minAreaM }
        val areas = pick(ar, keepA).let { (st, xy) ->
            Areas(keepA.size, st, xy, ByteArray(keepA.size) { ar.kind[keepA[it]] }, IntArray(keepA.size) { ar.name[keepA[it]] })
        }
        return MapPack(
            p.name, p.built, p.sources, p.lat0, p.lon0, p.south, p.west, p.north, p.east, p.names,
            roads, Buildings(0, IntArray(1), FloatArray(0), IntArray(0), ByteArray(0), ByteArray(0)),
            areas, water, Places(0, FloatArray(0), FloatArray(0), ByteArray(0), IntArray(0)), null,
        )
    }

    private fun span(s: Shapes, i: Int): Float {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (k in s.starts[i] until s.starts[i + 1]) {
            val x = s.xy[2 * k]; val y = s.xy[2 * k + 1]
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        return maxOf(x1 - x0, y1 - y0)
    }

    private fun pick(s: Shapes, keep: List<Int>): Pair<IntArray, FloatArray> {
        val starts = IntArray(keep.size + 1)
        var n = 0
        keep.forEachIndexed { j, i -> starts[j] = n; n += s.points(i) }
        starts[keep.size] = n
        val xy = FloatArray(n * 2)
        keep.forEachIndexed { j, i -> s.xy.copyInto(xy, starts[j] * 2, s.starts[i] * 2, s.starts[i + 1] * 2) }
        return starts to xy
    }
}
