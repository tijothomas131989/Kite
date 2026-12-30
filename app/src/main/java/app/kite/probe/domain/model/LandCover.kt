package app.kite.probe.domain.model

/**
 * Land cover of one map tile (MAP-PLAN M4): ESA WorldCover 2021 classes on a
 * regular lat/lon grid, row 0 at the north edge. From a `.klc` file
 * (tools/map/build_imagery.py). Used to colour the ground where OpenStreetMap
 * has no land use, and later the 3D world.
 */
class LandCover(
    val width: Int,
    val height: Int,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    /** WorldCover class per cell (unsigned byte), row by row from the north-west. */
    val classes: ByteArray,
) {
    init {
        require(width > 0 && height > 0 && classes.size == width * height) { "land cover size" }
        require(north > south && east > west) { "land cover box" }
    }

    /** The class at a point, or [NONE] outside the tile. */
    fun classAt(lat: Double, lon: Double): Int {
        if (lat < south || lat > north || lon < west || lon > east) return NONE
        val r = ((north - lat) / (north - south) * height).toInt().coerceIn(0, height - 1)
        val c = ((lon - west) / (east - west) * width).toInt().coerceIn(0, width - 1)
        return classes[r * width + c].toInt() and 0xFF
    }

    companion object {
        const val NONE = 0
        const val TREES = 10
        const val SHRUBS = 20
        const val GRASS = 30
        const val CROPS = 40
        const val BUILT_UP = 50
        const val BARE = 60
        const val SNOW = 70
        const val WATER = 80
        const val WETLAND = 90
        const val MANGROVES = 95
        const val MOSS = 100

        /** Plain words for a class, for the Map page. */
        fun name(c: Int): String = when (c) {
            TREES -> "trees"
            SHRUBS -> "shrubs"
            GRASS -> "grass"
            CROPS -> "fields and crops"
            BUILT_UP -> "built-up"
            BARE -> "bare ground"
            SNOW -> "snow and ice"
            WATER -> "water"
            WETLAND -> "wetland"
            MANGROVES -> "mangroves"
            MOSS -> "moss"
            else -> "unknown"
        }
    }
}
