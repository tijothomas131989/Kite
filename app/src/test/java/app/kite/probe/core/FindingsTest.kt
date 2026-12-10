package app.kite.probe.core

import app.kite.probe.report.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FindingsTest {

    @Test
    fun nothingTriedIsNotRun() {
        assertEquals(Status.NOT_RUN, Findings().status)
    }

    @Test
    fun allReadingsPresentIsOk() {
        val f = Findings()
        assertEquals(4, f.read("RAM") { 4 })
        f.remark("Chip name from /proc/cpuinfo")
        assertEquals(Status.OK, f.status)
        assertEquals("Chip name from /proc/cpuinfo", f.notes)
    }

    @Test
    fun nullAndExceptionAreMissesWithReasons() {
        val f = Findings()
        f.read("RAM") { 4 }
        assertNull(f.read<Int>("Battery") { null })
        assertNull(f.read<Int>("Thermal") { throw IllegalStateException("boom") })
        assertEquals(Status.PARTIAL, f.status)
        assertTrue(f.notes.contains("Battery: not provided by this device"))
        assertTrue(f.notes.contains("Thermal: failed (IllegalStateException: boom)"))
    }

    @Test
    fun allMissedIsFailed() {
        val f = Findings()
        f.read<Int>("A") { null }
        f.skipped("B", "needs Android 10 or newer")
        assertEquals(Status.FAILED, f.status)
        assertEquals("A: not provided by this device\nB: needs Android 10 or newer", f.notes)
    }

    @Test
    fun missingApiErrorIsCaught() {
        val f = Findings()
        assertNull(f.read<Int>("New API") { throw NoSuchMethodError("x") })
        assertEquals(Status.FAILED, f.status)
    }
}
