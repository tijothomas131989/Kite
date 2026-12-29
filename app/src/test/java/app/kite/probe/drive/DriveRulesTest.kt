package app.kite.probe.drive

import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveRulesTest {
    @Test
    fun recordingsGoToKiteRecordingsDate() {
        assertEquals(listOf("Kite", "Recordings", "2026-12-29"), RecordingNames.folders(LocalDate.of(2026, 12, 29)))
        assertEquals("140512-360.mp4", RecordingNames.video(LocalTime.of(14, 5, 12), "360"))
        assertEquals("090000-gps.csv", RecordingNames.data(LocalTime.of(9, 0), "gps.csv"))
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
    fun carModeStartsRecordingUnlessStoppedByHand() {
        assertTrue(RecordingPolicy.autoStart(carMode = true, cameraAllowed = true, stoppedByUser = false, recording = false))
        assertTrue(!RecordingPolicy.autoStart(carMode = false, cameraAllowed = true, stoppedByUser = false, recording = false))
        assertTrue(!RecordingPolicy.autoStart(carMode = true, cameraAllowed = false, stoppedByUser = false, recording = false))
        assertTrue(!RecordingPolicy.autoStart(carMode = true, cameraAllowed = true, stoppedByUser = true, recording = false))
        assertTrue(!RecordingPolicy.autoStart(carMode = true, cameraAllowed = true, stoppedByUser = false, recording = true))
    }

    @Test
    fun theOldestFilesGoFirstAndTheCurrentDriveStays() {
        val files = listOf(
            StoredFile("2026-12-29", "150000-360.mp4", 60),
            StoredFile("2026-12-29", "150100-360.mp4", 60),
            StoredFile("2026-12-29", "090000-360.mp4", 60),
            StoredFile("2026-12-27", "200000-360.mp4", 60),
            StoredFile("2026-12-27", "200000-gps.csv", 1),
            StoredFile("2026-12-27", "holiday.mp4", 500),
            StoredFile("Photos", "000000-360.mp4", 500),
        )
        val gone = LoopRules.toDelete(files, freeBytes = 0, wantedBytes = 100, today = "2026-12-29", driveStart = "150000")
        assertEquals(listOf("200000-360.mp4", "200000-gps.csv", "090000-360.mp4"), gone.map { it.name })
        assertTrue(LoopRules.toDelete(files, freeBytes = 200, wantedBytes = 100, today = "2026-12-29", driveStart = "150000").isEmpty())
    }

    @Test
    fun rowsLeaveUnknownValuesEmpty() {
        assertEquals("t,12.5000000,42.1000000,31.0,,4.5,9", TripRows.gps("t", 12.5, 42.1, 31.0, null, 4.5, 9))
        assertEquals("t,40,2100,,,13.80", TripRows.obd("t", 40.0, 2100.0, null, null, 13.8))
    }

    @Test
    fun summaryLineSaysWhatHappened() {
        val line = RecordSummary(
            size = "1280x720", seconds = 600, frames = 18_000, gaps = 0, longestGapMs = 40, pieces = 10,
            bytes = 600_000_000, lost = 1, lostSeconds = 30, hottest = 1, where = "the pendrive", ended = "Time was up.",
        ).line()
        assertEquals(
            "1280x720, 10 min 0 s, 30.0 frames/s, 0 gap(s), longest pause 40 ms, 10 file(s), 600 MB on the pendrive, " +
                "camera taken 1 time(s) for 30 s, heat level 1. Time was up.",
            line,
        )
    }
}
