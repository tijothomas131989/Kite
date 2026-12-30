package app.kite.probe.domain

import app.kite.probe.domain.usecase.AskAi
import app.kite.probe.domain.usecase.CarAsk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskAiTest {
    @Test
    fun promptHasTheCarAndNothingPersonal() {
        val p = AskAi.carPrompt(CarAsk("Maruti Suzuki", "Swift", "VXi", "2024", "petrol"))
        assertTrue(p.contains("Maruti Suzuki Swift VXi (2024), petrol"))
        assertTrue(p.contains("\"tank_litres\""))
        assertFalse(p.contains("KL "))
    }

    @Test
    fun readsAFencedAnswer() {
        val answer = """
            Here are the specs:
            ```json
            {"fuel": "Petrol", "tank_litres": 37, "engine_litres": 1.197, "redline_rpm": 6000,
             "arai_km_per_litre": "24.8", "oil_change_km": 10,000, "oil_change_months": 12, "source": "brochure"}
            ```
            Let me know if you need more.
        """.trimIndent()
        val r = AskAi.read(answer)
        assertEquals("petrol", r.specs.fuel)
        assertEquals(37.0, r.specs.tankLitres!!, 0.0)
        assertEquals(1.197, r.specs.engineLitres!!, 1e-9)
        assertEquals(6000, r.specs.redlineRpm)
        assertEquals(24.8, r.specs.kmPerLitre!!, 1e-9)
        assertEquals(12, r.specs.oilIntervalMonths)
        assertEquals(7, r.specs.filled.size)
    }

    @Test
    fun skipsOutOfRangeAndNulls() {
        val r = AskAi.read("""{"fuel": "hydrogen", "tank_litres": 370, "engine_litres": null, "engine_cc": 1197, "redline_rpm": "about 6000"}""")
        assertNull(r.specs.fuel)
        assertNull(r.specs.tankLitres)
        assertEquals(1.197, r.specs.engineLitres!!, 1e-9)
        assertNull(r.specs.redlineRpm)
        assertEquals(3, r.notes.size)
        assertTrue(r.notes.any { it.startsWith("Tank: 370") })
    }

    @Test
    fun noJson() {
        val r = AskAi.read("Sorry, I don't know that car.")
        assertTrue(r.specs.filled.isEmpty())
        assertTrue(r.notes.single().startsWith("No JSON"))
        assertTrue(AskAi.read("{ broken { \"tank_litres\": 40 }").specs.filled.isNotEmpty())
    }
}
