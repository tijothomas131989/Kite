package app.kite.probe.trip

/**
 * Adds up a trip from samples: distance (trapezoid on speed), fuel (on L/h),
 * time moving and idling, top speed. Gaps over 5 s are not integrated, so a
 * dropped link never invents distance. Pure Kotlin, no allocation per sample.
 */
class TripComputer {
    var distanceKm = 0.0
        private set
    var fuelUsedLitres = 0.0
        private set
    var movingSeconds = 0.0
        private set
    var idleSeconds = 0.0
        private set
    var engineSeconds = 0.0
        private set
    var maxSpeedKmh = 0.0
        private set
    var fuelMeasured = false
        private set

    private var lastNs = Long.MIN_VALUE
    private var lastSpeed = Double.NaN
    private var lastLph = Double.NaN

    /** One sample. Null means "not known right now". */
    fun update(nowNs: Long, speedKmh: Double?, litresPerHour: Double?, engineRunning: Boolean) {
        if (lastNs != Long.MIN_VALUE) {
            val dt = (nowNs - lastNs) / 1e9
            if (dt > 0 && dt <= 5.0) {
                if (speedKmh != null && !lastSpeed.isNaN()) {
                    distanceKm += (speedKmh + lastSpeed) / 2 * dt / 3600
                }
                if (litresPerHour != null && !lastLph.isNaN()) {
                    fuelUsedLitres += (litresPerHour + lastLph) / 2 * dt / 3600
                    fuelMeasured = true
                }
                // Average speed over the interval, so slowing from 60 to 0 is not counted as idling.
                val avg = ((speedKmh ?: 0.0) + (if (lastSpeed.isNaN()) 0.0 else lastSpeed)) / 2
                val moving = avg >= 3
                if (moving) movingSeconds += dt
                if (engineRunning) {
                    engineSeconds += dt
                    if (!moving) idleSeconds += dt
                }
            }
        }
        lastNs = nowNs
        lastSpeed = speedKmh ?: Double.NaN
        lastLph = litresPerHour ?: Double.NaN
        if (speedKmh != null && speedKmh > maxSpeedKmh) maxSpeedKmh = speedKmh
    }

    /** Trip average, null until at least 0.5 km and 0.03 L, so the first metres do not show silly numbers. */
    fun averageKmPerLitre(): Double? =
        if (fuelMeasured && distanceKm >= 0.5 && fuelUsedLitres >= 0.03) distanceKm / fuelUsedLitres else null

    fun averageSpeedKmh(): Double? = if (movingSeconds >= 10) distanceKm / (movingSeconds / 3600) else null

    fun reset() {
        distanceKm = 0.0
        fuelUsedLitres = 0.0
        movingSeconds = 0.0
        idleSeconds = 0.0
        engineSeconds = 0.0
        maxSpeedKmh = 0.0
        fuelMeasured = false
        lastNs = Long.MIN_VALUE
        lastSpeed = Double.NaN
        lastLph = Double.NaN
    }
}
