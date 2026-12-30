package app.kite.probe.domain

import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.domain.usecase.MapLevels.Zoom
import app.kite.probe.domain.usecase.TileGrid
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapLevelsTest {
    @Test fun zoomFollowsScaleAndTileCount() {
        assertEquals(Zoom.WORLD, MapLevels.zoom(0.0001f, 3))
        assertEquals(Zoom.OVERVIEW, MapLevels.zoom(0.01f, 31))
        assertEquals(Zoom.DETAIL, MapLevels.zoom(0.2f, 4))
        // Close in but too many tiles on a big screen: overview, then patches.
        assertEquals(Zoom.OVERVIEW, MapLevels.zoom(0.2f, 13))
        assertEquals(Zoom.WORLD, MapLevels.zoom(0.01f, 500))
    }

    @Test fun visibleTilesNearestTheMiddleFirst() {
        // Kottayam and Ernakulam side by side: one set of tiles, each once.
        val have = setOf("n095e0765", "n096e0765", "n097e0763", "n100e0762", "n090e0770")
        val v = MapLevels.visible(have, 9.5, 76.3, 9.8, 76.7)
        assertEquals(listOf("n096e0765", "n095e0765", "n097e0763"), v)
        // A box far bigger than the list walks the list instead of the grid.
        assertEquals(5, MapLevels.visible(have, -80.0, -170.0, 80.0, 170.0).size)
        assertTrue(MapLevels.visible(have, 20.0, 70.0, 21.0, 71.0).isEmpty())
        // A tile only touched at its edge is not in view.
        assertEquals(listOf("n095e0765"), MapLevels.visible(have, 9.5, 76.5, 9.6, 76.6))
    }

    @Test fun boundsAndFrame() {
        val tiles = listOf("n095e0765", "n097e0763")
        assertArrayEquals(doubleArrayOf(9.5, 76.3, 9.8, 76.6), MapLevels.bounds(tiles)!!, 1e-9)
        assertArrayEquals(doubleArrayOf(9.65, 76.45), MapLevels.frame(tiles, 1.0, 2.0, 3.0, 4.0), 1e-9)
        assertArrayEquals(doubleArrayOf(9.59, 76.52), MapLevels.frame(emptyList(), 9.5912, 76.5234, 3.0, 4.0), 1e-9)
        assertArrayEquals(doubleArrayOf(9.0, 77.0), MapLevels.frame(emptyList(), null, null, 9.4, 76.6), 1e-9)
        assertArrayEquals(doubleArrayOf(22.0, 79.0), MapLevels.frame(emptyList(), null, null, null, null), 1e-9)
    }

    @Test fun affinePlacesNeighbourTilesWithoutASeam() {
        // A point on the shared edge of two tiles lands on the same spot from either tile.
        val frame = LocalProjection(9.65, 76.45)
        val a = TileGrid.centre("n095e0765")!!.let { LocalProjection(it[0], it[1]) }
        val b = TileGrid.centre("n095e0766")!!.let { LocalProjection(it[0], it[1]) }
        val lat = 9.537; val lon = 76.6
        for (p in listOf(a, b)) {
            val m = MapLevels.affine(p.lat0, p.lon0, frame.lat0, frame.lon0)
            assertEquals(frame.x(lon), p.x(lon) * m[0] + m[1], 0.05f)
            assertEquals(frame.y(lat), p.y(lat) + m[2], 0.05f)
        }
    }

    @Test fun overviewKeepsMainRoadsAndRivers() {
        val p = worldTestPack()
        val o = MapLevels.overview(p, minAreaM = 100f)
        assertEquals(0, o.buildings.count)
        assertEquals(0, o.places.count)
        assertTrue(o.roads.count in 1..p.roads.count)
        for (i in 0 until o.roads.count) assertTrue(o.roads.cls[i] <= 4)
        assertEquals(o.roads.starts[o.roads.count] * 2, o.roads.xy.size)
        assertEquals(p.areas.count, o.areas.count)
    }
}
