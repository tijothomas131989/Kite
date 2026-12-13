package app.kite.probe.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class TripTest {

    @Test
    fun fuelFromMaf() {
        // 10 g/s of air at 14.7:1 is 0.680 g/s of petrol = 3.29 L/h.
        assertEquals(3.287, FuelMath.litresPerHourFromMaf(10.0, "petrol")!!, 0.01)
        assertNull(FuelMath.litresPerHourFromMaf(10.0, "cng"))
    }

    @Test
    fun speedDensity() {
        // 1.2 L engine at 3000 rpm, 60 kPa, 30 °C, VE 0.85:
        // 60 x 1.2 x 0.85 / (8.314 x 303.15) = 0.0243 mol per cycle, 25 cycles/s, 28.97 g/mol = 17.6 g/s.
        assertEquals(17.6, FuelMath.mafFromMap(60.0, 30.0, 3000.0, 1.2, 0.85), 0.05)
    }

    @Test
    fun economyAndRange() {
        assertEquals(20.0, FuelMath.instantKmPerLitre(60.0, 3.0)!!, 0.001)
        assertNull(FuelMath.instantKmPerLitre(0.0, 0.8))
        assertNull(FuelMath.instantKmPerLitre(null, 3.0))
        assertEquals(17.5, FuelMath.litresLeft(50.0, 35.0)!!, 0.001)
        assertEquals(262.5, FuelMath.rangeKm(50.0, 35.0, 15.0)!!, 0.001)
        assertNull(FuelMath.rangeKm(null, 35.0, 15.0))
    }

    @Test
    fun tripIntegratesAndSkipsGaps() {
        val t = TripComputer()
        val s = 1_000_000_000L
        // 60 km/h and 3 L/h for 60 s, one sample a second: 1 km, 0.05 L.
        for (i in 0..60) t.update(i * s, 60.0, 3.0, engineRunning = true)
        assertEquals(1.0, t.distanceKm, 1e-9)
        assertEquals(0.05, t.fuelUsedLitres, 1e-9)
        assertEquals(20.0, t.averageKmPerLitre()!!, 1e-6)
        assertEquals(60.0, t.movingSeconds, 1e-9)
        // A 30 s gap (link dropped) adds nothing.
        t.update(91 * s, 60.0, 3.0, engineRunning = true)
        assertEquals(1.0, t.distanceKm, 1e-9)
        // Idling.
        t.update(92 * s, 0.0, 0.8, engineRunning = true)
        t.update(93 * s, 0.0, 0.8, engineRunning = true)
        assertEquals(1.0, t.idleSeconds, 1e-9)
        assertEquals(60.0, t.maxSpeedKmh, 1e-9)
        t.reset()
        assertEquals(0.0, t.distanceKm, 0.0)
        assertNull(t.averageKmPerLitre())
    }

    @Test
    fun oilService() {
        val today = LocalDate.of(2026, 12, 10)
        val p = CarProfile(
            odometerKm = 40_000.0, odometerSetAtAppKm = 100.0, appDistanceKm = 600.0,
            lastOilChangeKm = 31_000.0, lastOilChangeDate = "2026-06-10",
            oilIntervalKm = 10_000.0, oilIntervalMonths = 12,
        )
        val odo = Service.odometerNow(p, null)!!
        assertEquals(40_500.0, odo, 1e-9)
        val oil = Service.oil(p, odo, today)
        assertEquals(500.0, oil.dueInKm!!, 1e-9)
        assertEquals(182L, oil.dueInDays)
        assertEquals(ServiceState.OK, oil.state)
        assertEquals(ServiceState.SOON, Service.oil(p, 40_700.0, today).state)
        assertEquals(ServiceState.OVERDUE, Service.oil(p, 41_200.0, today).state)
        assertEquals(ServiceState.OVERDUE, Service.oil(p.copy(lastOilChangeDate = "2025-11-01"), odo, today).state)
        assertEquals(ServiceState.UNKNOWN, Service.oil(CarProfile(), null, today).state)
        // The car's own odometer wins.
        assertEquals(41_000.0, Service.odometerNow(p, 41_000.0)!!, 1e-9)
    }

    @Test
    fun warnings() {
        assertEquals(Level.HIGH, Warnings.coolant(110.0))
        assertEquals(Level.LOW, Warnings.coolant(45.0))
        assertEquals(Level.NORMAL, Warnings.coolant(90.0))
        assertEquals(Level.LOW, Warnings.voltage(12.6, engineRunning = true))
        assertEquals(Level.NORMAL, Warnings.voltage(12.6, engineRunning = false))
        assertEquals(Level.HIGH, Warnings.voltage(15.2, engineRunning = true))
        assertEquals(Level.LOW, Warnings.fuel(8.0))
        assertEquals(Level.UNKNOWN, Warnings.oilTemp(null))
    }
}
