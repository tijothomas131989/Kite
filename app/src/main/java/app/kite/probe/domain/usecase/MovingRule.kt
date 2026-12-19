package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.KitePage

/** When the car counts as moving (rule 4), and what that locks. Pure, unit tested. */
object MovingRule {
    const val OBD_KMH = 3.0
    const val GPS_KMH = 5.0

    /**
     * Moving when the car's own speed is over 3 km/h or GPS over 5 km/h (GPS
     * wanders a little when parked). The demo car's pretend speed never locks
     * the app (D41), so a reviewer can reach every page; real GPS still counts.
     */
    fun isMoving(speedObd: Double?, speedGps: Double?, demo: Boolean): Boolean {
        val obd = if (demo) 0.0 else speedObd ?: 0.0
        return obd > OBD_KMH || (speedGps ?: 0.0) > GPS_KMH
    }

    fun locked(page: KitePage, moving: Boolean): Boolean = moving && page.parkedOnly
}
