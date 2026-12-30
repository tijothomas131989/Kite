package app.kite.probe.domain

import app.kite.probe.domain.usecase.BuildOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildOrderTest {
    @Test fun startsWhereTheViewerWatches() {
        val o = BuildOrder(180f)
        assertEquals(30, o.next(-1f, 30.2f, 0f, 180f))
        assertEquals("playing: a little ahead", 32, o.next(-1f, 30.2f, 2f, 180f))
    }

    @Test fun goesOnWhereItIsNearTheViewer() {
        val o = BuildOrder(180f)
        o.markBuilt(30)
        assertEquals(31, o.next(31.01f, 30.5f, 2f, 180f))
    }

    @Test fun jumpsWhenTheViewerWentElsewhere() {
        val o = BuildOrder(180f)
        o.markBuilt(30)
        assertEquals(120, o.next(31.01f, 120f, 0f, 180f))
    }

    @Test fun waitsForTheReading() {
        val o = BuildOrder(180f)
        assertEquals(10, o.next(-1f, 10f, 0f, 12f))
        o.markBuilt(10); o.markBuilt(11)
        assertEquals("nothing ahead is read, so the read part behind the viewer", 0, o.next(12f, 10f, 0f, 12f))
        for (i in 0 until 12) o.markBuilt(i)
        assertEquals(-1, o.next(12f, 10f, 0f, 12.1f))
        assertEquals(12, o.next(12f, 10f, 0f, 13f))
    }

    @Test fun fillsTheRestAfterTheWindowAndEnds() {
        val o = BuildOrder(100.5f)
        assertEquals(101, o.spans)
        for (i in 0..80) o.markBuilt(i)
        assertEquals(81, o.next(-1f, 10f, 0f, 100.5f))
        o.markFrom(81)
        assertTrue(o.done)
        assertEquals(-1, o.next(-1f, 10f, 0f, 100.5f))
    }
}
