package app.kite.probe.domain

import app.kite.probe.domain.usecase.KeyPicker
import app.kite.probe.domain.usecase.RoadTables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldKeysTest {
    @Test fun keysEveryMetreOrTurn() {
        val k = KeyPicker(1f, 10f)
        assertTrue(k.take(0f, 0f, 0f))
        assertFalse(k.take(0f, 0.5f, 0f))
        assertTrue(k.take(0f, 1.0f, 0f))
        assertFalse(k.take(0f, 1.2f, 5f))
        assertTrue(k.take(0f, 1.2f, 11f))
    }

    @Test fun standingStillAddsNothing() {
        val k = KeyPicker()
        assertTrue(k.take(5f, 5f, 90f))
        repeat(100) { assertFalse(k.take(5f, 5f, 90f)) }
    }

    @Test fun headingWrapsAround() {
        val k = KeyPicker(1f, 10f)
        assertTrue(k.take(0f, 0f, 355f))
        assertFalse(k.take(0f, 0f, 3f)) // 8° across north
        assertTrue(k.take(0f, 0f, 7f))
    }

    @Test fun everyCameraHasRoadInSomeView() {
        val t = RoadTables()
        assertEquals(12, t.count.size)
        for (c in 0 until 4) assertTrue("camera $c", (0 until 3).any { t.count[c * 3 + it] > 500 })
    }
}
