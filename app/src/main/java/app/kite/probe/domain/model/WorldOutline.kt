package app.kite.probe.domain.model

/**
 * Every country's outline (Natural Earth, public domain, India's point of view; D91), drawn
 * under the downloaded map tiles so each map sits in its place on the whole world.
 * [levels]: the same countries at falling simplification, coarsest first.
 */
class WorldOutline(val levels: List<List<Country>>) {
    val countries: Int get() = levels.firstOrNull()?.size ?: 0
}

/**
 * One country at one level of detail. Each ring is longitude, latitude pairs in degrees;
 * [box] is west, south, east, north over all its rings.
 */
class Country(
    val name: String,
    val labelLon: Float,
    val labelLat: Float,
    /** Natural Earth's label rank: 0–2 big countries, up to 10 small ones. */
    val rank: Int,
    val rings: List<FloatArray>,
    val box: FloatArray,
)
