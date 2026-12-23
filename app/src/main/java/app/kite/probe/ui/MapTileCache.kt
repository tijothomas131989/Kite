package app.kite.probe.ui

import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.WorldOutline
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.location.MapStore
import app.kite.probe.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One downloaded tile ready to draw, in its own metres (D91). */
class TileLayer(val tile: String, val overview: Boolean, val draw: MapDraw, val imagery: ImageryDraw?)

/**
 * The tiles the map page shows (D91): read in the background, one at a time, nearest the middle
 * of the screen first, and kept while there is room. Full tiles for close in, light overviews
 * (main roads, rivers, big areas) for a whole district or state. Each tile is read from its own
 * file, so a tile two districts share is drawn once.
 */
class MapTileCache(private val context: Context, private val dark: Boolean) {
    private val lock = Any()
    private val detail = lru(MAX_DETAIL)
    private val overview = lru(MAX_OVERVIEW)
    private val bad = HashSet<String>()

    /** Goes up when a tile is ready: the map draws again. */
    var version by mutableIntStateOf(0)
        private set

    /** Credit lines of the tiles read (the data licences' notices, as each map file carries them). */
    @Volatile var sources: String? = null
        private set

        /** True once any tile drawn has a satellite picture. */
    @Volatile var anySatellite = false
        private set

    @Volatile private var wanted: List<String> = emptyList()
    @Volatile private var wantDetail = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + app.kite.probe.log.LogErrors)

    init {
        scope.launch {
            while (true) {
                wake.receive()
                while (true) {
                    val d = wantDetail
                    val next = synchronized(lock) {
                        wanted.firstOrNull { it !in bad && !(if (d) detail else overview).containsKey(it) }
                    } ?: break
                    load(next, d)
                }
            }
        }
    }

    /** What to draw for [tile]: the full tile when wanted and ready, else its overview, else whatever is there. */
    fun get(tile: String, wantFull: Boolean): TileLayer? = synchronized(lock) {
        if (wantFull) detail[tile] ?: overview[tile] else overview[tile] ?: detail[tile]
    }

    /** The tiles now on screen, nearest the middle first. Cheap when nothing changed; called every frame. */
    fun want(tiles: List<String>, full: Boolean) {
        if (full == wantDetail && tiles == wanted) return
        wanted = tiles
        wantDetail = full
        wake.trySend(Unit)
    }

    fun close() {
        scope.cancel()
    }

    private fun load(tile: String, full: Boolean) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val pack = MapStore.readTile(context, tile, overview = !full)
        if (pack == null) {
            synchronized(lock) { bad += tile }
            return
        }
        val draw = MapDraw(pack)
        if (sources == null && pack.sources.isNotBlank()) sources = pack.sources
        val img = MapStore.readTileImagery(context, tile, if (full) 1 else 4, landCover = full)?.let { ImageryDraw(draw, listOf(it), dark) }
        if (img?.hasSatellite == true) anySatellite = true
        synchronized(lock) { (if (full) detail else overview)[tile] = TileLayer(tile, !full, draw, img) }
        version++
        if (full) AppLog.i("map", "tile $tile ready in ${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    companion object {
        /** Full tiles kept: about the screen of a tablet close in. */
        const val MAX_DETAIL = 14
        /** Overviews kept: a few districts. */
        const val MAX_OVERVIEW = 240

        private fun lru(max: Int) = object : LinkedHashMap<String, TileLayer>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TileLayer>?) = size > max
        }
    }
}

/**
 * What the map page draws in one flat projection ([frame], D91): the world outline, every
 * downloaded tile in its place, and the map in use when it is not made of tiles (built in, or a
 * file the user loaded), which gives way wherever a downloaded tile covers it.
 */
class MapScene(
    val frame: LocalProjection,
    val world: WorldPaths?,
    val installed: Set<String>,
    /** The built-in or loaded map, when it is not the downloaded tiles; null otherwise. */
    val base: MapDraw?,
    val baseImagery: ImageryDraw?,
) {
    /** x' = [0]·x + [1], y' = y + [2] from the base map's metres to the frame's. */
    val baseAffine: FloatArray? = base?.let { MapLevels.affine(it.pack.lat0, it.pack.lon0, frame.lat0, frame.lon0) }

    /** Each downloaded tile's square in the frame's metres. */
    val tileRects: Map<String, RectF> = installed.associateWith { t ->
        val b = TileGrid.box(t)!!
        RectF(frame.x(b[1]), frame.y(b[0]), frame.x(b[3]), frame.y(b[2]))
    }

    /** What the first view shows: the downloaded area, else the map in use, else the world. */
    val fitBox: RectF = MapLevels.bounds(installed)?.let { RectF(frame.x(it[1]), frame.y(it[0]), frame.x(it[3]), frame.y(it[2])) }
        ?: base?.let { d -> baseAffine!!.let { a -> RectF(d.minX * a[0] + a[1], d.minY + a[2], d.maxX * a[0] + a[1], d.maxY + a[2]) } }
        ?: RectF(frame.x(-170.0), frame.y(-50.0), frame.x(180.0), frame.y(75.0))

    /** The downloaded area as one box in the frame's metres, or null. */
    val installedBox: RectF? = MapLevels.bounds(installed)?.let { RectF(frame.x(it[1]), frame.y(it[0]), frame.x(it[3]), frame.y(it[2])) }

    /** Frame metres to the map's own coordinates and back, for the car and its track. */
    fun x(lon: Double) = frame.x(lon)
    fun y(lat: Double) = frame.y(lat)
}

/** The world outline as paths in the frame's metres, one per country and level (D91). */
class WorldPaths(world: WorldOutline, frame: LocalProjection) {
    val levels: List<Array<Path>> = world.levels.map { l ->
        Array(l.size) { i ->
            Path().apply {
                for (ring in l[i].rings) {
                    moveTo(frame.x(ring[0].toDouble()), frame.y(ring[1].toDouble()))
                    var k = 2
                    while (k < ring.size) { lineTo(frame.x(ring[k].toDouble()), frame.y(ring[k + 1].toDouble())); k += 2 }
                    close()
                }
            }
        }
    }

    /** West, south, east, north of each country in the frame's metres (from the finest level). */
    val boxes: FloatArray = world.levels.last().let { l ->
        FloatArray(l.size * 4).also { b ->
            l.forEachIndexed { i, c ->
                b[i * 4] = frame.x(c.box[0].toDouble()); b[i * 4 + 1] = frame.y(c.box[1].toDouble())
                b[i * 4 + 2] = frame.x(c.box[2].toDouble()); b[i * 4 + 3] = frame.y(c.box[3].toDouble())
            }
        }
    }
    val names: Array<String> = world.levels.last().map { it.name }.toTypedArray()
    val rank: IntArray = world.levels.last().map { it.rank }.toIntArray()
    val labelX: FloatArray = world.levels.last().map { frame.x(it.labelLon.toDouble()) }.toFloatArray()
    val labelY: FloatArray = world.levels.last().map { frame.y(it.labelLat.toDouble()) }.toFloatArray()
}
