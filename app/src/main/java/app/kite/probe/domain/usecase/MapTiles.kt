package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.InstalledDistrict
import app.kite.probe.domain.model.MapDistrict
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.DownloadState
import app.kite.probe.domain.model.QueueItem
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

/**
 * The download queue of districts (owner, 18 Dec 2026: queue, pause, resume; D69). Pure rules:
 * the Android side keeps the list, downloads the first item [next] gives and reports progress.
 */
object MapQueue {
    /** Adds a district at the end, or refreshes it when the published file changed (the part already fetched is dropped). */
    fun add(queue: List<QueueItem>, d: MapDistrict): List<QueueItem> {
        val old = queue.firstOrNull { it.id == d.id }
        val item = QueueItem(d.id, d.name, d.url, d.file.bytes, d.file.sha256)
        return when {
            old == null -> queue + item
            old.sha256 == d.file.sha256 -> queue.map { if (it.id == d.id) it.copy(paused = false, error = null, failures = 0) else it }
            else -> queue.map { if (it.id == d.id) item else it }
        }
    }

    fun remove(queue: List<QueueItem>, id: String) = queue.filter { it.id != id }

    fun pause(queue: List<QueueItem>, id: String) = queue.map { if (it.id == id) it.copy(paused = true) else it }

    fun resume(queue: List<QueueItem>, id: String) = queue.map { if (it.id == id) it.copy(paused = false, error = null, failures = 0) else it }

    fun pauseAll(queue: List<QueueItem>) = queue.map { it.copy(paused = true) }

    fun resumeAll(queue: List<QueueItem>) = queue.map { it.copy(paused = false, error = null, failures = 0) }

    /** Moves a district to the front, so it downloads next. */
    fun first(queue: List<QueueItem>, id: String): List<QueueItem> {
        val item = queue.firstOrNull { it.id == id } ?: return queue
        return listOf(item) + queue.filter { it.id != id }
    }

    fun progress(queue: List<QueueItem>, id: String, done: Long) = queue.map { if (it.id == id) it.copy(done = done) else it }

    /** A failure: the item stays, and goes behind the others so one broken file does not hold up the queue. */
    fun failed(queue: List<QueueItem>, id: String, error: String): List<QueueItem> {
        val item = queue.firstOrNull { it.id == id } ?: return queue
        return queue.filter { it.id != id } + item.copy(error = error, failures = item.failures + 1)
    }

    /** The next district to fetch: the first one not paused that has not failed too often. */
    fun next(queue: List<QueueItem>): QueueItem? = queue.firstOrNull { !it.paused && it.failures < MAX_FAILURES }

    fun state(item: QueueItem, running: String?, onWifi: Boolean): DownloadState = when {
        item.paused -> DownloadState.PAUSED
        item.id == running -> DownloadState.DOWNLOADING
        item.error != null && item.failures >= MAX_FAILURES -> DownloadState.FAILED
        !onWifi -> DownloadState.WAITING_WIFI
        item.error != null -> DownloadState.FAILED
        else -> DownloadState.QUEUED
    }

    /** Tiles to delete with a district: those no other district on the device has. */
    fun removable(installed: Map<String, InstalledDistrict>, id: String): List<String> {
        val mine = installed[id]?.tiles ?: return emptyList()
        val used = installed.filterKeys { it != id }.values.flatMap { it.tiles }.toSet()
        return mine.filter { it !in used }
    }

    /** True when the device has an older file of the district, or lacks a layer it now wants. */
    fun needsUpdate(d: MapDistrict, have: InstalledDistrict?, layers: Set<MapLayer>): Boolean {
        if (have == null) return false
        if (have.sha256 != d.file.sha256) return true
        return d.satTiles > 0 && layers.any { it != MapLayer.MAP && it !in have.layers }
    }

    const val MAX_FAILURES = 5
}

/** Finding districts by the profile's words or by a position (D69). */
object MapDistricts {
    private fun key(s: String) = s.lowercase().replace(Regex("[^a-z]"), "")

    /** The district of [state] (name) and [district] (name), as the profile gives them. */
    fun find(catalog: MapCatalog, state: String, district: String): MapDistrict? {
        if (district.isBlank()) return null
        val st = catalog.states.firstOrNull { key(it.name) == key(state) || it.code.equals(state, ignoreCase = true) }
        val pool = st?.districts ?: catalog.states.flatMap { it.districts }
        return pool.firstOrNull { key(it.name) == key(district) }
            ?: pool.firstOrNull { key(it.name).startsWith(key(district)) || key(district).startsWith(key(it.name)) }
    }

    /** Districts whose box holds the point, smallest box first (boxes overlap at the edges). */
    fun at(catalog: MapCatalog, lat: Double, lon: Double): List<MapDistrict> =
        catalog.districts.filter { it.inBox(lat, lon) }.sortedBy { (it.north - it.south) * (it.east - it.west) }

    /** Districts whose name has [text], for the search box. */
    fun search(catalog: MapCatalog, text: String): List<MapDistrict> {
        val k = key(text)
        if (k.length < 2) return emptyList()
        return catalog.districts.filter { key(it.name).contains(k) }.sortedBy { it.name }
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

    /**
     * One grid covering all tiles, if they share the same step and lattice; else the first grid.
     * Tiles in decimetres and in metres (high ground, D85) together: all in metres.
     */
    internal fun ground(grids: List<DemGrid>): DemGrid? {
        if (grids.size <= 1) return grids.firstOrNull()
        val step = grids[0].step
        if (grids.any { abs(it.step - step) > 1e-12 }) return grids[0]
        val top = grids.maxOf { it.lat }
        val left = grids.minOf { it.lon }
        val rows = grids.maxOf { ((top - it.lat) / step).roundToInt() + it.rows }
        val cols = grids.maxOf { ((it.lon - left) / step).roundToInt() + it.cols }
        if (rows.toLong() * cols > 8_000_000L) return grids[0] // more than about 16 MB: keep it small
        val unit = grids.maxOf { it.unitM }
        val dm = ShortArray(rows * cols) { DemGrid.NONE }
        for (g in grids) {
            val k = g.unitM / unit
            val r0 = ((top - g.lat) / step).roundToInt()
            val c0 = ((g.lon - left) / step).roundToInt()
            for (r in 0 until g.rows) {
                for (c in 0 until g.cols) {
                    val v = g.dm[r * g.cols + c]
                    if (v != DemGrid.NONE) dm[(r0 + r) * cols + c0 + c] = if (k == 1f) v else Math.round(v * k).toShort()
                }
            }
        }
        return DemGrid(top, left, step, rows, cols, dm, unit)
    }
}
