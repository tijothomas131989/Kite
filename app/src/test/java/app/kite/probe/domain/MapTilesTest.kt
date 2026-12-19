package app.kite.probe.domain

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapFile
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.MapState
import app.kite.probe.domain.model.MapDistrict
import app.kite.probe.domain.model.InstalledDistrict
import app.kite.probe.domain.model.DownloadState
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.usecase.Ground
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapDistricts
import app.kite.probe.domain.usecase.MapQueue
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

    private fun district(id: String, name: String, state: String, s: Double, w: Double, n: Double, e: Double, sha: String = "x", sat: Int = 0) =
        MapDistrict(id, name, state, s, w, n, e, 3, MapFile("$id.zip", 100, sha), "https://x/$id.zip", sat)

    private val catalog = MapCatalog(
        2, "2026-12-18T00:00Z", "", emptyList(),
        listOf(
            MapState("KL", "Kerala", listOf(
                district("kl-kottayam", "Kottayam", "KL", 9.3, 76.3, 10.0, 77.0),
                district("kl-ernakulam", "Ernakulam", "KL", 9.8, 76.1, 10.3, 76.9),
            )),
            MapState("TN", "Tamil Nadu", listOf(district("tn-the-nilgiris", "The Nilgiris", "TN", 11.1, 76.2, 11.6, 77.0))),
        ),
    )

    @Test fun findsTheProfileDistrict() {
        assertEquals("kl-kottayam", MapDistricts.find(catalog, "Kerala", "Kottayam")!!.id)
        assertEquals("kl-kottayam", MapDistricts.find(catalog, "KL", "kottayam ")!!.id)
        assertEquals("tn-the-nilgiris", MapDistricts.find(catalog, "Tamil Nadu", "The Nilgiris")!!.id)
        assertEquals("tn-the-nilgiris", MapDistricts.find(catalog, "", "Nilgiris")?.id ?: MapDistricts.search(catalog, "Nilgiris")[0].id)
        assertNull(MapDistricts.find(catalog, "Kerala", ""))
        assertEquals(listOf("kl-ernakulam", "kl-kottayam"), MapDistricts.at(catalog, 9.9, 76.5).map { it.id }) // smaller box first
        assertEquals(listOf("Ernakulam"), MapDistricts.search(catalog, "erna").map { it.name })
    }

    @Test fun queueAddsPausesResumesAndOrders() {
        val k = catalog.district("kl-kottayam")!!
        val e = catalog.district("kl-ernakulam")!!
        var q = MapQueue.add(MapQueue.add(emptyList(), k), e)
        assertEquals("kl-kottayam", MapQueue.next(q)!!.id)
        q = MapQueue.progress(q, "kl-kottayam", 40)
        q = MapQueue.pause(q, "kl-kottayam")
        assertEquals("kl-ernakulam", MapQueue.next(q)!!.id)
        assertEquals(DownloadState.PAUSED, MapQueue.state(q[0], null, true))
        q = MapQueue.resume(q, "kl-kottayam")
        assertEquals(40L, q[0].done) // resumes where it stopped
        q = MapQueue.first(q, "kl-ernakulam")
        assertEquals("kl-ernakulam", MapQueue.next(q)!!.id)
        assertEquals(DownloadState.WAITING_WIFI, MapQueue.state(q[0], null, false))
        assertEquals(DownloadState.DOWNLOADING, MapQueue.state(q[0], "kl-ernakulam", true))
        q = MapQueue.pauseAll(q)
        assertNull(MapQueue.next(q))
        q = MapQueue.resumeAll(q)
        q = MapQueue.add(q, k) // adding again keeps the bytes already fetched
        assertEquals(40L, q.first { it.id == "kl-kottayam" }.done)
        val changed = MapDistrict(k.id, k.name, "KL", k.south, k.west, k.north, k.east, 3, MapFile(k.file.file, 120, "new"), k.url)
        q = MapQueue.add(q, changed) // a new file starts again from zero
        assertEquals(0L, q.first { it.id == "kl-kottayam" }.done)
        assertEquals(1, MapQueue.remove(q, "kl-kottayam").size)
    }

    @Test fun failuresGoToTheBackAndStopAfterFive() {
        var q = MapQueue.add(MapQueue.add(emptyList(), catalog.district("kl-kottayam")!!), catalog.district("kl-ernakulam")!!)
        q = MapQueue.failed(q, "kl-kottayam", "timeout")
        assertEquals("kl-ernakulam", MapQueue.next(q)!!.id)
        repeat(4) { q = MapQueue.failed(q, "kl-kottayam", "timeout") }
        q = MapQueue.remove(q, "kl-ernakulam")
        assertNull(MapQueue.next(q))
        assertEquals(DownloadState.FAILED, MapQueue.state(q[0], null, true))
        assertEquals("kl-kottayam", MapQueue.next(MapQueue.resume(q, "kl-kottayam"))!!.id) // Retry clears it
    }

    @Test fun deletingADistrictKeepsSharedTiles() {
        val installed = mapOf(
            "kl-kottayam" to InstalledDistrict("x", listOf("a", "b", "c"), setOf(MapLayer.MAP)),
            "kl-ernakulam" to InstalledDistrict("x", listOf("c", "d"), setOf(MapLayer.MAP)),
        )
        assertEquals(listOf("a", "b"), MapQueue.removable(installed, "kl-kottayam"))
        assertEquals(listOf("a", "b", "c"), MapQueue.removable(installed - "kl-ernakulam", "kl-kottayam"))
    }

    @Test fun updatesWhenTheFileOrLayersChange() {
        val k = catalog.district("kl-kottayam")!!
        val all = setOf(MapLayer.MAP, MapLayer.SATELLITE, MapLayer.LAND_COVER)
        assertEquals(false, MapQueue.needsUpdate(k, null, all))
        assertEquals(false, MapQueue.needsUpdate(k, InstalledDistrict("x", emptyList(), setOf(MapLayer.MAP)), all)) // no pictures published
        assertEquals(true, MapQueue.needsUpdate(k, InstalledDistrict("old", emptyList(), all), all))
        val withSat = district("kl-kottayam", "Kottayam", "KL", 9.3, 76.3, 10.0, 77.0, sat = 4)
        assertEquals(true, MapQueue.needsUpdate(withSat, InstalledDistrict("x", emptyList(), setOf(MapLayer.MAP)), all))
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

    @Test fun highGroundInMetresJoinsGroundInDecimetres() {
        val step = 0.01
        val low = DemGrid(9.62, 76.50, step, 3, 3, ShortArray(9) { 31000 }) // 3100 m, decimetres
        val high = DemGrid(9.60, 76.50, step, 3, 3, ShortArray(9) { 5200 }, unitM = 1f) // 5200 m, metres (D85)
        assertEquals(5200f, Ground.heightM(high, 9.59, 76.51)!!, 1e-3f)
        val g = MapMerge.merge(
            listOf(
                pack(9.6, 76.5, listOf(doubleArrayOf(9.61, 76.51), doubleArrayOf(9.62, 76.52)), doubleArrayOf(9.61, 76.51), low),
                pack(9.5, 76.5, listOf(doubleArrayOf(9.55, 76.51), doubleArrayOf(9.56, 76.52)), doubleArrayOf(9.55, 76.51), high),
            ),
            "two",
        ).ground!!
        assertEquals(1f, g.unitM, 0f)
        assertEquals(3100f, Ground.heightM(g, 9.62, 76.51)!!, 1e-3f)
        assertEquals(5200f, Ground.heightM(g, 9.58, 76.51)!!, 1e-3f)
    }
}
