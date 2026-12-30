package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Which way the car points (owner's request, 17 Dec). The car unit has no
 * compass (field report 1), so GPS leads: its bearing is good once the car
 * moves. Parked, a device compass is used if there is one (approximate: the
 * car's steel bends it), else the last GPS heading for a while. Pure, tested.
 */
object HeadingRules {
    /** Below this GPS speed the bearing wanders. */
    const val GPS_MIN_KMH = 5f

    /** A last-known heading older than this is dropped. */
    const val LAST_VALID_SEC = 600L

    fun pick(
        gpsBearing: Float?,
        gpsSpeedKmh: Float?,
        trackBearing: Float?,
        compassDeg: Float?,
        last: Heading?,
        lastAgeSec: Long?,
    ): Heading? {
        val moving = (gpsSpeedKmh ?: 0f) >= GPS_MIN_KMH
        return when {
            moving && gpsBearing != null -> Heading(norm(gpsBearing), HeadingSource.GPS)
            moving && trackBearing != null -> Heading(norm(trackBearing), HeadingSource.TRACK)
            compassDeg != null -> Heading(norm(compassDeg), HeadingSource.COMPASS)
            last != null && lastAgeSec != null && lastAgeSec <= LAST_VALID_SEC -> Heading(last.degrees, HeadingSource.LAST)
            else -> null
        }
    }

    /** Initial bearing from one point to the next, 0–360. */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val p1 = lat1 * PI / 180
        val p2 = lat2 * PI / 180
        val dl = (lon2 - lon1) * PI / 180
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return norm((atan2(y, x) * 180 / PI).toFloat())
    }

    /** N, NNE, NE … NNW. */
    fun name16(deg: Float): String = NAMES[((norm(deg) + 11.25f) / 22.5f).toInt() % 16]

    /** Plain words: "north-east". */
    fun words(deg: Float): String = WORDS[((norm(deg) + 22.5f) / 45f).toInt() % 8]

    /** Smooths a jumpy compass the short way round (350° → 10° passes north, not south). */
    fun smooth(prev: Float?, next: Float, alpha: Float): Float {
        if (prev == null) return norm(next)
        var d = norm(next) - prev
        if (d > 180) d -= 360
        if (d < -180) d += 360
        return norm(prev + alpha * d)
    }

    fun norm(deg: Float): Float {
        val r = deg % 360f
        return if (r < 0) r + 360f else r
    }

    private val NAMES = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    private val WORDS = arrayOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
}
