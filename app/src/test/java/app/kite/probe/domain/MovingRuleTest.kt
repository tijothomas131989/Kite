package app.kite.probe.domain

import app.kite.probe.domain.model.KitePage
import app.kite.probe.domain.usecase.GpsDrive
import app.kite.probe.domain.usecase.MovingRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovingRuleTest {
    @Test fun parkedCarIsNotMoving() {
        assertFalse(MovingRule.isMoving(0.0, gpsDriving = false, demo = false))
        assertFalse(MovingRule.isMoving(null, gpsDriving = false, demo = false))
    }

    @Test fun carSpeedOrGpsDriveMeansMoving() {
        assertTrue(MovingRule.isMoving(12.0, gpsDriving = false, demo = false))
        assertTrue(MovingRule.isMoving(null, gpsDriving = true, demo = false))
    }

    @Test fun demoSpeedNeverLocksButRealGpsDoes() {
        assertFalse(MovingRule.isMoving(60.0, gpsDriving = false, demo = true))
        assertTrue(MovingRule.isMoving(60.0, gpsDriving = true, demo = true))
    }

    /** Looks once a second; [north] is metres from the start at second t. Returns the seconds GPS said "driving". */
    private fun drive(seconds: Int, speed: (Int) -> Double?, north: (Int) -> Double, accuracy: Float = 5f): List<Int> {
        val gps = GpsDrive()
        return (0 until seconds).filter { t -> gps.update(t * 1_000_000_000L, speed(t), 42.44 + north(t) / 111_320.0, 19.26, accuracy) }
    }

    @Test fun oneStrayReadingIsNotADrive() {
        assertEquals(emptyList<Int>(), drive(60, { if (it % 10 == 3) 9.0 else 0.0 }, { 0.0 }))
    }

    @Test fun noisySpeedThatGoesNowhereIsNotADrive() {
        assertEquals(emptyList<Int>(), drive(60, { 8.0 }, { if (it % 2 == 0) 0.0 else 12.0 }))
    }

    @Test fun aRoughPositionMustJumpFartherThanItIsUnsure() {
        assertEquals(emptyList<Int>(), drive(60, { 8.0 }, { if (it % 2 == 0) 0.0 else 70.0 }, accuracy = 40f))
    }

    @Test fun aRealDriveLocksAfterFiveSeconds() {
        assertEquals(5, drive(20, { 30.0 }, { it * 8.3 }).first())
    }

    @Test fun aCrawlLocksOnceItHasGoneSomewhere() {
        assertEquals(13, drive(30, { 7.0 }, { it * 2.0 }).first())
    }

    @Test fun aDriveEndsThreeSecondsAfterStopping() {
        val on = drive(30, { if (it < 10) 30.0 else if (it % 2 == 0) 0.0 else null }, { minOf(it, 10) * 8.3 })
        assertEquals((5..12).toList(), on)
    }

    @Test fun onlyFormPagesLockWhileMoving() {
        val locked = KitePage.entries.filter { MovingRule.locked(it, moving = true) }
        assertEquals(listOf(KitePage.HEALTH, KitePage.FILES, KitePage.SETTINGS, KitePage.EXPENSES), locked)
        assertTrue(KitePage.entries.none { MovingRule.locked(it, moving = false) })
    }

    @Test fun pagesInOrderAndOpenOnHome() {
        assertEquals(listOf("Map", "Home", "Car health", "Files", "Settings", "Expenses"), KitePage.entries.map { it.title })
        assertEquals(KitePage.HOME, KitePage.START)
    }

    @Test fun dpadPagesStopAtTheEnds() {
        assertEquals(KitePage.MAP, KitePage.HOME.beside(-1))
        assertEquals(KitePage.HEALTH, KitePage.HOME.beside(1))
        assertEquals(KitePage.FILES, KitePage.HEALTH.beside(1))
        assertEquals(null, KitePage.MAP.beside(-1))
        assertEquals(null, KitePage.EXPENSES.beside(1))
    }
}
