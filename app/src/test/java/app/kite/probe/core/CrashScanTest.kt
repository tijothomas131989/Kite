package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashScanTest {
    @Test fun fieldReport1CrashInAnOlderRunStillReachesTheZip() {
        val runs = mapOf(
            "20261216-220801" to listOf("app.log", "crash-20261216-220801.txt", "gps.csv"),
            "20261216-221159" to listOf("app.log", "gps.csv"),
            "20261216-221335" to listOf("app.log", "stability.txt", "previous-logcat.txt"),
        )
        val extra = CrashScan.extraForExport(runs, included = setOf("20261216-221159", "20261216-221335"))
        assertEquals(listOf("20261216-220801" to "crash-20261216-220801.txt"), extra)
        assertEquals("logs/crashes/20261216-220801-crash-20261216-220801.txt", CrashScan.zipPath(extra[0].first, extra[0].second))
    }

    @Test fun crashFileNames() {
        assertTrue(CrashScan.isCrashFile("crash-20261216-220801.txt"))
        assertTrue(CrashScan.isCrashFile("stability.txt"))
        assertFalse(CrashScan.isCrashFile("app.log"))
        assertFalse(CrashScan.isCrashFile("crash.csv"))
    }

    @Test fun logcatKeepsEarlierRunsAndFindsCrashSigns() {
        val lines = listOf(
            "--------- beginning of main",
            "12-16 22:08:00.100  4321  4321 I Kite/camera: 2 opening",
            "12-16 22:08:01.123  4321  4350 F libc    : Fatal signal 11 (SIGSEGV), code 1, fault addr 0x0 in tid 4350 (kite-cam-2)",
            "12-16 22:08:01.200  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main",
            "12-16 22:10:00.000  5555  5555 I Kite/app: Started Version 0.1.1",
            "12-16 22:10:00.500  5555  5555 E AndroidRuntime: FATAL EXCEPTION in this run is not an earlier run",
        )
        val f = CrashScan.scanLogcat(lines, myPid = 5555)
        assertEquals(3, f.earlierLines.size)
        assertEquals(setOf(4321), f.earlierPids)
        assertEquals(2, f.signs.size)
        assertTrue(f.signs[0].contains("SIGSEGV"))
    }

    @Test fun logcatKeepsOnlyTheNewestLines() {
        val lines = (1..50).map { "12-16 22:08:00.%03d  100  100 I Kite/x: line $it".format(it) }
        val f = CrashScan.scanLogcat(lines, myPid = 1, keep = 10)
        assertEquals(10, f.earlierLines.size)
        assertTrue(f.earlierLines.last().endsWith("line 50"))
    }

    @Test fun exitReasons() {
        assertTrue(CrashScan.isBadExit(5))
        assertTrue(CrashScan.isBadExit(3))
        assertFalse(CrashScan.isBadExit(10))
        assertEquals("crash (native)", CrashScan.exitReasonName(5))
    }
}
