package app.kite.probe.location

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.data.map.KmapReader
import app.kite.probe.data.map.LandCoverReader
import app.kite.probe.data.map.WorldReader
import app.kite.probe.domain.model.WorldOutline
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.domain.model.LandCover
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.data.world.WorldCore
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.usecase.MapMerge
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.log.AppLog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The offline map (docs/MAP-PLAN.md, D56, D57). In order of preference:
 * 1. a map file the user loaded from the phone's storage;
 * 2. downloaded tiles (Settings → Maps, Play build): the 2 × 2 tiles around the
 *    car are joined into one map and swapped when the car moves on;
 * 3. the map built into the app (`assets/maps/`, field-test and debug builds).
 * Loaded off the main thread.
 */
object MapStore {
    private const val TAG = "map"
    private const val IMPORTED = "maps/imported.kmap"
    private const val WORLD = "maps/world.kwld"

    var pack by mutableStateOf<MapPack?>(null)
        private set
    /** What the map page says while there is no map, or after a failed load. */
    var status by mutableStateOf("Loading the map…")
        private set
    /** True when the map came from a file the user loaded. */
    var imported by mutableStateOf(false)
        private set

    /** Tiles in the map now (empty when it is not made of tiles). */
    var tiles by mutableStateOf<List<String>>(emptyList())
        private set

    /**
     * Every map tile on the device (D91). The map page draws all of them, each in its own place
     * on the world outline; [tiles] is only the block around the car for the 3D view and the core.
     */
    var installedTiles by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Goes up when tile files or their layers change, so drawings made from them are made again. */
    var tileEpoch by mutableStateOf(0)
        private set

    /** The whole world's outline (Natural Earth, built in; D91), or null until read. */
    var world by mutableStateOf<WorldOutline?>(null)
        private set

