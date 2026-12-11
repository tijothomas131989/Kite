package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageTest {
    @Test
    fun rateGateCutsOneHundredTwentyTwoHertzToUnderTwenty() {
        // Field report: events every 8.2 ms. A 50 ms gate keeps 1 in 7 (about 17 Hz).
        val gate = RateGate(50_000_000L)
        var kept = 0
        var t = 1_000_000_000L
        repeat(1220) { // 10 s at 122 Hz
            if (gate.accept(t)) kept++
            t += 8_200_000L
        }
        assertTrue("kept $kept", kept in 160..200)
    }

    @Test
    fun rateGateFirstEventAndClockGoingBack() {
        val gate = RateGate(50_000_000L)
        assertTrue(gate.accept(0L))
        assertFalse(gate.accept(10_000_000L))
        assertTrue(gate.accept(50_000_000L))
        // A timestamp from before the last kept one (sensor reset) is let through, not stuck.
        assertTrue(gate.accept(1_000L))
    }

    @Test
    fun retentionDeletesOldestButNeverCurrent() {
        val mb = 1_048_576L
        val runs = listOf("20261201-100000" to 300 * mb, "20261205-100000" to 200 * mb, "20261210-100000" to 100 * mb)
        assertEquals(listOf("20261201-100000"), Retention.runsToDelete(runs, current = "20261210-100000"))
        assertEquals(emptyList<String>(), Retention.runsToDelete(runs.take(2), current = "20261205-100000", budget = 600 * mb))
        // The current run alone is over budget: everything else goes, the current run stays.
        val big = listOf("20261201-100000" to 10 * mb, "20261210-100000" to 900 * mb)
        assertEquals(listOf("20261201-100000"), Retention.runsToDelete(big, current = "20261210-100000"))
        // Order of the input does not matter.
        assertEquals(listOf("20261201-100000"), Retention.runsToDelete(runs.reversed(), current = "20261210-100000"))
    }

    @Test
    fun newestRuns() {
        val names = listOf("20261210-1", "20261201-1", "20261205-1", "20261209-1")
        assertEquals(listOf("20261205-1", "20261209-1", "20261210-1"), Retention.newest(names, 3))
        assertEquals(listOf("20261210-1"), Retention.newest(listOf("20261210-1"), 3))
    }

    @Test
    fun gpsSpeedIgnoresParkedNoise() {
        assertEquals(null, GpsSpeed.trusted(null, null))
        assertEquals(0f, GpsSpeed.trusted(2.5f, null))
        assertEquals(0f, GpsSpeed.trusted(9f, 5f)) // the parked phone: 9 km/h, uncertainty 5 km/h
        assertEquals(9f, GpsSpeed.trusted(9f, null))
        assertEquals(60f, GpsSpeed.trusted(60f, 2f))
    }

    @Test
    fun obdRawLogPolicy() {
        assertTrue(ObdLogPolicy.logRaw(1_000, plainAnswer = true, counter = 7))
        assertTrue(ObdLogPolicy.logRaw(200_000, plainAnswer = false, counter = 7))
        assertFalse(ObdLogPolicy.logRaw(200_000, plainAnswer = true, counter = 7))
        assertTrue(ObdLogPolicy.logRaw(200_000, plainAnswer = true, counter = 40))
        val kept = (0L until 1000L).count { ObdLogPolicy.logRaw(200_000, true, it) }
        assertEquals(50, kept)
    }
}
