package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.ViewBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewBudgetTest {
    @Test fun pausedOrWellAheadEveryViewIsUsed() {
        val b = ViewBudget()
        b.record(1200f)
        assertEquals(DepthViews.ALL.size, b.count(playing = false, aheadS = 0f, speedKmh = 20f, keyM = 1f))
        assertEquals(DepthViews.ALL.size, b.count(playing = true, aheadS = 15f, speedKmh = 20f, keyM = 1f))
    }

    @Test fun playingOnlyWhatFitsBeforeTheNextMoment() {
        val b = ViewBudget()
        b.record(1000f)
        // 3 m at 10.8 km/h (3 m/s) is one second: one view fits, but never fewer than four (D106).
        assertEquals(ViewBudget.MIN_VIEWS, b.count(playing = true, aheadS = 0f, speedKmh = 10.8f, keyM = 3f))
        // A little ahead (the builder works ahead of the viewer) is no reason to do them all (D106).
        assertEquals(ViewBudget.MIN_VIEWS, b.count(playing = true, aheadS = 5f, speedKmh = 10.8f, keyM = 3f))
        // Creeping at 1 m/s, 6 s to the next moment: six views.
        assertEquals(6, b.count(playing = true, aheadS = 0f, speedKmh = 3.6f, keyM = 6f))
        // A fast device keeps them all.
        val fast = ViewBudget(); fast.record(50f)
        assertEquals(DepthViews.ALL.size, fast.count(playing = true, aheadS = 0f, speedKmh = 18f, keyM = 3f))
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
