package app.kite.probe.trip

import app.kite.probe.report.CrossCheckApp
import app.kite.probe.report.CrossCheckCar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossCheckMathTest {

    @Test
    fun speedRpmFuelCoolant() {
        val notes = CrossCheckMath.notes(
            CrossCheckApp(speedObd = 58.0, speedGps = 57.4, rpm = 1726.0, coolantC = 88.0, fuelPercent = 62.0),
            CrossCheckCar(speed = 60.0, rpm = 1800.0, coolantPosition = "middle", fuelBars = 5, fuelBarsTotal = 8),
        ).lines()
        assertEquals("Speed OBD 58 vs car 60 (-2 km/h, -3 %)", notes[0])
        assertEquals("Speed GPS 57 vs car 60 (-3 km/h, -4 %)", notes[1])
        assertEquals("RPM 1726 vs car 1800 (-74 rpm)", notes[2])
        assertEquals("Fuel app 62 % vs car 5 of 8 bars (about 63 %)", notes[3])
        assertEquals("Coolant app 88 °C, car needle middle", notes[4])
    }

    @Test
    fun missingReadingsSaySo() {
        val notes = CrossCheckMath.notes(
            CrossCheckApp(null, null, null, 95.0, null),
            CrossCheckCar(speed = 0.0, rpm = 800.0, coolantPosition = "cold", fuelBars = 3, fuelBarsTotal = 8),
        )
        assertTrue(notes.contains("Speed: the app had no reading"))
        assertTrue(notes.contains("RPM: the app had no reading"))
        assertTrue(notes.contains("Fuel: the car does not report its level over OBD"))
        assertTrue(notes.contains("does not match: the engine is warm"))
    }

    @Test
    fun standingStillHasNoPercent() {
        val notes = CrossCheckMath.notes(CrossCheckApp(0.0, null, 800.0, null, null), CrossCheckCar(0.0, null, null, null))
        assertEquals("Speed OBD 0 vs car 0 (same)", notes)
    }
}
