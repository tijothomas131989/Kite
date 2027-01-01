package app.kite.probe.domain

import app.kite.probe.domain.model.MemorySample
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.usecase.DiagnosticsStats
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsStatsTest {
    private val now = Instant.parse("2026-12-31T12:00:00Z").toEpochMilli()
    private val day = 24 * 3600 * 1000L

    private val journal = listOf(
        "2026-12-30 09:00:00.000Z r1 +0.0s run: Run 1 started: 0.4.7 on Test unit, Android 10. Earlier run: NONE",
        "2026-12-30 09:00:30.000Z r1 +30.0s beat: DASHBOARD  on screen; memory free 1500 MB, app 200 MB; heat 0",
        "2026-12-30 09:10:00.000Z r1 +600.0s log: E/Camera(123): no frame",
        "2026-12-31 08:00:00.000Z r2 +0.0s run: Run 2 started: 0.4.7 on Test unit, Android 10. Earlier run: POWER_OFF",
        "2026-12-31 08:00:30.000Z r2 +30.0s beat: DASHBOARD bowl on screen; memory free 900 MB (LOW), app 450 MB; heat 2",
        "a torn line",
        "2026-12-31 08:02:00.000Z r3 +0.0s run: Run 3 started: 0.4.7 on Test unit, Android 10. Earlier run: CRASH",
        "2026-12-31 08:02:05.000Z r3 +5.0s memory: Android asks to free memory (level 15); memory free 700 MB, app 300 MB",
    )

    private val problems = listOf(
        Problem(3, ProblemKind.FREEZE, now - 3_600_000, "Screen frozen 4 s, on the Files page", "stack"),
        Problem(2, ProblemKind.CRASH, now - day, "Crash: IllegalStateException", "trace"),
        Problem(1, ProblemKind.CRASH, now - 30 * day, "old", "trace"),
    )

    @Test
    fun countsTheProblemsAndReadsTheJournal() {
        val s = DiagnosticsStats.summarize(problems, journal, 123_456, now, ZoneOffset.UTC)
        assertEquals(3, s.total)
        assertEquals(2, s.recent)
        assertEquals(listOf(2, 1, 0, 0), s.byKind)
        assertEquals(3, s.runs)
        assertEquals(600 + 30 + 5L, s.runSeconds)
        assertEquals(mapOf(RunEnd.CRASH to 1, RunEnd.POWER_OFF to 1), s.ends)
        assertEquals(listOf(1500, 900, 700), s.memory.map { it.freeMb })
        assertEquals(700, s.lowestFreeMb)
        assertEquals(450, s.peakAppMb)
        assertEquals(1, s.lowMemoryMoments)
        assertEquals(2, s.maxHeat)
        assertEquals(1, s.errorLines)
        assertEquals(DiagnosticsStats.DAYS, s.days.size)
        assertEquals(1, s.days.last().total)
        assertEquals(1, s.days[s.days.size - 2].total)
        // Older than the chart: counted in the total only.
        assertEquals(2, s.days.sumOf { it.total })
        assertEquals(Instant.parse("2026-12-30T09:00:00Z").toEpochMilli(), s.fromMs)
    }

    @Test
    fun anEmptyRecorderGivesEmptyNumbers() {
        val s = DiagnosticsStats.summarize(emptyList(), emptyList(), 0, now, ZoneOffset.UTC)
        assertEquals(0, s.total)
        assertEquals(0, s.runs)
        assertNull(s.lowestFreeMb)
        assertNull(s.maxHeat)
        assertTrue(s.memory.isEmpty())
    }

    @Test
    fun thinningKeepsTheDips() {
        val many = (0 until 1000).map { MemorySample(it.toLong(), if (it == 517) 10 else 800, 100, false) }
        val thin = DiagnosticsStats.thin(many, 120)
        assertEquals(120, thin.size)
        assertEquals(10, thin.minOf { it.freeMb })
    }

    @Test
    fun theTextHasTheNumbersAndNoPrivateThings() {
        val s = DiagnosticsStats.summarize(problems, journal, 123_456, now, ZoneOffset.UTC)
        val text = DiagnosticsStats.text(s, problems + Problem(4, ProblemKind.SYSTEM, now, "plate KL 05 AB 1234", ""), "0.4.7 on Test unit", ZoneOffset.UTC)
        assertTrue(text, "Problems: 3 (2 in the last 7 days)" in text)
        assertTrue(text, "Runs ended: Crashed 1, Switched off 1" in text)
        assertTrue(text, "<plate>" in text && "KL 05" !in text)
    }
}
