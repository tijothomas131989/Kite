package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapArea
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapFile
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Shapes
import app.kite.probe.domain.model.Waterways
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

/** Map tiles of 0.1° × 0.1° (about 11 × 11 km), named by their south-west corner: "n095e0765" (D57). */
object TileGrid {
    fun id(lat10: Int, lon10: Int): String =
        (if (lat10 >= 0) "n" else "s") + abs(lat10).toString().padStart(3, '0') +
            (if (lon10 >= 0) "e" else "w") + abs(lon10).toString().padStart(4, '0')

    /** (lat10, lon10) of a tile name, or null if it is not one. */
    fun parse(id: String): IntArray? {
        if (id.length != 9 || id[0] !in "ns" || id[4] !in "ew") return null
        val la = id.substring(1, 4).toIntOrNull() ?: return null
        val lo = id.substring(5, 9).toIntOrNull() ?: return null
        return intArrayOf(if (id[0] == 'n') la else -la, if (id[4] == 'e') lo else -lo)
    }

    fun idAt(lat: Double, lon: Double): String = id(floor(lat * 10 + 1e-9).toInt(), floor(lon * 10 + 1e-9).toInt())

    /**
     * The 2 × 2 tiles around a point: its own tile and the neighbours toward the
     * nearest edges, so the map reaches at least half a tile (about 5.5 km) in every direction.
     */
    fun block(lat: Double, lon: Double): List<String> {
        val la = floor(lat * 10 + 1e-9).toInt()
        val lo = floor(lon * 10 + 1e-9).toInt()
        val dla = if (lat * 10 - la < 0.5) -1 else 1
        val dlo = if (lon * 10 - lo < 0.5) -1 else 1
        return listOf(id(la, lo), id(la + dla, lo), id(la, lo + dlo), id(la + dla, lo + dlo))
    }

    /** Centre of a tile, or null for a bad name. */
    fun centre(id: String): DoubleArray? = parse(id)?.let { doubleArrayOf((it[0] + 0.5) / 10, (it[1] + 0.5) / 10) }

    /** South, west, north, east of a tile, or null for a bad name. */
    fun box(id: String): DoubleArray? = parse(id)?.let { doubleArrayOf(it[0] / 10.0, it[1] / 10.0, (it[0] + 1) / 10.0, (it[1] + 1) / 10.0) }
}

/** What an area needs from the internet, given the tiles already on the device (name → SHA-256). */
object MapDownloadPlan {
    /** The files of [tiles] for these layers (the map layer always). */
    fun files(catalog: MapCatalog, tiles: List<String>, layers: Set<MapLayer>): List<MapFile> =
        tiles.flatMap { t ->
            val tile = catalog.tiles[t] ?: return@flatMap emptyList()
            MapLayer.entries.filter { it == MapLayer.MAP || it in layers }.mapNotNull { tile.file(it) }
        }

    /** Files of [area] that are missing or out of date. [local]: file name → SHA-256 on the device. */
    fun needed(catalog: MapCatalog, area: MapArea, layers: Set<MapLayer>, local: Map<String, String>): List<MapFile> =
        files(catalog, area.tiles, layers).filter { local[it.file] != it.sha256 }

    fun bytes(files: List<MapFile>): Long = files.sumOf { it.bytes }

    /** Size of [area] with these layers. */
    fun areaBytes(catalog: MapCatalog, area: MapArea, layers: Set<MapLayer>): Long = bytes(files(catalog, area.tiles, layers))

    /** Size of one layer of [area] (0 when the catalog has none). */
    fun layerBytes(catalog: MapCatalog, area: MapArea, layer: MapLayer): Long =
        area.tiles.sumOf { catalog.tiles[it]?.file(layer)?.bytes ?: 0L }

    /** Tiles of [area] whose map is on the device, in any version. */
    fun present(area: MapArea, local: Map<String, String>): Int = area.tiles.count { "$it.kmap" in local }

    /** Tiles to delete with [area]: its tiles that no other kept area uses. */
    fun removable(catalog: MapCatalog, area: MapArea, keptAreas: Set<String>): List<String> {
        val used = catalog.areas.filter { it.id != area.id && it.id in keptAreas }.flatMap { it.tiles }.toSet()
        return area.tiles.filter { it !in used }
    }

    /** The catalog entry for a downloaded file name, or null if the catalog does not list it. */
    fun find(catalog: MapCatalog, file: String): MapFile? {
        val layer = MapLayer.entries.firstOrNull { file.endsWith(it.suffix) } ?: return null
        return catalog.tiles[file.removeSuffix(layer.suffix)]?.file(layer)?.takeIf { it.file == file }
    }
}

/**
 * Joins map tiles into one [MapPack] in a shared flat projection around the
 * middle of the tiles (each tile file is stored around its own centre). Ground
 * height grids on the same 1″ lattice are joined into one grid.
 */
