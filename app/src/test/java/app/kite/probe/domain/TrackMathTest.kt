package app.kite.probe.domain

import app.kite.probe.domain.usecase.TrackBuffer
import app.kite.probe.domain.usecase.TrackMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMathTest {
    @Test fun distanceOfOneThousandthDegreeLatitude() {
        assertEquals(111.2, TrackMath.distanceM(9.966, 76.283, 9.967, 76.283), 0.2)
    }

    @Test fun bufferSkipsTinyStepsAndDropsOldest() {
        val t = TrackBuffer(3)
        assertTrue(t.add(10.0, 76.0, 5.0))
        assertFalse(t.add(10.00001, 76.0, 5.0)) // about 1 m: skipped
        t.add(10.001, 76.0, 5.0)
        t.add(10.002, 76.0, 5.0)
        t.add(10.003, 76.0, 5.0)
        assertEquals(3, t.size)
        assertEquals(10.001, t.lat(0), 1e-9)
        assertEquals(10.003, t.lat(2), 1e-9)
        t.clear()
        assertEquals(0, t.size)
    }

    @Test fun projectionFitsTheBoxNorthUp() {
        val t = TrackBuffer(10)
        t.add(10.000, 76.000)
        t.add(10.009, 76.000) // about 1 km north
        val out = FloatArray(20)
        val v = TrackMath.project(t, out, 400f, 400f, 20f)!!
        // North is up: the second point is higher (smaller y).
        assertTrue(out[3] < out[1])
        assertEquals(20f, out[3], 1f)
        assertEquals(380f, out[1], 1f)
        assertEquals(1000.0, v.metersAcross, 5.0)
        assertNull(TrackMath.project(TrackBuffer(2), out, 100f, 100f, 0f))
    }

    @Test fun gridStepsAreRound() {
        assertEquals(50.0, TrackMath.gridStepM(200.0), 0.0)
        assertEquals(200.0, TrackMath.gridStepM(1000.0), 0.0)
        assertEquals(2000.0, TrackMath.gridStepM(8000.0), 0.0)
    }

    @Test fun coordinatesRoundedUnlessPrecise() {
        assertEquals("9.967, 76.283", TrackMath.coordText(9.96671, 76.28333, precise = false))
        assertEquals("9.96671, 76.28333", TrackMath.coordText(9.96671, 76.28333, precise = true))
    }

    @Test fun compassNames() {
        assertEquals("N", TrackMath.compassName(359f))
        assertEquals("E", TrackMath.compassName(90f))
        assertEquals("SW", TrackMath.compassName(225f))
    }

    @Test fun demoLoopIsAClosedCityLoop() {
        val t = TrackBuffer(120)
        TrackMath.demoLoop(t)
        assertEquals(120, t.size)
        val span = TrackMath.spanM(t)
        assertTrue("span $span", span in 600.0..1200.0)
    }
}