    /** Satellite pictures and land cover of the tiles on screen (MAP-PLAN M4); empty when there are none. */
    var imagery by mutableStateOf<List<TileImagery>>(emptyList())
        private set

    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + app.kite.probe.log.LogErrors)
    @Volatile private var layersChanged = false
    @Volatile private var focusLat = Double.NaN
    @Volatile private var focusLon = Double.NaN

    fun ensureLoaded(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        // Both builds: the field-test build has no queue, but it keeps districts loaded from files (D82).
        MapDownloads.init(app)
        scope.launch { loadBest(app) }
        scope.launch {
            try {
                world = app.assets.open(WORLD).use { WorldReader.read(it) }.also { AppLog.i(TAG, "world outline: ${it.countries} countries") }
            } catch (e: Exception) {
                AppLog.i(TAG, "world outline unreadable: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * One downloaded tile for the map page (D91): the full map, or with [overview] only its main
     * roads, rivers and big areas. Null when it is missing or unreadable. Call off the main thread.
     */
    fun readTile(context: Context, tile: String, overview: Boolean): MapPack? = try {
        val f = File(MapDownloads.tilesDir(context), "$tile.kmap")
        if (!f.isFile) null else f.inputStream().use { KmapReader.read(it) }.let { if (overview) MapLevels.overview(it) else it }
    } catch (e: Exception) {
        AppLog.i(TAG, "tile $tile unreadable: ${e.message}")
        null
    }

    /** One downloaded tile's pictures, shrunk by [sample] (1 = full size). Null when it has none. */
    fun readTileImagery(context: Context, tile: String, sample: Int, landCover: Boolean): TileImagery? {
        val dir = MapDownloads.tilesDir(context)
        val layers = MapDownloads.layers
        return readImagery(
            tile,
            File(dir, "$tile.sat.webp").takeIf { MapLayer.SATELLITE in layers && it.isFile }?.let { f -> { f.inputStream() } },
            File(dir, "$tile.klc").takeIf { landCover && MapLayer.LAND_COVER in layers && it.isFile }?.let { f -> { f.readBytes() } },
            sample,
        )
    }

    /** Copies a `.kmap` file the user picked, checks it, and uses it. Returns a message for the screen. */
    suspend fun import(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val target = File(context.filesDir, IMPORTED)
        val tmp = File(target.path + ".tmp")
        try {
            target.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: return@withContext "Could not open that file"
            val bytes = tmp.readBytes()
            val p = KmapReader.read(bytes.inputStream()) // throws on a bad file
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            use(p, imported = true, ms = 0)
            imagery = emptyList()
            WorldCore.load(listOf(bytes), emptyList(), p.name)
            "Loaded “${p.name}”"
        } catch (e: Exception) {
            tmp.delete()
            AppLog.i(TAG, "import failed: ${e.javaClass.simpleName}: ${e.message}")
            "Not a Kite map file (${e.message ?: e.javaClass.simpleName})"
        }
    }

    /**
     * Where the map should be: the car (or the demo car). Loads other tiles when the
     * point moves into a different 2 × 2 block. Cheap to call on every GPS fix.
     */
    fun focus(context: Context, lat: Double, lon: Double) {
        val old = if (focusLat.isNaN()) null else TileGrid.block(focusLat, focusLon)
        focusLat = lat
        focusLon = lon
        if (imported || old == TileGrid.block(lat, lon)) return
        val app = context.applicationContext
        scope.launch { loadBest(app) }
    }

    /** Downloads finished, tiles were deleted or a layer was switched: load again. */
    fun tilesChanged(context: Context) {
        layersChanged = true
        tileEpoch++
        val app = context.applicationContext
        scope.launch { loadBest(app) }
    }

    /** Forgets the loaded file and goes back to the map built into the app. */
    fun useBuiltIn(context: Context) {
        File(context.filesDir, IMPORTED).delete()
        val app = context.applicationContext
        scope.launch { loadBest(app) }
    }

    @Synchronized
    private fun loadBest(context: Context) {
        val t0 = SystemClock.elapsedRealtime()
        val onDevice = MapDownloads.tilesDir(context).listFiles { f -> f.name.endsWith(".kmap") }
            ?.map { it.name.removeSuffix(".kmap") }?.filter { TileGrid.parse(it) != null }?.toSet().orEmpty()
        if (onDevice != installedTiles) installedTiles = onDevice
        try {
            val file = File(context.filesDir, IMPORTED)
            if (file.isFile) {
                try {
                    val bytes = file.readBytes()
                    val p = KmapReader.read(bytes.inputStream())
                    use(p, imported = true, ms = SystemClock.elapsedRealtime() - t0)
                    imagery = emptyList()
                    WorldCore.load(listOf(bytes), emptyList(), p.name)
                    return
                } catch (e: Exception) {
                    AppLog.i(TAG, "loaded map file unreadable, using the built-in map: ${e.message}")
                }
            }
            if (loadTiles(context, t0)) return
            val name = context.assets.list("maps")?.sorted()?.firstOrNull { it.endsWith(".kmap") }
            if (name == null) {
                pack = null
                imported = false
                tiles = emptyList()
                WorldCore.clear()
                imagery = emptyList()
                status = if (MapDownloads.enabled) "No map yet. Download your area in Settings → Maps (Wi-Fi)."
                else "No map yet. Download your district in Settings → Maps."
                AppLog.i(TAG, "no map")
                return
            }
            val bytes = context.assets.open("maps/$name").use { it.readBytes() }
            val p = KmapReader.read(bytes.inputStream())
            tiles = emptyList()
            use(p, imported = false, ms = SystemClock.elapsedRealtime() - t0)
            // Pictures for the built-in map: assets named by tile, like the downloads (debug and field-test builds).
            val assetNames = context.assets.list("maps")?.toSet().orEmpty()
            val tilesHere = assetNames.mapNotNull { n -> MapLayer.entries.drop(1).firstOrNull { n.endsWith(it.suffix) }?.let { n.removeSuffix(it.suffix) } }
                .toSet().filter { t -> TileGrid.parse(t)?.let { overlaps(t, p) } == true }.sorted()
            val img = tilesHere.mapNotNull { t ->
                readImagery(
                    t,
                    "$t.sat.webp".takeIf { it in assetNames }?.let { { context.assets.open("maps/$it") } },
                    "$t.klc".takeIf { it in assetNames }?.let { n -> { context.assets.open("maps/$n").use { it.readBytes() } } },
                )
            }
            imagery = img
            WorldCore.load(listOf(bytes), img.mapNotNull { it.landCoverBytes }, p.name)
        } catch (e: Exception) {
            pack = null
            status = "The map could not be loaded (${e.message ?: e.javaClass.simpleName})"
            AppLog.i(TAG, "load failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Joins the downloaded tiles around the focus point. False when there are none on the device. */
    private fun loadTiles(context: Context, t0: Long): Boolean {
        val dir = MapDownloads.tilesDir(context)
        val have = dir.listFiles { f -> f.name.endsWith(".kmap") }?.map { it.name.removeSuffix(".kmap") }
            ?.filter { TileGrid.parse(it) != null }?.sorted().orEmpty()
        if (have.isEmpty()) return false
        val lat: Double
        val lon: Double
        if (focusLat.isNaN()) {
            // No position yet: the middle of the tiles on the device.
            val c = have.mapNotNull { TileGrid.centre(it) }
            lat = c.map { it[0] }.average()
            lon = c.map { it[1] }.average()
        } else {
            lat = focusLat
            lon = focusLon
        }
        var want = TileGrid.block(lat, lon).filter { it in have }
        if (want.isEmpty()) {
            // The car is away from every downloaded tile: show the nearest ones.
            val near = have.minBy { t -> TileGrid.centre(t)!!.let { (it[0] - lat) * (it[0] - lat) + (it[1] - lon) * (it[1] - lon) } }
            val c = TileGrid.centre(near)!!
            want = TileGrid.block(c[0], c[1]).filter { it in have }
        }
        if (want == tiles && pack != null && !layersChanged) return true
        layersChanged = false
        // The same bytes go to the Kotlin reader (drawing) and the Rust world core (terrain, D58).
        val files = ArrayList<ByteArray>(want.size)
        val packs = want.mapNotNull { t ->
            try {
                val bytes = File(dir, "$t.kmap").readBytes()
                KmapReader.read(bytes.inputStream()).also { files += bytes }
            } catch (e: Exception) {
                AppLog.i(TAG, "tile $t unreadable: ${e.message}")
                null
            }
        }
        if (packs.isEmpty()) return false
        val merged = MapMerge.merge(packs, "Downloaded map (${packs.size} of ${want.size} tiles)")
        tiles = want
        use(merged, imported = false, ms = SystemClock.elapsedRealtime() - t0)
        val layers = MapDownloads.layers
        val img = want.mapNotNull { t ->
            readImagery(
                t,
                File(dir, "$t.sat.webp").takeIf { MapLayer.SATELLITE in layers && it.isFile }?.let { f -> { f.inputStream() } },
                File(dir, "$t.klc").takeIf { MapLayer.LAND_COVER in layers && it.isFile }?.let { f -> { f.readBytes() } },
            )
        }
        imagery = img
        WorldCore.load(files, img.mapNotNull { it.landCoverBytes }, merged.name)
        return true
    }

    private fun use(p: MapPack, imported: Boolean, ms: Long) {
        AppLog.i(
            TAG,
            "map '${p.name}' built ${p.built} imported=$imported in ${ms}ms: roads=${p.roads.count} buildings=${p.buildings.count} " +
                "areas=${p.areas.count} waterways=${p.waterways.count} places=${p.places.count} " +
                "ground=${p.ground?.let { "${it.rows}x${it.cols}" } ?: "none"}",
        )
        this.imported = imported
        if (imported) tiles = emptyList()
        pack = p
        status = ""
    }

    private fun overlaps(tile: String, p: MapPack): Boolean {
        val box = TileGrid.box(tile) ?: return false
        return box[0] < p.north && box[2] > p.south && box[1] < p.east && box[3] > p.west
    }

    /** Reads one tile's pictures. A bad file is logged and left out; the map still works. */
    private fun readImagery(tile: String, sat: (() -> java.io.InputStream)?, landCover: (() -> ByteArray)?, sample: Int = 1): TileImagery? {
        val box = TileGrid.box(tile) ?: return null
        val bmp: Bitmap? = sat?.let { open ->
            try {
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565; inSampleSize = sample }
                open().use { BitmapFactory.decodeStream(it, null, opts) } ?: throw java.io.IOException("not a picture")
            } catch (e: Exception) {
                AppLog.i(TAG, "satellite $tile unreadable: ${e.message}")
                null
            }
        }
        var lcBytes: ByteArray? = null
        val lc: LandCover? = landCover?.let { read ->
            try {
                read().let { b -> LandCoverReader.read(b.inputStream(), step = 2).also { lcBytes = b } }
            } catch (e: Exception) {
                AppLog.i(TAG, "land cover $tile unreadable: ${e.message}")
                null
            }
        }
        if (bmp == null && lc == null) return null
        if (sample == 1) AppLog.i(TAG, "imagery $tile: satellite ${bmp?.let { "${it.width}x${it.height}" } ?: "none"}, land cover ${lc?.let { "${it.width}x${it.height}" } ?: "none"}")
        return TileImagery(tile, box[0], box[1], box[2], box[3], bmp, lc, lcBytes)
    }
}

/** The pictures of one 0.1° tile (MAP-PLAN M4). Row 0 of both is the north edge. */
class TileImagery(
    val tile: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val satellite: Bitmap?,
    val landCover: LandCover?,
    /** The `.klc` file as read, for the Rust world core. */
    val landCoverBytes: ByteArray?,
)
