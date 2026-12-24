package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.ViewBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewBudgetTest {
    @Test fun aheadOrPausedEveryViewIsUsed() {
        val b = ViewBudget()
        b.record(1200f)
        assertEquals(DepthViews.ALL.size, b.count(behind = false, speedKmh = 20f, keyM = 1f))
    }

    @Test fun behindOnlyWhatFitsBeforeTheNextMoment() {
        val b = ViewBudget()
        b.record(1000f)
        // 3 m at 10.8 km/h (3 m/s) is one second: one view fits, but never fewer than two.
        assertEquals(ViewBudget.MIN_VIEWS, b.count(behind = true, speedKmh = 10.8f, keyM = 3f))
        // Creeping at 1 m/s past 3 m: three views.
        assertEquals(3, b.count(behind = true, speedKmh = 3.6f, keyM = 3f))
        // A fast device keeps them all.
        val fast = ViewBudget(); fast.record(50f)
        assertEquals(DepthViews.ALL.size, fast.count(behind = true, speedKmh = 18f, keyM = 3f))
    }

    @Test fun theSideCamerasStraightOutComeFirst() {
        val o = ViewBudget().order
        assertEquals(DepthViews.ALL.size, o.toSet().size)
        for (k in 0..1) {
            val v = DepthViews.ALL[o[k]]
            assertTrue(v.cam.name == "left" || v.cam.name == "right")
            assertEquals(0f, v.yawDeg)
        }
        assertEquals(setOf("front", "rear"), setOf(DepthViews.ALL[o[2]].cam.name, DepthViews.ALL[o[3]].cam.name))
    }
}
