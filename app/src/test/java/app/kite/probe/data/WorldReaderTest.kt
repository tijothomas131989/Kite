package app.kite.probe.data

import app.kite.probe.data.map.WorldReader
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads the world outline built into the app (assets/maps/world.kwld, D91). */
class WorldReaderTest {
    private fun file(): File = listOf("src/main/assets/maps/world.kwld", "app/src/main/assets/maps/world.kwld").map(::File).first { it.isFile }

    @Test fun readsEveryCountryAtTwoLevels() {
        val w = file().inputStream().use { WorldReader.read(it) }
        assertEquals(2, w.levels.size)
        assertTrue(w.countries > 200)
        val india = w.levels.map { l -> l.first { it.name == "India" } }
        // Kerala (Kottayam) is inside India's box; the fine level has more points than the coarse one.
        for (c in india) assertTrue(c.box[0] < 76.5f && c.box[2] > 76.5f && c.box[1] < 9.6f && c.box[3] > 9.6f)
        assertTrue(india[1].rings.sumOf { it.size } > india[0].rings.sumOf { it.size })
        assertTrue(india[0].labelLat in 8f..36f)
        // Every ring closes on itself.
        for (r in india[1].rings) { assertEquals(r[0], r[r.size - 2], 1e-4f); assertEquals(r[1], r[r.size - 1], 1e-4f) }
    }
}
