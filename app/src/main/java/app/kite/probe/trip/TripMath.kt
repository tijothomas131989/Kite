package app.kite.probe.trip

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Fuel and service maths. Pure Kotlin, unit tested. */
object FuelMath {
    /** Grams of air per gram of fuel at the ideal mixture. */
    fun stoichiometricAfr(fuelType: String): Double? = when (fuelType) {
        "petrol" -> 14.7
        "diesel" -> 14.5
        "lpg" -> 15.5
        else -> null
    }

    /** Grams per litre. */
    fun density(fuelType: String): Double? = when (fuelType) {
        "petrol" -> 745.0
        "diesel" -> 832.0
        "lpg" -> 540.0
        else -> null
    }

    /**
     * Fuel flow in L/h from the air-flow sensor, assuming the ideal mixture.
     * Good for petrol. Diesel runs lean, so this overestimates; CNG is not supported (null).
     */
    fun litresPerHourFromMaf(mafGramsPerSec: Double, fuelType: String): Double? {
        val afr = stoichiometricAfr(fuelType) ?: return null
        val rho = density(fuelType) ?: return null
        return mafGramsPerSec / afr * 3600 / rho
    }

    /**
     * Air flow estimated from manifold pressure ("speed density"), for cars
     * with no MAF sensor: n = P·V·VE / (R·T) per intake stroke, rpm/120 strokes a second.
     */
    fun mafFromMap(mapKpa: Double, intakeAirC: Double, rpm: Double, displacementLitres: Double, ve: Double): Double {
        val kelvin = intakeAirC + 273.15
        val molesPerIntake = mapKpa * displacementLitres * ve / (8.314 * kelvin)
        return molesPerIntake * (rpm / 120.0) * 28.97
    }

    /** km per litre right now, null when standing still or not burning fuel. */
    fun instantKmPerLitre(speedKmh: Double?, litresPerHour: Double?): Double? {
        if (speedKmh == null || litresPerHour == null) return null
        if (speedKmh < 3 || litresPerHour < 0.05) return null
        return speedKmh / litresPerHour
    }

    fun litresLeft(fuelLevelPct: Double?, tankLitres: Double): Double? =
        fuelLevelPct?.let { it / 100 * tankLitres }

    /** Distance left in the tank, null if the fuel level is unknown. */
    fun rangeKm(fuelLevelPct: Double?, tankLitres: Double, kmPerLitre: Double?): Double? {
        val left = litresLeft(fuelLevelPct, tankLitres) ?: return null
        if (kmPerLitre == null || kmPerLitre <= 0) return null
        return left * kmPerLitre
    }
}

enum class ServiceState { OK, SOON, OVERDUE, UNKNOWN }

data class OilService(val dueInKm: Double?, val dueInDays: Long?, val state: ServiceState)

object Service {
    /** Odometer now: the car's own (PID A6) if it has one, else the typed reading plus Kite's distance since. */
    fun odometerNow(profile: CarProfile, obdOdometerKm: Double?): Double? =
        obdOdometerKm ?: profile.odometerKm?.let { it + (profile.appDistanceKm - profile.odometerSetAtAppKm) }

    /** Oil change due by distance or by time, whichever comes first. "Soon" is under 500 km or 30 days. */
    fun oil(profile: CarProfile, odometerKm: Double?, today: LocalDate): OilService {
        val byKm = if (profile.lastOilChangeKm != null && odometerKm != null) {
            profile.lastOilChangeKm + profile.oilIntervalKm - odometerKm
        } else {
            null
        }
        val byDays = profile.lastOilChangeDate?.let { text ->
            runCatching { LocalDate.parse(text) }.getOrNull()?.let { last ->
                ChronoUnit.DAYS.between(today, last.plusMonths(profile.oilIntervalMonths.toLong()))
            }
        }
        val state = when {
            byKm == null && byDays == null -> ServiceState.UNKNOWN
            (byKm != null && byKm <= 0) || (byDays != null && byDays <= 0) -> ServiceState.OVERDUE
            (byKm != null && byKm < 500) || (byDays != null && byDays < 30) -> ServiceState.SOON
            else -> ServiceState.OK
        }
        return OilService(byKm, byDays, state)
    }
}

enum class Level { LOW, NORMAL, HIGH, UNKNOWN }

/** Plain warning levels for the gauges. */
object Warnings {
    /** Below 60 °C the engine is still warming up; above 105 °C it is too hot. */
    fun coolant(c: Double?): Level = when {
        c == null -> Level.UNKNOWN
        c > 105 -> Level.HIGH
        c < 60 -> Level.LOW
        else -> Level.NORMAL
    }

    /** With the engine running the alternator should give 13.2 to 14.8 V; off, a healthy battery shows 12.2 V or more. */
    fun voltage(v: Double?, engineRunning: Boolean): Level = when {
        v == null -> Level.UNKNOWN
        engineRunning && v < 13.2 -> Level.LOW
        engineRunning && v > 14.8 -> Level.HIGH
        !engineRunning && v < 12.2 -> Level.LOW
        else -> Level.NORMAL
    }

    fun fuel(pct: Double?): Level = when {
        pct == null -> Level.UNKNOWN
        pct < 12 -> Level.LOW
        else -> Level.NORMAL
    }

    fun oilTemp(c: Double?): Level = when {
        c == null -> Level.UNKNOWN
        c > 130 -> Level.HIGH
        c < 50 -> Level.LOW
        else -> Level.NORMAL
    }
}
