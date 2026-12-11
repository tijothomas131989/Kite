package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleHealthTest {
    @Test
    fun knownCodes() {
        val c = FaultCodes.explain("p0420")!!
        assertEquals("P0420", c.code)
        assertEquals("Engine and gearbox", c.area)
        assertTrue(c.generic)
        assertEquals(Severity.WATCH, c.severity)
        assertTrue(c.meaning!!.contains("Catalytic"))
        assertEquals(Severity.STOP, FaultCodes.explain("P0217")!!.severity)
        assertEquals("Cylinder 3 is misfiring.", FaultCodes.explain("P0303")!!.meaning)
    }

    @Test
    fun unknownCodesStillGetTheirSystem() {
        val m = FaultCodes.explain("P1234")!!
        assertFalse(m.generic)
        assertNull(m.meaning)
        assertEquals("Fuel and air metering", m.system)
        assertEquals(Severity.INFO, m.severity)
        val u = FaultCodes.explain("U0155")!!
        assertEquals("Network between the car's computers", u.area)
        assertEquals(Severity.SOON, u.severity)
        assertTrue(FaultCodes.explain("P2096")!!.generic)
        assertEquals("Gearbox", FaultCodes.explain("P0899")!!.system)
        assertNull(FaultCodes.explain("X1234"))
        assertNull(FaultCodes.explain("P04"))
    }

    @Test
    fun readinessSparkEngine() {
        // Made-up PID 01 answer: MIL off, 0 codes; continuous: misfire, fuel, parts available and complete;
        // spark engine; catalyst, evap, O2 sensor, O2 heater available; evap not complete.
        val m = Readiness.decode(0x00, 0x07, 0x65, 0x04)
        assertEquals(listOf("Misfire", "Fuel system", "Engine parts", "Catalyst", "Fuel vapour", "Oxygen sensor", "Oxygen sensor heater"), m.map { it.name })
        assertEquals(listOf("Fuel vapour"), m.filterNot { it.complete }.map { it.name })
    }

    @Test
    fun readinessDiesel() {
        // Compression ignition (bit 3 of B); particulate filter available and incomplete.
        val m = Readiness.decode(0x00, 0x0F, 0x40, 0x40)
        assertEquals(Monitor("Particulate filter", false), m.last())
    }

    @Test
    fun verdict() {
        val watch = listOf(FaultCodes.explain("P0420")!!)
        val stop = listOf(FaultCodes.explain("P0217")!!)
        assertEquals(Verdict.UNKNOWN, HealthVerdict.compute(false, null, emptyList(), false, false))
        assertEquals(Verdict.OK, HealthVerdict.compute(true, false, emptyList(), false, false))
        assertEquals(Verdict.WATCH, HealthVerdict.compute(true, false, watch, false, false))
        assertEquals(Verdict.FIX_SOON, HealthVerdict.compute(true, true, watch, false, false))
        assertEquals(Verdict.FIX_SOON, HealthVerdict.compute(true, false, emptyList(), false, true))
        assertEquals(Verdict.STOP, HealthVerdict.compute(true, false, stop, false, false))
        assertEquals(Verdict.STOP, HealthVerdict.compute(true, false, emptyList(), true, false))
    }

    @Test
    fun shareTextHasNoVinAndSaysGuidanceOnly() {
        val t = HealthVerdict.shareText("Wagon R 2014", Verdict.WATCH, listOf(FaultCodes.explain("P0420")!!), Readiness.decode(0, 7, 0x65, 0x04), listOf("Coolant" to "88 °C"))
        assertTrue(t.contains("P0420"))
        assertTrue(t.contains("6 of 7 self-tests complete"))
        assertTrue(t.contains("Guidance only"))
        assertFalse(t.contains("VIN"))
    }
}