object MapMerge {
    fun merge(packs: List<MapPack>, name: String): MapPack {
        require(packs.isNotEmpty())
        if (packs.size == 1) return packs[0]
        val s = packs.minOf { it.south }
        val w = packs.minOf { it.west }
        val n = packs.maxOf { it.north }
        val e = packs.maxOf { it.east }
        val lat0 = (s + n) / 2
        val lon0 = (w + e) / 2
        val k = PI / 180 * LocalProjection.EARTH_R
        val c0 = cos(lat0 * PI / 180)
        // Per tile: x' = ax·x + bx, y' = y + by.
        val ax = FloatArray(packs.size)
        val bx = FloatArray(packs.size)
        val by = FloatArray(packs.size)
        packs.forEachIndexed { i, p ->
            ax[i] = (c0 / cos(p.lat0 * PI / 180)).toFloat()
            bx[i] = ((p.lon0 - lon0) * c0 * k).toFloat()
            by[i] = ((p.lat0 - lat0) * k).toFloat()
        }
        val nameBase = IntArray(packs.size)
        val names = ArrayList<String>()
        packs.forEachIndexed { i, p -> nameBase[i] = names.size; names.addAll(p.names) }

        val roads = packs.map { it.roads }
        val rs = shapes(roads, ax, bx, by)
        val mergedRoads = Roads(
            rs.count, rs.starts, rs.xy,
            cat(roads) { it.cls }, cat(roads) { it.flags }, catInt(roads) { it.widthDm },
            cat(roads) { it.lanes }, cat(roads) { it.maxSpeed }, catNames(roads, nameBase) { it.name },
        )
        val bl = packs.map { it.buildings }
        val bs = shapes(bl, ax, bx, by)
        val mergedBuildings = Buildings(bs.count, bs.starts, bs.xy, catInt(bl) { it.heightDm }, cat(bl) { it.levels }, cat(bl) { it.kind })
        val ar = packs.map { it.areas }
        val ars = shapes(ar, ax, bx, by)
        val mergedAreas = Areas(ars.count, ars.starts, ars.xy, cat(ar) { it.kind }, catNames(ar, nameBase) { it.name })
        val ww = packs.map { it.waterways }
        val wws = shapes(ww, ax, bx, by)
        val mergedWater = Waterways(wws.count, wws.starts, wws.xy, cat(ww) { it.kind }, catNames(ww, nameBase) { it.name })

        val pc = packs.sumOf { it.places.count }
        val px = FloatArray(pc)
        val py = FloatArray(pc)
        val pk = ByteArray(pc)
        val pn = IntArray(pc)
        var j = 0
        packs.forEachIndexed { i, p ->
            val pl = p.places
            for (q in 0 until pl.count) {
                px[j] = pl.x[q] * ax[i] + bx[i]
                py[j] = pl.y[q] + by[i]
                pk[j] = pl.kind[q]
                pn[j] = pl.name[q] + nameBase[i]
                j++
            }
        }
        val sources = packs.flatMap { it.sources.lines() }.filter { it.isNotBlank() }.distinct().joinToString("\n")
        return MapPack(
            name, packs.maxOf { it.built }, sources, lat0, lon0, s, w, n, e, names.toTypedArray(),
            mergedRoads, mergedBuildings, mergedAreas, mergedWater, Places(pc, px, py, pk, pn),
            ground(packs.mapNotNull { it.ground }),
        )
    }

    private class Joined(val count: Int, val starts: IntArray, val xy: FloatArray)

    private fun shapes(list: List<Shapes>, ax: FloatArray, bx: FloatArray, by: FloatArray): Joined {
        val count = list.sumOf { it.count }
        val points = list.sumOf { it.starts[it.count] }
        val starts = IntArray(count + 1)
        val xy = FloatArray(points * 2)
        var f = 0
        var pt = 0
        list.forEachIndexed { i, sh ->
            for (q in 0 until sh.count) starts[f + q] = sh.starts[q] + pt
            val np = sh.starts[sh.count]
            for (q in 0 until np) {
                xy[2 * (pt + q)] = sh.xy[2 * q] * ax[i] + bx[i]
                xy[2 * (pt + q) + 1] = sh.xy[2 * q + 1] + by[i]
            }
            f += sh.count
            pt += np
        }
        starts[count] = pt
        return Joined(count, starts, xy)
    }

    private inline fun <T> cat(list: List<T>, get: (T) -> ByteArray): ByteArray {
        val out = ByteArray(list.sumOf { get(it).size })
        var o = 0
        for (t in list) { val a = get(t); a.copyInto(out, o); o += a.size }
        return out
    }

    private inline fun <T> catInt(list: List<T>, get: (T) -> IntArray): IntArray {
        val out = IntArray(list.sumOf { get(it).size })
        var o = 0
        for (t in list) { val a = get(t); a.copyInto(out, o); o += a.size }
        return out
    }

    private inline fun <T> catNames(list: List<T>, base: IntArray, get: (T) -> IntArray): IntArray {
        val out = IntArray(list.sumOf { get(it).size })
        var o = 0
        list.forEachIndexed { i, t -> val a = get(t); for (v in a) out[o++] = v + base[i] }
        return out
    }

    /** One grid covering all tiles, if they share the same step and lattice; else the first grid. */
    internal fun ground(grids: List<DemGrid>): DemGrid? {
        if (grids.size <= 1) return grids.firstOrNull()
        val step = grids[0].step
        if (grids.any { abs(it.step - step) > 1e-12 }) return grids[0]
        val top = grids.maxOf { it.lat }
        val left = grids.minOf { it.lon }
        val rows = grids.maxOf { ((top - it.lat) / step).roundToInt() + it.rows }
        val cols = grids.maxOf { ((it.lon - left) / step).roundToInt() + it.cols }
        if (rows.toLong() * cols > 8_000_000L) return grids[0] // more than about 16 MB: keep it small
        val dm = ShortArray(rows * cols) { DemGrid.NONE }
        for (g in grids) {
            val r0 = ((top - g.lat) / step).roundToInt()
            val c0 = ((g.lon - left) / step).roundToInt()
            for (r in 0 until g.rows) {
                for (c in 0 until g.cols) {
                    val v = g.dm[r * g.cols + c]
                    if (v != DemGrid.NONE) dm[(r0 + r) * cols + c0 + c] = v
                }
            }
        }
        return DemGrid(top, left, step, rows, cols, dm)
    }
}
