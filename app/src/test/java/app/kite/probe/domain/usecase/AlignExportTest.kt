package app.kite.probe.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignExportTest {
    @Test
    fun theFileHoldsEveryDotAndReadsBack() {
        val moved = ManualAlign.initial().let { it.withQuad(2, ManualAlign.move(it.quads[2], 0, -0.123f, 0.045f)) }
        val text = AlignExport.text(moved, "0.4.7 (12) on a \"test\" unit", "2026-12-31 14:05")
        assertTrue(text, "\"app\": \"0.4.7 (12) on a \\\"test\\\" unit\"" in text)
        assertTrue(text, "\"picture\": \"CORRECTED\"" in text)
        // Three sets (start, corrected, fisheye) of four cameras, each line four usable dots.
        val lines = Regex("\"(front|rear|left|right)\": \"([^\"]+)\"").findAll(text).map { it.groupValues[2] }.toList()
        assertEquals(12, lines.size)
        assertEquals(ManualAlign.DEFAULTS[2], ManualAlign.decode(lines[2]))
        assertEquals(ManualAlign.encode(moved.corrected[2]), lines[6])
        assertEquals(ManualAlign.encode(moved.fisheye[2]), lines[10])
        assertEquals(text.count { it == '{' }, text.count { it == '}' })
    }

    @Test
    fun theFileHoldsTheAddedDots() {
        val pins = listOf(app.kite.probe.domain.model.AlignPin(0.5f, 3f, 0f, 320f, 210f))
        val text = AlignExport.text(ManualAlign.initial().withPins(1, pins), "test", "now")
        assertTrue(text, "\"format\": 2" in text)
        val added = text.substringAfter("\"correctedAdded\"").substringBefore("}")
        assertTrue(text, "\"rear\": \"${ManualAlign.encodePins(pins)}\"" in added)
        assertTrue(text, "\"front\": \"\"" in added)
    }
}
