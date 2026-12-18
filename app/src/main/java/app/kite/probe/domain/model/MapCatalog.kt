package app.kite.probe.domain.model

/**
 * The list of downloadable maps (D57, D69, docs/MAP-PLAN.md M2b), as published by CI
 * in `catalog.json` on the GitHub Release "maps": every state and union territory of
 * India, and in each its districts. A district is one file (a ZIP of its 0.1° tiles);
 * a tile shared by two districts is in both files and stored once on the device.
 */
class MapCatalog(
    val format: Int,
    val built: String,
    /** OpenStreetMap data date (UTC). */
    val osm: String,
    val credits: List<String>,
    val states: List<MapState>,
) {
    private val byId: Map<String, MapDistrict> = states.flatMap { it.districts }.associateBy { it.id }
    val districts: Collection<MapDistrict> get() = byId.values
    fun district(id: String): MapDistrict? = byId[id]
    fun state(code: String): MapState? = states.firstOrNull { it.code == code }
}

class MapState(val code: String, val name: String, val districts: List<MapDistrict>) {
    val bytes: Long get() = districts.sumOf { it.file.bytes }
}

/**
 * One district: [file] is its ZIP at [url]; [tiles] how many 0.1° tiles it has; [satTiles]
 * how many of them carry satellite pictures and land cover. The box is the district's outline box.
 */
class MapDistrict(
    val id: String,
    val name: String,
    val stateCode: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val tiles: Int,
    val file: MapFile,
    val url: String,
    val satTiles: Int = 0,
) {
    fun inBox(lat: Double, lon: Double) = lat in south..north && lon in west..east
}

/** What a tile can hold. [MAP] is needed for everything else and cannot be left out. */
enum class MapLayer(val label: String, val suffix: String) {
    MAP("Map and ground height", ".kmap"),
    SATELLITE("Satellite pictures", ".sat.webp"),
    LAND_COVER("Land cover", ".klc"),
}

class MapFile(val file: String, val bytes: Long, val sha256: String)

/** A district on the device: the file it came from ([sha256]), its tiles, and the layers unpacked. */
data class InstalledDistrict(val sha256: String, val tiles: List<String>, val layers: Set<MapLayer>)

/** One district in the download queue. [done]: bytes already on the device (resumes from there). */
data class QueueItem(
    val id: String,
    val name: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
    val done: Long = 0,
    val paused: Boolean = false,
    /** The last failure, shown to the user; the queue tries again later. */
    val error: String? = null,
    val failures: Int = 0,
)

/** What the download manager shows for a queued district. */
enum class DownloadState(val label: String) {
    DOWNLOADING("Downloading"),
    QUEUED("In the queue"),
    WAITING_WIFI("Waiting for Wi-Fi"),
    PAUSED("Paused"),
    FAILED("Failed, will try again"),
}
