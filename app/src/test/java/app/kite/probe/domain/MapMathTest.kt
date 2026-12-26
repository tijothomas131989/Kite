package app.kite.probe.domain

import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Shapes
import app.kite.probe.domain.usecase.Along
import app.kite.probe.domain.usecase.BuildingHeight
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.RoadStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapMathTest {
    @Test fun projectionIsMetresAndGoesBothWays() {
        val p = LocalProjection(9.59, 76.52)
        assertEquals(0f, p.x(76.52), 1e-3f)
        assertEquals(1000f, p.y(9.59 + 1 / 111.195), 0.5f) // a degree of latitude is about 111.2 km
        assertEquals(1000f, p.x(76.52 + 1 / (111.195 * Math.cos(Math.toRadians(9.59)))), 0.5f)
        assertEquals(9.60, p.lat(p.y(9.60)), 1e-7)
        assertEquals(76.55, p.lon(p.x(76.55)), 1e-7)
    }

    @Test fun mappedRoadWidthWinsOverTheEstimate() {
        assertEquals(4.5f, RoadStyle.widthM(RoadClass.PRIMARY, 45), 0f)
        assertFalse(RoadStyle.isEstimate(45))
        assertEquals(9f, RoadStyle.widthM(RoadClass.PRIMARY, 0), 0f)
        assertTrue(RoadStyle.isEstimate(0))
        assertTrue(RoadStyle.visible(RoadClass.PRIMARY, 0.01f))
        assertFalse(RoadStyle.visible(RoadClass.PATH, 0.1f))
    }

    @Test fun buildingHeightSaysWhereItCameFrom() {
        assertEquals(12.5f, BuildingHeight.heightM(125, 3)!!, 0f)
        assertEquals(BuildingHeight.Source.MAPPED, BuildingHeight.source(125, 3))
        assertEquals(9.6f, BuildingHeight.heightM(0, 3)!!, 1e-4f)
        assertEquals(BuildingHeight.Source.FROM_FLOORS, BuildingHeight.source(0, 3))
        assertNull(BuildingHeight.heightM(0, 0))
    }

    @Test fun walkingAlongALine() {
        // An L: 100 m north, then 50 m east.
        val s = Shapes(1, intArrayOf(0, 3), floatArrayOf(0f, 0f, 0f, 100f, 50f, 100f))
        assertEquals(150f, Along.lengthM(s, 0), 1e-3f)
        val out = FloatArray(2)
        assertEquals(0f, Along.at(s, 0, 40f, out), 1e-3f)
        assertEquals(40f, out[1], 1e-3f)
        assertEquals(90f, Along.at(s, 0, 120f, out), 1e-3f)
        assertEquals(20f, out[0], 1e-3f)
        Along.at(s, 0, 999f, out) // past the end: stays at the end
        assertEquals(50f, out[0], 1e-3f)
        assertEquals(0, Along.longest(s, null, 9))
    }

    @Test fun demoRoadGoesThroughTheMiddle() {
        // Line 0: 3 km long, far from the centre. Line 1: 500 m through the centre.
        val s = Shapes(2, intArrayOf(0, 2, 4), floatArrayOf(5000f, 0f, 5000f, 3000f, -250f, 0f, 250f, 0f))
        assertEquals(0, Along.longest(s, null, 9))
        assertEquals(1, Along.longestNearCentre(s, null, 9, 600f))
        // No point that close to the centre: falls back to the longest line.
        assertEquals(0, Along.longestNearCentre(s, null, 9, 100f))
    }
}
