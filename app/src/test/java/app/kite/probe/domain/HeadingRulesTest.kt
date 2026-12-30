package app.kite.probe.domain

import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import app.kite.probe.domain.usecase.HeadingRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadingRulesTest {
    @Test fun movingUsesGpsBearing() {
        assertEquals(Heading(42f, HeadingSource.GPS), HeadingRules.pick(42f, 30f, 50f, 100f, null, null))
    }

    @Test fun movingWithoutBearingUsesTheTrack() {
        assertEquals(Heading(50f, HeadingSource.TRACK), HeadingRules.pick(null, 30f, 50f, 100f, null, null))
    }

    @Test fun parkedUsesCompassThenLastKnown() {
        assertEquals(HeadingSource.COMPASS, HeadingRules.pick(42f, 1f, 50f, 100f, null, null)?.source)
        val last = Heading(270f, HeadingSource.GPS)
        assertEquals(Heading(270f, HeadingSource.LAST), HeadingRules.pick(42f, 1f, null, null, last, 60))
        assertNull(HeadingRules.pick(42f, 1f, null, null, last, 601))
        assertNull(HeadingRules.pick(null, null, null, null, null, null))
    }

    @Test fun bearingsBetweenPoints() {
        assertEquals(0f, HeadingRules.bearing(10.0, 76.0, 10.01, 76.0), 0.1f)
        assertEquals(90f, HeadingRules.bearing(10.0, 76.0, 10.0, 76.01), 0.1f)
        assertEquals(180f, HeadingRules.bearing(10.01, 76.0, 10.0, 76.0), 0.1f)
        assertEquals(270f, HeadingRules.bearing(10.0, 76.01, 10.0, 76.0), 0.1f)
    }

    @Test fun namesAndWords() {
        assertEquals("N", HeadingRules.name16(355f))
        assertEquals("NNE", HeadingRules.name16(22f))
        assertEquals("SW", HeadingRules.name16(225f))
        assertEquals("WNW", HeadingRules.name16(295f))
        assertEquals("north-east", HeadingRules.words(40f))
        assertEquals("south", HeadingRules.words(185f))
    }

    @Test fun smoothingGoesTheShortWayRound() {
        assertEquals(355f, HeadingRules.smooth(350f, 10f, 0.25f), 0.01f)
        assertEquals(15f, HeadingRules.smooth(10f, 30f, 0.25f), 0.01f)
        assertEquals(359f, HeadingRules.norm(-1f), 0.0f)
    }
}
