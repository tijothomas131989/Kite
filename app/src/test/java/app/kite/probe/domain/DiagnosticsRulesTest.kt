package app.kite.probe.domain

import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.model.RunState
import app.kite.probe.domain.usecase.DiagnosticsRules
import app.kite.probe.domain.usecase.FreezeDetector
import app.kite.probe.domain.usecase.Scrub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsRulesTest {
    private val running = RunState(run = 4, boot = 7, version = 11, foreground = true, screen = "DASHBOARD")

    @Test
    fun endingOfTheEarlierRun() {
        assertEquals(RunEnd.NONE, DiagnosticsRules.ending(null, 7, 11))
        assertEquals(RunEnd.CRASH, DiagnosticsRules.ending(running.copy(crashed = true), 8, 12))
        assertEquals(RunEnd.UNEXPECTED, DiagnosticsRules.ending(running, 7, 11))
        // The car was switched off: the unit has no battery, so it restarts.
        assertEquals(RunEnd.POWER_OFF, DiagnosticsRules.ending(running, 8, 11))
        assertEquals(RunEnd.UPDATED, DiagnosticsRules.ending(running, 7, 12))
        assertEquals(RunEnd.BACKGROUND, DiagnosticsRules.ending(running.copy(foreground = false), 7, 11))
        assertEquals(RunEnd.UNEXPECTED, DiagnosticsRules.ending(running.copy(foreground = false, recording = true), 7, 11))
    }

    @Test
    fun aViewThatClosedKiteIsNotOpenedAgain() {
        assertTrue(DiagnosticsRules.viewGuard(true, RunEnd.CRASH, 0).fallBack)
        assertTrue(DiagnosticsRules.viewGuard(true, RunEnd.UNEXPECTED, 0).fallBack)
        assertFalse(DiagnosticsRules.viewGuard(false, RunEnd.CRASH, 1).fallBack)
        assertFalse(DiagnosticsRules.viewGuard(true, RunEnd.UPDATED, 0).fallBack)
        // Power lost once while a view was starting: may be the key turned off.
        val once = DiagnosticsRules.viewGuard(true, RunEnd.POWER_OFF, 0)
        assertFalse(once.fallBack)
        assertEquals(1, once.strikes)
        assertTrue(DiagnosticsRules.viewGuard(true, RunEnd.POWER_OFF, once.strikes).fallBack)
    }

    @Test
    fun placeInWords() {
        assertEquals("opening the Bowl view", DiagnosticsRules.place("DASHBOARD", "BOWL", setOf("view:BOWL")))
        assertEquals("showing the Map view", DiagnosticsRules.place("DASHBOARD", "MAP", emptySet()))
        assertEquals("on the Car Check page", DiagnosticsRules.place("CAR_CHECK", "CAR", emptySet()))
        assertEquals("while starting", DiagnosticsRules.place("", "", emptySet()))
    }

    @Test
    fun oldestExpireFirst() {
        assertEquals(listOf(1L, 2L), DiagnosticsRules.expired(listOf(4, 2, 1, 3), 2))
        assertEquals(emptyList<Long>(), DiagnosticsRules.expired(listOf(1), 2))
    }

    @Test
    fun freezeIsReportedOnceThenItsLength() {
        val d = FreezeDetector()
        assertNull(d.tick(false, 1000))
        assertNull(d.tick(false, 1000))
        assertEquals(FreezeDetector.Event.Started(3000), d.tick(false, 1000))
        repeat(4) { assertNull(d.tick(false, 1000)) }
        assertEquals(FreezeDetector.Event.Ongoing(8000), d.tick(false, 1000))
        assertEquals(FreezeDetector.Event.Ended(8000), d.tick(true, 1000))
        assertNull(d.tick(true, 1000))
    }

    @Test
    fun aPausedAppIsNotAFreeze() {
        // Android stopped the whole app for a minute: one long slice must not count as one.
        val d = FreezeDetector()
        assertNull(d.tick(false, 60_000))
        assertNull(d.tick(true, 1000))
    }

    @Test
    fun privateThingsStayOut() {
        assertEquals("VIN <vin> read", Scrub.line("VIN MA3EWDE1S00123456 read"))
        assertEquals("plate <plate>", Scrub.line("plate KL 05 AB 1234"))
        assertEquals("at <place>", Scrub.line("at 9.59157, 76.52224"))
        assertEquals("to <email>", Scrub.line("to someone@example.com"))
        assertEquals("Bond state xx:xx:xx:xx:EE:FF", Scrub.line("Bond state AA:BB:CC:DD:EE:FF"))
        // Ordinary numbers and names of classes stay.
        val plain = "Frame 33 ms at 100 % pixels; Memory: 1234 MB free; RealityThread slow to stop"
        assertEquals(plain, Scrub.line(plain))
    }
}
