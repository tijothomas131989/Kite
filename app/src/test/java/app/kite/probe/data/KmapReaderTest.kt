package app.kite.probe.data

import app.kite.probe.data.map.KmapReader
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.PlaceKind
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.usecase.Ground
import app.kite.probe.domain.usecase.LocalProjection
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads app/src/test/resources/maps/tiny.kmap, written by `tools/map/build_pack.py --tiny`. */
class KmapReaderTest {
    private fun tiny(): MapPack = javaClass.getResourceAsStream("/maps/tiny.kmap")!!.use { KmapReader.read(it) }

    @Test fun readsEveryLayerOfTheTestFile() {
        val m = tiny()
        assertEquals("Tiny", m.name)
        assertTrue(m.sources.contains("OpenStreetMap"))
        assertEquals(9.51, m.lat0, 1e-9)
        assertEquals(76.51, m.lon0, 1e-9)
        assertEquals(2, m.roads.count)
        assertEquals(RoadClass.PRIMARY, m.roads.cls[0].toInt())
        assertEquals(1, m.roads.flags[0].toInt() and 1) // one-way
        assertEquals(2, m.roads.flags[1].toInt() and 2) // bridge
        assertEquals(0, m.roads.widthDm[0])
        assertEquals(45, m.roads.widthDm[1])
        assertEquals(50, m.roads.maxSpeed[0].toInt())
        assertEquals("MC Road", m.names[m.roads.name[0]])
        assertEquals(3, m.roads.points(0))
        assertEquals(1, m.buildings.count)
        assertEquals(3, m.buildings.levels[0].toInt())
        assertEquals(5, m.buildings.points(0))
        assertEquals("Kulam", m.names[m.areas.name[0]])
        assertEquals("Meenachil", m.names[m.waterways.name[0]])
        assertEquals(1, m.places.count)
        assertEquals(PlaceKind.FUEL, PlaceKind.of(m.places.kind[0]))
        assertEquals("Fuel ★", m.names[m.places.name[0]])
    }

    @Test fun pointsLandWhereTheProjectionPutsThem() {
        val m = tiny()
        val p = LocalProjection(m.lat0, m.lon0)
        // First point of MC Road: 9.501, 76.501. Stored to 0.1 m.
        assertEquals(p.x(76.501), m.roads.xy[0], 0.06f)
        assertEquals(p.y(9.501), m.roads.xy[1], 0.06f)
        assertEquals(p.x(76.515), m.places.x[0], 0.06f)
        assertTrue(m.contains(9.51, 76.51))
    }

    @Test fun groundHeightFromTheGrid() {
        val g = tiny().ground!!
        assertEquals(3, g.rows)
        assertEquals(0f, Ground.heightM(g, 9.52, 76.50)!!, 0.001f) // north-west corner
        assertEquals(80f, Ground.heightM(g, 9.50, 76.52)!!, 0.001f) // south-east corner
        assertEquals(40f, Ground.heightM(g, 9.51, 76.51)!!, 0.001f) // middle
        assertEquals(5f, Ground.heightM(g, 9.52, 76.505)!!, 0.001f) // half way along the top row
        assertEquals(null, Ground.heightM(g, 9.60, 76.51))
    }

    /** tiny-high.kmap: the same grid at 5000–5080 m, stored in whole metres (section 7, D85). */
    @Test fun highGroundInMetres() {
        val g = javaClass.getResourceAsStream("/maps/tiny-high.kmap")!!.use { KmapReader.read(it) }.ground!!
        assertEquals(1f, g.unitM, 0f)
        assertEquals(5000f, Ground.heightM(g, 9.52, 76.50)!!, 0.001f)
        assertEquals(5080f, Ground.heightM(g, 9.50, 76.52)!!, 0.001f)
        assertEquals(5040f, Ground.heightM(g, 9.51, 76.51)!!, 0.001f)
    }

    @Test(expected = IOException::class)
    fun refusesOtherFiles() {
        val bytes = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write("NOPE".toByteArray()) } }.toByteArray()
        KmapReader.read(ByteArrayInputStream(bytes))
    }
}
