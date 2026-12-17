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

class MapArea(val id: String, val name: String, val note: String, val tiles: List<String>, val bytes: Long)

class MapTile(val south: Double, val west: Double, val north: Double, val east: Double, val map: MapFile)

class MapFile(val file: String, val bytes: Long, val sha256: String)
