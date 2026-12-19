package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarNow
import app.kite.probe.domain.model.HomeInputs
import app.kite.probe.domain.model.HomeLamp
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.model.LampState
import app.kite.probe.domain.model.ServiceDue

/** Plain limits for the gauges and lamps. The old trip.Warnings uses the same numbers. */
object CarLimits {
    const val COOLANT_COLD = 60.0
    const val COOLANT_HOT = 105.0
    const val FUEL_LOW_PCT = 12.0
    const val CHARGING_MIN = 13.2
    const val CHARGING_MAX = 14.8
    const val RESTING_MIN = 12.2

    /** The device itself (head unit or tablet) above this is too warm. */
    const val DEVICE_HOT_C = 45.0

    fun coolantHot(c: Double?): Boolean? = c?.let { it > COOLANT_HOT }
    fun coolantCold(c: Double?): Boolean? = c?.let { it < COOLANT_COLD }
    fun fuelLow(pct: Double?): Boolean? = pct?.let { it < FUEL_LOW_PCT }

    /** The charging system in plain words, from the battery voltage the adapter reads. */
    fun charging(v: Double?, engineRunning: Boolean): String? = when {
        v == null -> null
        engineRunning && v < CHARGING_MIN -> "Not charging enough: have the alternator and belt checked"
        engineRunning && v > CHARGING_MAX -> "Charging too high: have the regulator checked"
        engineRunning -> "Charging normally"
        v < RESTING_MIN -> "Battery low with the engine off: it may not start next time"
        else -> "Battery healthy (engine off)"
    }

    fun voltageBad(v: Double?, engineRunning: Boolean): Boolean? = v?.let {
        if (engineRunning) it < CHARGING_MIN || it > CHARGING_MAX else it < RESTING_MIN
    }
}

/** Home's warning lamps and counts (plan 1.4). Pure, unit tested. */
object HomeRules {
    fun lamps(i: HomeInputs): List<HomeLamp> {
        val c = i.car ?: CarNow()
        return listOf(
            HomeLamp(
                LampKind.MIL,
                when (c.checkEngineOn) {
                    null -> LampState.UNKNOWN
                    true -> LampState.WARN
                    false -> LampState.OFF
                },
                c.storedCodes?.takeIf { it > 0 }?.let { "$it" },
            ),
            HomeLamp(LampKind.BATTERY, bad(CarLimits.voltageBad(c.voltage, c.engineRunning))),
            HomeLamp(LampKind.HOT, bad(CarLimits.coolantHot(c.coolantC))),
            HomeLamp(LampKind.FUEL, warn(CarLimits.fuelLow(c.fuelPct))),
            HomeLamp(
                LampKind.SERVICE,
                when (c.oil) {
                    ServiceDue.UNKNOWN -> LampState.UNKNOWN
                    ServiceDue.OK -> LampState.OFF
                    ServiceDue.SOON -> LampState.WARN
                    ServiceDue.OVERDUE -> LampState.BAD
                },
            ),
            HomeLamp(
                LampKind.PAPERS,
                when {
                    i.papersOverdue > 0 -> LampState.BAD
                    i.papersSoon > 0 -> LampState.WARN
                    i.papersSet > 0 -> LampState.OFF
                    else -> LampState.UNKNOWN
                },
                (i.papersOverdue + i.papersSoon).takeIf { it > 0 }?.let { "$it" },
            ),
        )
    }

    /** How many lamps are lit, plus a hot device. */
    fun warningCount(lamps: List<HomeLamp>, deviceTempC: Double?): Int =
        lamps.count { it.state == LampState.WARN || it.state == LampState.BAD } +
            if ((deviceTempC ?: 0.0) >= CarLimits.DEVICE_HOT_C) 1 else 0

    /** OBD speed when the car gives it, else GPS. */
    fun speed(c: CarNow?): Pair<Double?, String?> = when {
        c?.speedObd != null -> c.speedObd to "OBD"
        c?.speedGps != null -> c.speedGps to "GPS"
        else -> null to null
    }

    /** Top of the rev dial: at least 8000, and 1000 above the redline. */
    fun rpmMax(redline: Int): Double = maxOf(8000, redline + 1000).toDouble()

    private fun bad(b: Boolean?) = when (b) {
        null -> LampState.UNKNOWN
        true -> LampState.BAD
        false -> LampState.OFF
    }

    private fun warn(b: Boolean?) = when (b) {
        null -> LampState.UNKNOWN
        true -> LampState.WARN
        false -> LampState.OFF
    }
}
