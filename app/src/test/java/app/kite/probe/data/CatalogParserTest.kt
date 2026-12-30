package app.kite.probe.data

import app.kite.probe.data.map.CatalogParser
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogParserTest {
    private val sha = "a".repeat(64)
    private val url = "https://github.com/tijothomas131989/Kite/releases/download/maps-kl"

    /** The shape tools/map/build_india.py writes (format 2, D69). */
    private val sample = """
        {"format": 2, "built": "2026-12-18T12:00Z", "osm": "2026-12-18T10:53:00Z",
         "credits": ["Map data © OpenStreetMap contributors"], "licence": "ODbL", "future": {"x": 1},
         "states": [
           {"code": "KL", "name": "Kerala", "built": "x", "osm": "y", "sat": true, "districts": [
             {"id": "kl-kottayam", "name": "Kottayam", "s": 9.3, "w": 76.3, "n": 10.0, "e": 77.0, "tiles": 40,
              "url": "$url/kl-kottayam.zip", "file": "kl-kottayam.zip", "bytes": 5000000, "sha256": "$sha", "sat": 12},
             {"id": "kl-alappuzha", "name": "Alappuzha", "s": 9.0, "w": 76.2, "n": 9.9, "e": 76.6, "tiles": 20,
              "url": "$url/kl-alappuzha.zip", "file": "kl-alappuzha.zip", "bytes": 3000000, "sha256": "$sha"},
             {"id": "../evil", "name": "Evil", "s": 9, "w": 76, "n": 10, "e": 77, "tiles": 1,
              "url": "$url/../evil.zip", "file": "../evil.zip", "bytes": 1, "sha256": "$sha"},
             {"id": "kl-elsewhere", "name": "Elsewhere", "s": 9, "w": 76, "n": 10, "e": 77, "tiles": 1,
              "url": "http://example.com/kl-elsewhere.zip", "file": "kl-elsewhere.zip", "bytes": 1, "sha256": "$sha"}
           ]},
           {"code": "XX", "name": "Nothing valid", "districts": []}
         ]}
    """.trimIndent()

    @Test fun readsStatesAndDistricts() {
        val c = CatalogParser.parse(sample)
        assertEquals("2026-12-18T10:53:00Z", c.osm)
        assertEquals(1, c.states.size) // the state with no valid district is dropped
        val st = c.states[0]
        assertEquals(listOf("Alappuzha", "Kottayam"), st.districts.map { it.name }) // sorted by name
        val k = c.district("kl-kottayam")!!
        assertEquals("KL", k.stateCode)
        assertEquals(12, k.satTiles)
        assertEquals(40, k.tiles)
        assertEquals(8_000_000L, st.bytes)
        assertTrue(k.inBox(9.59, 76.52))
    }

    @Test fun refusesUnsafeNamesAndOtherHosts() {
        val c = CatalogParser.parse(sample)
        assertEquals(setOf("kl-kottayam", "kl-alappuzha"), c.districts.map { it.id }.toSet())
    }

    @Test fun oldFormatReadsAsEmpty() {
        val c = CatalogParser.parse("""{"format": 1, "areas": [], "tiles": {}}""")
        assertEquals(1, c.format)
        assertTrue(c.states.isEmpty())
    }

    @Test fun refusesNewerFormatsAndJunk() {
        assertThrows(IOException::class.java) { CatalogParser.parse("""{"format": 3}""") }
        assertThrows(IOException::class.java) { CatalogParser.parse("<html>not json</html>") }
    }
}
