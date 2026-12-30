package app.kite.probe.domain

import app.kite.probe.domain.usecase.PlateCheck
import app.kite.probe.domain.usecase.Plates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatesTest {
    private fun ok(text: String) = Plates.check(text) as? PlateCheck.State ?: error("not a state plate: ${Plates.check(text)}")

    @Test
    fun statePlates() {
        val p = ok("kl-5 ab.1234")
        assertEquals("KL 05 AB 1234", p.text)
        assertEquals("KL", p.state)
        assertEquals(5, p.rto)
        assertEquals("KL 07 C 0042", ok("KL07C42").text)
        assertEquals("KL 33 1234", ok("KL 33 1234").text)
        assertEquals("DL 03 CAB 1234", ok("DL3CAB1234").text)
        assertEquals("TS", ok("TG 09 AB 1234").state)
    }

    @Test
    fun oldCodes() {
        val p = ok("OR 02 AB 1234")
        assertEquals("OD", p.state)
        assertTrue(p.oldCode)
        assertEquals("UK", ok("UA 07 A 1").state)
    }

    @Test
    fun bharatSeries() {
        val p = Plates.check("22 BH 1234 AA") as PlateCheck.Bharat
        assertEquals(2022, p.year)
        assertEquals("22 BH 1234 AA", p.text)
        assertTrue(Plates.check("22BH1234AI") is PlateCheck.Problem)
        assertTrue(Plates.check("22 BH 12 AA") is PlateCheck.Problem)
    }

    @Test
    fun problems() {
        for (bad in listOf("", "XX 01 AB 1234", "KL 00 AB 1234", "KL 05 AB 0000", "KL 05 ABCD 1234", "KL 05 AB 12345", "KL 05 AO 1234", "1234")) {
            assertTrue(bad, Plates.check(bad) is PlateCheck.Problem)
        }
    }
}
