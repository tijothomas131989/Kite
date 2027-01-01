package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.KitePage
import kotlin.math.cos
import kotlin.math.hypot

/** When the car counts as moving (rule 4), and what that locks. Pure, unit tested. */
object MovingRule {
    const val OBD_KMH = 3.0
    const val GPS_KMH = 5.0

    /**
     * Moving when the car's own speed is over 3 km/h, or GPS shows a real drive
     * ([GpsDrive]). The demo car's pretend speed never locks the app (D41); real
     * GPS still counts.
     */
    fun isMoving(speedObd: Double?, gpsDriving: Boolean, demo: Boolean): Boolean {
        val obd = if (demo) 0.0 else speedObd ?: 0.0
        return obd > OBD_KMH || gpsDriving
    }

    fun locked(page: KitePage, moving: Boolean): Boolean = moving && page.parkedOnly
}

/**
 * Whether GPS shows the car really driving (D182). One reading is not enough: a phone lying
 * still, mostly indoors, now and then reports a speed over 5 km/h, and each one locked the app
 * and shut what was open. So the speed must stay over [MovingRule.GPS_KMH] for [HOLD_NS] and the
 * position must have gone somewhere meanwhile; and a drive ends only after [STOP_NS] below it.
 */
class GpsDrive {
    private var sinceNs = -1L
    private var startLat = 0.0
    private var startLon = 0.0
    private var slowSinceNs = -1L

    var driving = false
        private set

    /** One look at GPS: [speedKmh] null when there is no fresh fix. Returns [driving]. */
    fun update(nowNs: Long, speedKmh: Double?, lat: Double, lon: Double, accuracyM: Float?): Boolean {
        if (speedKmh != null && speedKmh > MovingRule.GPS_KMH) {
            slowSinceNs = -1L
            if (!driving) {
                if (sinceNs < 0) {
                    sinceNs = nowNs
                    startLat = lat
                    startLon = lon
                } else if (nowNs - sinceNs >= HOLD_NS) {
                    // Farther than the fix itself is unsure: a jumping indoor position does not count.
                    val needed = maxOf(GONE_M, 2.0 * (accuracyM ?: 0f))
                    driving = metres(startLat, startLon, lat, lon) >= needed
                }
            }
        } else {
            sinceNs = -1L
            if (driving) {
                if (slowSinceNs < 0) slowSinceNs = nowNs else if (nowNs - slowSinceNs >= STOP_NS) driving = false
            }
        }
        return driving
    }

    private fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        hypot((lat2 - lat1) * M_PER_DEGREE, (lon2 - lon1) * M_PER_DEGREE * cos(Math.toRadians(lat1)))

    companion object {
        const val HOLD_NS = 5_000_000_000L
        const val STOP_NS = 3_000_000_000L
        const val GONE_M = 25.0
        private const val M_PER_DEGREE = 111_320.0
    }
}
