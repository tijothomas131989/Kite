package app.kite.probe.obd

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdPollerTest {

    @Test
    fun startUpAgainstTheSimulatedCar() = runBlocking {
        val sent = ArrayList<String>()
        val car = SimulatedCar(latencyMs = 0, checkEngineOn = true)
        val poller = ObdPoller(ElmSession(car) { sent += it.command })
        val info = poller.start()

        assertEquals("ELM327 v2.3", info.elmVersion)
        assertEquals(14.1, info.adapterVoltage!!, 0.001)
        assertEquals("A6", info.protocolNumber)
        assertTrue(info.isCan)
        assertEquals(car.supported, info.supported)
        assertEquals("1KITE000000000001", info.vin)
        assertEquals(listOf("P0133", "P0420"), info.faultCodes)
        // ATDP only after the first Mode 01 request.
        assertTrue(sent.indexOf("ATDP") > sent.indexOf("0100"))
        // Every command that went out passed the guard.
        assertTrue(sent.all { ObdGuard.isAllowed(it) })
        assertTrue(info.notes.any { it.contains("Fuel level") }.not())
    }

    @Test
    fun pollingFillsValuesAndStats() = runBlocking {
        val car = SimulatedCar(latencyMs = 0)
        val poller = ObdPoller(ElmSession(car))
        poller.start()
        repeat(8) { poller.cycle() }
        assertNotNull(poller.fresh(0x0C))
        assertNotNull(poller.fresh(0x0D))
        assertTrue(poller.answers[0x0C] >= 8)
        assertNotNull(poller.rttMedianMs(0x0C))
        // A PID the car does not support is never asked for.
        assertEquals(0, poller.answers[0x5C] + poller.noData[0x5C])
        assertFalse(poller.checkEngineOn ?: false)
    }

    @Test
    fun multiPidRequests() = runBlocking {
        val car = SimulatedCar(latencyMs = 0)
        val poller = ObdPoller(ElmSession(car))
        poller.start()
        poller.useMultiPid = true
        repeat(4) { poller.cycle() }
        assertEquals(true, poller.multiPidResult)
        assertNotNull(poller.fresh(0x11))
    }
}
