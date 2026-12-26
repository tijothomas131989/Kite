package app.kite.probe.domain.model

/**
 * One offline map area (docs/MAP-PLAN.md, D56), read from a `.kmap` file.
 * Coordinates are metres east (x) and north (y) of [lat0], [lon0], kept in flat
 * arrays so a city of buildings costs a few megabytes and no objects per point.
 *
 * Real data and estimates stay apart: [Roads.widthDm] and [Buildings.heightDm]
 * are 0 when the map does not say; the app's estimates are labelled as such.
 */
class MapPack(
    val name: String,
    val built: String,
    /** Credits and licences, one per line. Always shown with the map. */
    val sources: String,
    val lat0: Double,
    val lon0: Double,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val names: Array<String>,
    val roads: Roads,
    val buildings: Buildings,
    val areas: Areas,
    val waterways: Waterways,
    val places: Places,
    val ground: DemGrid?,
) {
    fun contains(lat: Double, lon: Double) = lat in south..north && lon in west..east
}

/** Lines or rings: feature i has points [starts]\[i] until [starts]\[i+1] in [xy] (x, y pairs). */
open class Shapes(val count: Int, val starts: IntArray, val xy: FloatArray) {
    fun points(i: Int) = starts[i + 1] - starts[i]
}

class Roads(
    count: Int, starts: IntArray, xy: FloatArray,
    val cls: ByteArray,
    /** Bit 0 one-way (points in the travel direction), bit 1 bridge, bit 2 tunnel. */
    val flags: ByteArray,
    /** Width from the map in decimetres, 0 = not mapped. */
    val widthDm: IntArray,
    val lanes: ByteArray,
    val maxSpeed: ByteArray,
    val name: IntArray,
) : Shapes(count, starts, xy)

class Buildings(
    count: Int, starts: IntArray, xy: FloatArray,
    /** Height from the map in decimetres, 0 = not mapped. */
    val heightDm: IntArray,
    val levels: ByteArray,
    val kind: ByteArray,
) : Shapes(count, starts, xy)

class Areas(count: Int, starts: IntArray, xy: FloatArray, val kind: ByteArray, val name: IntArray) : Shapes(count, starts, xy)

class Waterways(count: Int, starts: IntArray, xy: FloatArray, val kind: ByteArray, val name: IntArray) : Shapes(count, starts, xy)

class Places(val count: Int, val x: FloatArray, val y: FloatArray, val kind: ByteArray, val name: IntArray)

/**
 * Ground height on a regular latitude/longitude grid (Copernicus DEM, about 30 m).
 * Row 0 is the north edge. Decimetres (or metres, see [unitM]); [NONE] where there is no value.
 * It is the ground with trees and roofs (a surface model), not the road itself.
 */
class DemGrid(
    val lat: Double, val lon: Double, val step: Double, val rows: Int, val cols: Int, val dm: ShortArray,
    /** Metres per stored unit: 0.1 (decimetres, map section 6) or 1 (whole metres, section 7, for ground above 3276 m, D85). */
    val unitM: Float = 0.1f,
) {
    companion object {
        const val NONE: Short = -32768
    }
}

/** Road classes, in the file's numbering (tools/map/build_pack.py). */
object RoadClass {
    const val MOTORWAY = 0
    const val TRUNK = 1
    const val PRIMARY = 2
    const val SECONDARY = 3
    const val TERTIARY = 4
    const val UNCLASSIFIED = 5
    const val RESIDENTIAL = 6
    const val SERVICE = 7
    const val TRACK = 8
    const val PATH = 9
    const val COUNT = 10
}

/** Area kinds, in the file's numbering. */
object AreaKind {
    const val WATER = 0
    const val WETLAND = 1
    const val PARK = 2
    const val FOREST = 3
    const val FARMLAND = 4
    const val GRASS = 5
    const val RESIDENTIAL = 6
    const val COMMERCIAL = 7
    const val INDUSTRIAL = 8
    const val OTHER = 9
    const val PLANTATION = 10
    const val COUNT = 11
}

/** Waterway kinds, in the file's numbering. */
object WaterwayKind {
    const val RIVER = 0
    const val CANAL = 1
    const val STREAM = 2
    const val DRAIN = 3
    const val COUNT = 4
}

/** Place kinds, in the file's numbering. */
enum class PlaceKind(val label: String) {
    FUEL("Fuel"), HOSPITAL("Hospital"), POLICE("Police"), SCHOOL("School"), WORSHIP("Place of worship"),
    FOOD("Food"), SHOP("Shop"), BANK("Bank"), PHARMACY("Pharmacy"), BUS("Bus"), CHARGING("EV charging");

    companion object {
        fun of(b: Byte): PlaceKind = entries.getOrElse(b.toInt()) { SHOP }
    }
}
