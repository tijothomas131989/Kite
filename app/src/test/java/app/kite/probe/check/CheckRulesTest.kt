package app.kite.probe.check

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckRulesTest {
    @Test
    fun recordingsGoToKiteRecordingsDate() {
        assertEquals(listOf("Kite", "Recordings", "2026-12-29"), RecordingNames.folders("2026-12-29"))
        assertEquals("140512-360.mp4", RecordingNames.video("140512", "360"))
    }

    @Test
    fun gapsAreCountedAndALostCameraIsNotAGap() {
        val g = FrameGaps()
        val ms = 1_000_000L
        for (t in listOf(1000L, 1033L, 1066L, 1500L, 1533L)) g.add(t * ms)
        assertEquals(5, g.frames)
        assertEquals(1, g.gaps)
        assertEquals(434 * ms, g.longestNs)
        g.breakHere()
        g.add(90_000 * ms)
        assertEquals(1, g.gaps)
        assertEquals(6, g.frames)
    }

    @Test
    fun powerVerdictTellsRestartSleepAndAwakeApart() {
        val before = PowerCheck.Mark(bootCount = 4, sleptMs = 1_000, wallMs = 100_000)
        assertEquals("The unit restarted (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(5, 0, 160_000)))
        assertEquals("The unit slept 50 s and woke (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(4, 51_000, 160_000)))
        assertEquals("The unit stayed awake (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(4, 2_000, 160_000)))
    }

    @Test
    fun recordingLineLeavesOutTheTimeWithoutTheCamera() {
        val line = RecordResult(
            size = "1280x720", seconds = 600, frames = 14_250, gaps = 2, longestGapMs = 310, pieces = 10,
            bytes = 600L * 1_048_576, lost = 1, lostSeconds = 30, hottest = 1, where = "the pendrive", ended = "Time was up.",
        ).line()
        assertTrue(line, line.startsWith("1280x720, 600 s on the pendrive: 25.0 frames a second, 2 gaps (longest 310 ms)"))
        assertTrue(line, "63 MB a minute" in line)
        assertTrue(line, "camera taken 1 times (30 s)" in line)
    }

    @Test
    fun summaryAsksAllNineQuestions() {
        val text = CheckSummary.text(mapOf("voice" to "Heard: yes\nEngine: x"), "build abc")
        assertEquals(9, CheckSummary.QUESTIONS.size)
        for ((_, q) in CheckSummary.QUESTIONS) assertTrue(q, q in text)
        assertTrue(text, "   Heard: yes\n   Engine: x" in text)
        assertEquals(8, Regex("   not done").findAll(text).count())
    }
}
