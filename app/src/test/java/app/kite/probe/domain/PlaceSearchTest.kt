package app.kite.probe.domain

import app.kite.probe.domain.model.PlaceKind
import app.kite.probe.domain.usecase.PlaceSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaceSearchTest {
    @Test
    fun findsARoadByPartOfItsName() {
        val s = PlaceSearch("mc ro", null, 9.59, 76.52)
        s.add(worldTestPack())
        s.add(worldTestPack())
        assertEquals(listOf("MC Road"), s.results().map { it.name })
        assertEquals("Road", s.results().first().kind)
    }

    @Test
    fun oneLetterSearchesNothing() {
        val s = PlaceSearch("m", null, 9.59, 76.52)
        assertFalse(s.usable)
        s.add(worldTestPack())
        assertEquals(0, s.results().size)
    }

    @Test
    fun aCategoryNeedsNoWords() {
        val s = PlaceSearch("", PlaceKind.FUEL, 9.59, 76.52)
        s.add(worldTestPack())
        assertEquals(0, s.results().size)
    }
}
