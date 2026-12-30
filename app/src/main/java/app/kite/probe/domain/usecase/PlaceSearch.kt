package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.PlaceKind

/** A place to choose as a destination. */
data class Found(val name: String, val kind: String, val lat: Double, val lon: Double, val distanceM: Double)

/**
 * Finds named places and roads in the offline maps (directions). Feed it tiles one at a time;
 * it keeps only the nearest [limit] matches, each name once per spot.
 */
class PlaceSearch(
    query: String,
    private val kind: PlaceKind?,
    private val lat: Double,
    private val lon: Double,
    private val limit: Int = 30,
) {
    private val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    private val found = HashMap<String, Found>()

    /** A category search needs no words; a name search needs two letters or more. */
    val usable get() = kind != null || words.sumOf { it.length } >= 2

    private fun matches(name: String): Boolean {
        if (words.isEmpty()) return true
        val low = name.lowercase()
        return words.all { it in low }
    }

    fun add(p: MapPack) {
        if (!usable) return
        val proj = LocalProjection(p.lat0, p.lon0)
        val places = p.places
        for (i in 0 until places.count) {
            val k = PlaceKind.of(places.kind[i])
            if (kind != null && k != kind) continue
            // A place without a name is listed by its kind, in a category search only.
            val own = p.names.getOrElse(places.name[i]) { "" }
            val name = own.ifEmpty { k.label }
            if (own.isEmpty() && kind == null) continue
            if (matches(name) || (kind == null && matches(k.label))) keep(name, k.label, proj.lat(places.y[i]), proj.lon(places.x[i]))
        }
        if (kind != null) return
        val roads = p.roads
        for (i in 0 until roads.count) {
            val name = p.names.getOrElse(roads.name[i]) { "" }
            if (name.isEmpty() || !matches(name)) continue
            val at = (roads.starts[i] + roads.starts[i + 1]) / 2
            keep(name, "Road", proj.lat(roads.xy[2 * at + 1]), proj.lon(roads.xy[2 * at]))
        }
    }

    private fun keep(name: String, what: String, atLat: Double, atLon: Double) {
        val d = TrackMath.distanceM(lat, lon, atLat, atLon)
        // A road is many pieces: one entry for each name, the nearest. Places: one for each spot of about 100 m.
        val key = if (what == "Road") "road:$name" else "$name:${(atLat * 1000).toInt()}:${(atLon * 1000).toInt()}"
        val old = found[key]
        if (old == null || d < old.distanceM) found[key] = Found(name, what, atLat, atLon, d)
    }

    fun results(): List<Found> = found.values.sortedBy { it.distanceM }.take(limit)
}
