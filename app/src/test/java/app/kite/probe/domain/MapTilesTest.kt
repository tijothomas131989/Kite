package app.kite.probe.domain

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapArea
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapFile
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.MapTile
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.usecase.Ground
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapDownloadPlan
import app.kite.probe.domain.usecase.MapMerge
import app.kite.probe.domain.usecase.TileGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapTilesTest {
    @Test fun tileNamesGoBothWays() {
        assertEquals("n095e0765", TileGrid.id(95, 765))
        assertEquals(listOf(95, 765), TileGrid.parse("n095e0765")!!.toList())
        assertEquals(listOf(-12, -3), TileGrid.parse(TileGrid.id(-12, -3))!!.toList())
        assertNull(TileGrid.parse("kottayam"))
        assertEquals(listOf(9.5, 76.5, 9.6, 76.6), TileGrid.box("n095e0765")!!.toList())
        assertEquals("n095e0765", TileGrid.idAt(9.5912, 76.5222)) // Kottayam town
        assertEquals("n099e0762", TileGrid.idAt(9.9816, 76.2999)) // Ernakulam
    }

    @Test fun blockTakesTheNeighboursTowardTheNearestEdges() {
        // Kottayam town: 9.59 is in the north half of its tile, 76.52 in the west half.
        assertEquals(listOf("n095e0765", "n096e0765", "n095e0764", "n096e0764"), TileGrid.block(9.59, 76.52))
        assertEquals(listOf("n095e0765", "n094e0765", "n095e0766", "n094e0766"), TileGrid.block(9.51, 76.58))
    }

    private fun tile(id: String, bytes: Long, sha: String) = id to MapTile(
        0.0, 0.0, 0.0, 0.0, MapFile("$id.kmap", bytes, sha),
        satellite = if (id == "d") null else MapFile("$id.sat.webp", 10, "s$sha"),
        landCover = MapFile("$id.klc", 1, "l$sha"),
    )

    private val all = setOf(MapLayer.MAP, MapLayer.SATELLITE, MapLayer.LAND_COVER)
    private val mapOnly = setOf(MapLayer.MAP)
    private fun names(files: List<MapFile>) = files.map { it.file }

    private val catalog = MapCatalog(
        1, "2026-12-17T00:00Z", "", emptyList(),
        listOf(
            MapArea("district", "Kottayam district", "", listOf("a", "b", "c"), 600),
            MapArea("kochi", "Kottayam to Kochi", "", listOf("c", "d"), 700),
        ),
        mapOf(tile("a", 100, "1"), tile("b", 200, "2"), tile("c", 300, "3"), tile("d", 400, "4")),
    )

    @Test fun downloadPlanFetchesOnlyMissingOrChangedFiles() {
        val district = catalog.areas[0]
        assertEquals(listOf("a.kmap", "b.kmap", "c.kmap"), names(MapDownloadPlan.needed(catalog, district, mapOnly, emptyMap())))
        val local = mapOf("a.kmap" to "1", "b.kmap" to "old", "a.sat.webp" to "s1")
        assertEquals(listOf("b.kmap", "c.kmap"), names(MapDownloadPlan.needed(catalog, district, mapOnly, local)))
        assertEquals(500L, MapDownloadPlan.bytes(MapDownloadPlan.needed(catalog, district, mapOnly, local)))
        assertEquals(
            listOf("a.klc", "b.kmap", "b.sat.webp", "b.klc", "c.kmap", "c.sat.webp", "c.klc"),
            names(MapDownloadPlan.needed(catalog, district, all, local)),
        )
        assertEquals(2, MapDownloadPlan.present(district, local))
    }

    @Test fun layerSizes() {
        val kochi = catalog.areas[1]
        assertEquals(700L, MapDownloadPlan.areaBytes(catalog, kochi, mapOnly))
        assertEquals(700L + 10 + 2, MapDownloadPlan.areaBytes(catalog, kochi, all)) // tile d has no satellite picture
        assertEquals(10L, MapDownloadPlan.layerBytes(catalog, kochi, MapLayer.SATELLITE))
    }

    @Test fun findsFilesByName() {
        assertEquals("s2", MapDownloadPlan.find(catalog, "b.sat.webp")!!.sha256)
        assertEquals("l3", MapDownloadPlan.find(catalog, "c.klc")!!.sha256)
        assertNull(MapDownloadPlan.find(catalog, "d.sat.webp"))
        assertNull(MapDownloadPlan.find(catalog, "x.kmap"))
        assertNull(MapDownloadPlan.find(catalog, "a.txt"))
    }

    @Test fun deletingAnAreaKeepsTilesAnotherAreaUses() {
        val district = catalog.areas[0]
        assertEquals(listOf("a", "b"), MapDownloadPlan.removable(catalog, district, setOf("district", "kochi")))
        assertEquals(listOf("a", "b", "c"), MapDownloadPlan.removable(catalog, district, setOf("district")))
    }

    /** A one-road, one-place tile in its own projection, like the files CI makes. */
    private fun pack(s: Double, w: Double, road: List<DoubleArray>, place: DoubleArray, ground: DemGrid?): MapPack {
        val lat0 = s + 0.05
        val lon0 = w + 0.05
        val p = LocalProjection(lat0, lon0)
        val xy = FloatArray(road.size * 2)
        road.forEachIndexed { i, ll -> xy[2 * i] = p.x(ll[1]); xy[2 * i + 1] = p.y(ll[0]) }
        return MapPack(
            "t", "2026-12-17T00:00Z", "OSM\nDEM", lat0, lon0, s, w, s + 0.1, w + 0.1, arrayOf("", "MC Road"),
            Roads(1, intArrayOf(0, road.size), xy, byteArrayOf(2), byteArrayOf(0), intArrayOf(0), byteArrayOf(0), byteArrayOf(0), intArrayOf(1)),
            Buildings(0, IntArray(1), FloatArray(0), IntArray(0), ByteArray(0), ByteArray(0)),
            Areas(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0)),
            Waterways(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0)),
            Places(1, floatArrayOf(p.x(place[1])), floatArrayOf(p.y(place[0])), byteArrayOf(0), intArrayOf(1)),
            ground,
        )
    }

    @Test fun mergedTilesKeepEveryPointWhereItWas() {
        // A road crossing from one tile to the one north of it, clipped at 9.6 like CI does.
        val a = pack(9.5, 76.5, listOf(doubleArrayOf(9.55, 76.52), doubleArrayOf(9.6, 76.53)), doubleArrayOf(9.51, 76.51), null)
        val b = pack(9.6, 76.5, listOf(doubleArrayOf(9.6, 76.53), doubleArrayOf(9.68, 76.55)), doubleArrayOf(9.69, 76.59), null)
        val m = MapMerge.merge(listOf(a, b), "two")
        val p = LocalProjection(m.lat0, m.lon0)
        assertEquals(9.6, m.lat0, 1e-9)
        assertEquals(2, m.roads.count)
        assertEquals(listOf(0, 2, 4), m.roads.starts.toList())
        // The shared point at the edge lands on the same spot from both tiles (within 2 cm).
        assertEquals(m.roads.xy[2], m.roads.xy[4], 0.02f)
        assertEquals(m.roads.xy[3], m.roads.xy[5], 0.02f)
        assertEquals(9.68, p.lat(m.roads.xy[7]), 1e-6)
        assertEquals(76.55, p.lon(m.roads.xy[6]), 1e-6)
        assertEquals(9.51, p.lat(m.places.y[0]), 1e-6)
        assertEquals(76.59, p.lon(m.places.x[1]), 1e-6)
        // Names are renumbered: both places point at "MC Road".
        assertEquals("MC Road", m.names[m.places.name[1]])
        assertEquals("MC Road", m.names[m.roads.name[1]])
        assertEquals("OSM\nDEM", m.sources)
    }

    @Test fun groundGridsJoinOnTheSameLattice() {
        val step = 0.01
        val north = DemGrid(9.62, 76.50, step, 3, 3, ShortArray(9) { 100 }) // 10 m
        val south = DemGrid(9.60, 76.50, step, 3, 3, ShortArray(9) { 300 }) // 30 m, overlaps one row
        val g = MapMerge.merge(
            listOf(
                pack(9.6, 76.5, listOf(doubleArrayOf(9.61, 76.51), doubleArrayOf(9.62, 76.52)), doubleArrayOf(9.61, 76.51), north),
                pack(9.5, 76.5, listOf(doubleArrayOf(9.55, 76.51), doubleArrayOf(9.56, 76.52)), doubleArrayOf(9.55, 76.51), south),
            ),
            "two",
        ).ground!!
        assertEquals(5, g.rows)
        assertEquals(3, g.cols)
        assertEquals(10f, Ground.heightM(g, 9.62, 76.51)!!, 1e-3f)
        assertEquals(30f, Ground.heightM(g, 9.58, 76.51)!!, 1e-3f)
    }
}
