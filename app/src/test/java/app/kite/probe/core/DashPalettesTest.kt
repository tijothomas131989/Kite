package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashPalettesTest {
    @Test
    fun tenDistinctThemes() {
        val all = DashPalettes.all
        assertEquals(10, all.size)
        assertEquals(10, all.map { it.id }.toSet().size)
        assertEquals(10, all.map { it.name }.toSet().size)
        // "Totally different": every gauge style is used, and no two themes share accent and background.
        assertEquals(GaugeStyle.entries.toSet(), all.map { it.gauge }.toSet())
        assertEquals(10, all.map { it.accent to it.background }.toSet().size)
    }

    @Test
    fun unknownIdFallsBackToDefault() {
        assertEquals("midnight", DashPalettes.byId("nope").id)
        assertEquals("amber", DashPalettes.byId("amber").id)
        assertEquals("midnight", DashPalettes.byId(null).id)
    }

    @Test
    fun textIsReadableOnEveryCard() {
        for (p in DashPalettes.all) {
            val main = DashPalettes.contrast(p.text, p.card)
            val small = DashPalettes.contrast(p.muted, p.card)
            assertTrue("${p.id} text $main", main >= 7.0)
            assertTrue("${p.id} muted $small", small >= 4.5)
            assertTrue("${p.id} text on background", DashPalettes.contrast(p.text, p.background) >= 7.0)
        }
    }

    @Test
    fun overAPictureEveryThemeReadsOnBlack() {
        // Home draws over the camera or the map with no panels behind: light on dark, in each theme's colours.
        for (p in DashPalettes.all) {
            val s = p.onScene
            assertTrue("${p.id} text", DashPalettes.contrast(s.text, 0xFF000000) >= 7.0)
            // Icons and big numbers: the 3:1 rule for graphics and large text.
            assertTrue("${p.id} accent ${DashPalettes.contrast(s.accent, 0xFF000000)}", DashPalettes.contrast(s.accent, 0xFF000000) >= 3.0)
            assertTrue("${p.id} warn", DashPalettes.contrast(s.warn, 0xFF000000) >= 3.0)
            assertEquals("${p.id} keeps its gauge", p.gauge, s.gauge)
        }
    }

    @Test
    fun contrastMath() {
        assertEquals(21.0, DashPalettes.contrast(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, DashPalettes.contrast(0xFF777777, 0xFF777777), 0.001)
    }
}
