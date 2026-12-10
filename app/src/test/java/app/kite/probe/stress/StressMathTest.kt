package app.kite.probe.stress

import app.kite.probe.report.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StressMathTest {
    @Test
    fun stopsWhenHotOrFull() {
        assertNull(StressMath.stopReason(2, 0.8f, 42f, 5_000))
        assertTrue(StressMath.stopReason(3, null, null, null)!!.contains("severe"))
        assertTrue(StressMath.stopReason(null, 1.0f, null, null)!!.contains("headroom"))
        assertNull(StressMath.stopReason(null, Float.NaN, null, null))
        assertTrue(StressMath.stopReason(null, null, 50.5f, null)!!.contains("battery"))
        assertTrue(StressMath.stopReason(null, null, null, 499)!!.contains("storage"))
    }

    @Test
    fun droppedFrames() {
        // 30 fps for 10 s = 300 expected; 290 arrived and 2 failed.
        assertEquals(12L, StressMath.droppedFrames(30, 10.0, 290, 2))
        // More frames than expected never gives a negative count.
        assertEquals(0L, StressMath.droppedFrames(30, 10.0, 305, 0))
    }

    @Test
    fun writeSpeedSkipsWarmup() {
        // Cumulative bytes once a second: slow start, then 2 MB/s, one slow second of 1 MB.
        val b = longArrayOf(0, 100_000, 1_000_000, 3_000_000, 5_000_000, 6_000_000, 8_000_000)
        val (avg, min) = StressMath.writeSpeed(b, b.size)!!
        assertEquals((8_000_000 - 1_000_000) / 1e6 / 4, avg, 1e-9)
        assertEquals(1.0, min, 1e-9)
        assertNull(StressMath.writeSpeed(b, 3))
    }

    @Test
    fun status() {
        assertEquals(Status.OK, StressMath.status(2, 2, false))
        assertEquals(Status.PARTIAL, StressMath.status(2, 1, false))
        assertEquals(Status.PARTIAL, StressMath.status(2, 2, true))
        assertEquals(Status.FAILED, StressMath.status(2, 0, false))
        assertEquals(Status.FAILED, StressMath.status(0, 0, false))
    }

    @Test
    fun cpuPercent() {
        assertEquals(25f, StressMath.cpuPercent(1_000, 1_000, 4), 1e-6f)
        assertEquals(0f, StressMath.cpuPercent(10, 0, 4), 1e-6f)
    }

    @Test
    fun bytesNeeded() {
        // 4 cameras for 10 minutes at 1.1 MB/s each, times 2 for headroom: 5.28 GB.
        assertEquals(5_280_000_000L, StressMath.bytesNeeded(4, 600))
        assertEquals(0L, StressMath.bytesNeeded(0, 600))
    }
}
