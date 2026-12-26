package app.kite.probe.domain

import app.kite.probe.domain.model.KitePage
import app.kite.probe.domain.usecase.MovingRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovingRuleTest {
    @Test fun parkedCarIsNotMoving() {
        assertFalse(MovingRule.isMoving(0.0, 2.0, demo = false)) // GPS wanders a little when parked
        assertFalse(MovingRule.isMoving(null, null, demo = false))
    }

    @Test fun carSpeedOrGpsSpeedMeansMoving() {
        assertTrue(MovingRule.isMoving(12.0, null, demo = false))
        assertTrue(MovingRule.isMoving(null, 30.0, demo = false))
    }

    @Test fun demoSpeedNeverLocksButRealGpsDoes() {
        assertFalse(MovingRule.isMoving(60.0, null, demo = true))
        assertTrue(MovingRule.isMoving(60.0, 40.0, demo = true))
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
