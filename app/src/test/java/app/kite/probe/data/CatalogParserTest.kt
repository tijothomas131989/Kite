package app.kite.probe.data

import app.kite.probe.data.map.CatalogParser
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CatalogParserTest {
    private val sha = "a".repeat(64)

    /** The shape tools/map/build_tiles.py writes. */
    private val sample = """
        {"format": 1, "built": "2026-12-17T12:00Z", "osm": "2026-12-17T10:53:00Z",
         "credits": ["Map data © OpenStreetMap contributors"], "licence": "ODbL", "future": {"x": 1},
         "areas": [
           {"id": "kottayam-district", "name": "Kottayam district", "note": "Pala, Vaikom", "tiles": ["n095e0765", "n096e0765"], "bytes": 3},
           {"id": "empty", "name": "Nothing valid", "tiles": ["bad"]}
         ],
         "tiles": {
           "n095e0765": {"s": 9.5, "w": 76.5, "n": 9.6, "e": 76.6, "map": {"file": "n095e0765.kmap", "bytes": 1000, "sha256": "$sha"}, "roads": 5,
             "sat": {"file": "n095e0765.sat.webp", "bytes": 140, "sha256": "$sha"}, "landcover": {"file": "n095e0765.klc", "bytes": 70, "sha256": "$sha"}},
           "n096e0765": {"s": 9.6, "w": 76.5, "n": 9.7, "e": 76.6, "map": {"file": "n096e0765.kmap", "bytes": 2500, "sha256": "$sha"},
             "sat": {"file": "evil.webp", "bytes": 140, "sha256": "$sha"}},
           "bad": {"s": 0, "w": 0, "n": 0, "e": 0, "map": {"file": "../../evil", "bytes": 1, "sha256": "$sha"}},
           "n097e0765": {"s": 9.7, "w": 76.5, "n": 9.8, "e": 76.6, "map": {"file": "other.kmap", "bytes": 1, "sha256": "$sha"}}
         }}
    """.trimIndent()

    @Test fun readsAreasAndTiles() {
        val c = CatalogParser.parse(sample)
        assertEquals("2026-12-17T10:53:00Z", c.osm)
        assertEquals(1, c.areas.size) // the area with no valid tiles is dropped
        val a = c.areas[0]
        assertEquals("Kottayam district", a.name)
        assertEquals(3500L, a.bytes) // summed from the tiles, not trusted from the file
        assertEquals(listOf("n095e0765", "n096e0765"), a.tiles)
        assertEquals(9.6, c.tiles.getValue("n095e0765").north, 0.0)
    }

    @Test fun refusesFileNamesThatAreNotTheTileName() {
        val c = CatalogParser.parse(sample)
        assertEquals(setOf("n095e0765", "n096e0765"), c.tiles.keys)
        assertEquals(null, c.tiles.getValue("n096e0765").satellite) // wrong name: layer dropped, tile kept
    }

    @Test fun readsTheExtraLayers() {
        val t = CatalogParser.parse(sample).tiles.getValue("n095e0765")
        assertEquals("n095e0765.sat.webp", t.satellite!!.file)
        assertEquals(70L, t.landCover!!.bytes)
    }

    @Test fun refusesNewerFormatsAndJunk() {
        assertThrows(IOException::class.java) { CatalogParser.parse("""{"format": 2}""") }
        assertThrows(IOException::class.java) { CatalogParser.parse("<html>not json</html>") }
    }
}
