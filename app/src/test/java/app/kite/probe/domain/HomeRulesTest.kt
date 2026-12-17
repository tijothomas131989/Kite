package app.kite.probe.domain

import app.kite.probe.domain.model.CarNow
import app.kite.probe.domain.model.HomeInputs
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.model.LampState
import app.kite.probe.domain.model.ObdLinkState
import app.kite.probe.domain.model.ServiceDue
import app.kite.probe.domain.usecase.CarLimits
import app.kite.probe.domain.usecase.HomeRules
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class HomeRulesTest {
    private fun inputs(car: CarNow?, overdue: Int = 0, soon: Int = 0, set: Int = 0, tempC: Double? = null) = HomeInputs(
        now = LocalDateTime.of(2026, 12, 17, 10, 42), car = car, obd = ObdLinkState.LIVE, demo = false,
        gpsOn = true, gpsFix = true, satellites = 9, bluetoothOn = true, deviceTempC = tempC,
        papersOverdue = overdue, papersSoon = soon, papersSet = set, redlineRpm = 6000, moving = false,
    )

    private fun state(i: HomeInputs, k: LampKind) = HomeRules.lamps(i).first { it.kind == k }.state

    @Test fun noCarMeansEveryLampUnknown() {
        val lamps = HomeRules.lamps(inputs(null))
        assertEquals(LampKind.entries.toList(), lamps.map { it.kind })
        assertEquals(setOf(LampState.UNKNOWN), lamps.map { it.state }.toSet())
        assertEquals(0, HomeRules.warningCount(lamps, null))
    }

    @Test fun healthyCarHasDarkLamps() {
        val car = CarNow(coolantC = 90.0, fuelPct = 60.0, voltage = 14.1, engineRunning = true, checkEngineOn = false, oil = ServiceDue.OK)
        val lamps = HomeRules.lamps(inputs(car, set = 2))
        assertEquals(setOf(LampState.OFF), lamps.map { it.state }.toSet())
    }

    @Test fun problemsLightTheRightLamps() {
        val car = CarNow(
            coolantC = 110.0, fuelPct = 8.0, voltage = 12.6, engineRunning = true,
            checkEngineOn = true, storedCodes = 2, oil = ServiceDue.OVERDUE,
        )
        val i = inputs(car, overdue = 1, soon = 1, set = 3, tempC = 52.0)
        val lamps = HomeRules.lamps(i)
        assertEquals(LampState.WARN, state(i, LampKind.MIL))
        assertEquals("2", lamps.first { it.kind == LampKind.MIL }.note)
        assertEquals(LampState.BAD, state(i, LampKind.BATTERY)) // 12.6 V with the engine running: not charging
        assertEquals(LampState.BAD, state(i, LampKind.HOT))
        assertEquals(LampState.WARN, state(i, LampKind.FUEL))
        assertEquals(LampState.BAD, state(i, LampKind.SERVICE))
        assertEquals(LampState.BAD, state(i, LampKind.PAPERS))
        assertEquals("2", lamps.first { it.kind == LampKind.PAPERS }.note)
        assertEquals(7, HomeRules.warningCount(lamps, 52.0)) // six lamps and a hot device
    }

    @Test fun restingBatteryLimitIsLower() {
        val i = inputs(CarNow(voltage = 12.4, engineRunning = false))
        assertEquals(LampState.OFF, state(i, LampKind.BATTERY))
    }

    @Test fun papersSoonIsAmber() {
        assertEquals(LampState.WARN, state(inputs(CarNow(), soon = 1, set = 1), LampKind.PAPERS))
    }

    @Test fun speedPrefersObdThenGps() {
        assertEquals(50.0 to "OBD", HomeRules.speed(CarNow(speedObd = 50.0, speedGps = 48.0)))
        assertEquals(48.0 to "GPS", HomeRules.speed(CarNow(speedGps = 48.0)))
        assertEquals(null to null, HomeRules.speed(null))
    }

    @Test fun revDialTop() {
        assertEquals(8000.0, HomeRules.rpmMax(6000), 0.0)
        assertEquals(9500.0, HomeRules.rpmMax(8500), 0.0)
    }

    @Test fun chargingInPlainWords() {
        assertEquals("Charging normally", CarLimits.charging(14.1, true))
        assertEquals("Not charging enough: have the alternator and belt checked", CarLimits.charging(12.6, true))
        assertEquals("Battery healthy (engine off)", CarLimits.charging(12.5, false))
        assertEquals(null, CarLimits.charging(null, true))
    }
}
