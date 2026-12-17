package app.kite.probe.domain.model

/**
 * The list of downloadable maps (D57, docs/MAP-PLAN.md M2), as published by CI
 * in `catalog.json` on the GitHub Release "maps". An area is a list of 0.1° tiles;
 * a tile shared by two areas is downloaded once.
 */
class MapCatalog(
    val format: Int,
    val built: String,
    /** OpenStreetMap data date (UTC). */
    val osm: String,
    val credits: List<String>,
    val areas: List<MapArea>,
    val tiles: Map<String, MapTile>,
)

/** [bytes]: the map layer only; [MapDownloadPlan.areaBytes] adds the other layers. */
class MapArea(val id: String, val name: String, val note: String, val tiles: List<String>, val bytes: Long)

/**
 * One 0.1° tile. [map] (roads, buildings, places, ground height) is always there;
 * [satellite] (Sentinel-2 picture, `.sat.webp`) and [landCover] (ESA WorldCover,
 * `.klc`) are extra layers the user may leave out (MAP-PLAN M4).
 */
class MapTile(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val map: MapFile,
    val satellite: MapFile? = null,
    val landCover: MapFile? = null,
) {
    fun file(layer: MapLayer): MapFile? = when (layer) {
        MapLayer.MAP -> map
        MapLayer.SATELLITE -> satellite
        MapLayer.LAND_COVER -> landCover
    }
}

/** What a tile can hold. [MAP] is needed for everything else and cannot be left out. */
enum class MapLayer(val label: String, val suffix: String) {
    MAP("Map and ground height", ".kmap"),
    SATELLITE("Satellite pictures", ".sat.webp"),
    LAND_COVER("Land cover", ".klc"),
}

class MapFile(val file: String, val bytes: Long, val sha256: String)
