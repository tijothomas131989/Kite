package app.kite.probe.obd

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdGuardTest {

    @Test
    fun allowsReadOnlyCommands() {
        for (c in listOf("ATZ", "atz", "ATD", "ATE0", "ATS0", "ATH0", "ATH1", "ATSP0", "ATI", "AT@1", "ATRV", "ATDP", "ATDPN",
            "0100", "010C", "01 0D", "010C0D11", "010C0D110405", "03", "0902")) {
            assertTrue(c, ObdGuard.isAllowed(c))
        }
    }

    @Test
    fun refusesEverythingElse() {
        for (c in listOf("04", "0400", "07", "08", "0A", "02", "05", "06", "0904", "0900", "22F190", "2E", "3E00", "1003",
            "27", "31", "ATMA", "ATPP", "ATWS", "ATBRD", "ATSPA", "ATSH7E0", "010C0D1104051011", "01", "01X", "", "0102030")) {
            assertFalse(c, ObdGuard.isAllowed(c))
        }
    }

    @Test(expected = ObdRefusedException::class)
    fun sessionRefusesBeforeSending() {
        kotlinx.coroutines.runBlocking {
            val car = SimulatedCar(latencyMs = 0)
            ElmSession(car).send("04")
        }
    }
}
