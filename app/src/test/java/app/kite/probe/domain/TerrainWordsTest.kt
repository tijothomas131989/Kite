package app.kite.probe.domain

import app.kite.probe.domain.usecase.TerrainWords
import org.junit.Assert.assertEquals
import org.junit.Test

class TerrainWordsTest {
    @Test
    fun grade() {
        assertEquals("flat", TerrainWords.grade(0.3f))
        assertEquals("flat", TerrainWords.grade(-0.49f))
        assertEquals("4.2% uphill", TerrainWords.grade(4.24f))
        assertEquals("3.0% downhill", TerrainWords.grade(-3f))
    }

    @Test
    fun slope() {
        assertEquals("flat ground", TerrainWords.slope(0.2f, 90f))
        assertEquals("6.5%, falls toward SW", TerrainWords.slope(6.5f, 225f))
        assertEquals("2.8%, falls toward NNW", TerrainWords.slope(2.848f, 341.3f))
    }
}
