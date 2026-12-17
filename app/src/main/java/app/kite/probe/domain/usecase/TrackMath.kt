package app.kite.probe.domain.usecase

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The trip track for the offline Map page (plan 3.9): a fixed-size ring of
 * positions, preallocated so adding a fix allocates nothing (rule 7).
 * Not thread-safe: fill and read it on the main thread.
 */
class TrackBuffer(val capacity: Int) {
    private val lats = DoubleArray(capacity)
    private val lons = DoubleArray(capacity)
    private var start = 0

    var size = 0
        private set

    fun lat(i: Int) = lats[(start + i) % capacity]
    fun lon(i: Int) = lons[(start + i) % capacity]

    /** Adds a point unless it is within [minStepM] of the last one. Returns true if added. */
    fun add(lat: Double, lon: Double, minStepM: Double = 0.0): Boolean {
        if (size > 0 && TrackMath.distanceM(lat(size - 1), lon(size - 1), lat, lon) < minStepM) return false
        if (size < capacity) {
            lats[(start + size) % capacity] = lat
            lons[(start + size) % capacity] = lon
            size++
        } else {
            lats[start] = lat
            lons[start] = lon
            start = (start + 1) % capacity
        }
        return true
    }

    fun clear() {
        start = 0
        size = 0
    }
}

/** Where the track sits on screen: [scale] pixels per metre. */
data class TrackView(val scale: Float, val metersAcross: Double)

object TrackMath {
    private const val EARTH_M = 6_371_000.0
    private const val MIN_SPAN_M = 200.0

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = lat1 * PI / 180
        val p2 = lat2 * PI / 180
        val dp = p2 - p1
        val dl = (lon2 - lon1) * PI / 180
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * EARTH_M * asin(min(1.0, sqrt(a)))
    }

    /**
     * Fits the track into a [width]×[height] box with [pad] pixels spare, north up,
     * and writes x,y pairs into [out] (size ≥ 2 × track size). Flat-earth maths
     * around the track's middle: fine for a city-sized trip. Null when empty.
     */
    fun project(t: TrackBuffer, out: FloatArray, width: Float, height: Float, pad: Float): TrackView? {
        if (t.size == 0) return null
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (i in 0 until t.size) {
            minLat = min(minLat, t.lat(i)); maxLat = max(maxLat, t.lat(i))
            minLon = min(minLon, t.lon(i)); maxLon = max(maxLon, t.lon(i))
        }
        val midLat = (minLat + maxLat) / 2
        val midLon = (minLon + maxLon) / 2
        val mPerDegLat = EARTH_M * PI / 180
        val mPerDegLon = mPerDegLat * cos(midLat * PI / 180)
        // At least 200 m across, so a parked car is a dot, not a zoomed-in scribble.
        val spanX = max((maxLon - minLon) * mPerDegLon, MIN_SPAN_M)
        val spanY = max((maxLat - minLat) * mPerDegLat, MIN_SPAN_M)
        val scale = min((width - 2 * pad) / spanX, (height - 2 * pad) / spanY).toFloat()
        for (i in 0 until t.size) {
            out[2 * i] = width / 2 + ((t.lon(i) - midLon) * mPerDegLon * scale).toFloat()
            out[2 * i + 1] = height / 2 - ((t.lat(i) - midLat) * mPerDegLat * scale).toFloat()
        }
        return TrackView(scale, max(spanX, spanY))
    }

    /** How far the track spans, in metres (at least 200 m, as on screen). */
    fun spanM(t: TrackBuffer): Double {
        if (t.size == 0) return MIN_SPAN_M
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (i in 0 until t.size) {
            minLat = min(minLat, t.lat(i)); maxLat = max(maxLat, t.lat(i))
            minLon = min(minLon, t.lon(i)); maxLon = max(maxLon, t.lon(i))
        }
        val mPerDegLat = EARTH_M * PI / 180
        val mPerDegLon = mPerDegLat * cos((minLat + maxLat) / 2 * PI / 180)
        return max(max((maxLon - minLon) * mPerDegLon, (maxLat - minLat) * mPerDegLat), MIN_SPAN_M)
    }

    /** A round grid step: about five lines across the track. */
    fun gridStepM(metersAcross: Double): Double {
        val raw = metersAcross / 5
        val steps = doubleArrayOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10_000.0, 20_000.0, 50_000.0)
        return steps.firstOrNull { it >= raw } ?: steps.last()
    }

    /** Coordinates as shown: 3 decimals (about 100 m) unless the user turns on precise (rule 5 spirit). */
    fun coordText(lat: Double, lon: Double, precise: Boolean): String {
        val f = if (precise) "%.5f" else "%.3f"
        return String.format(java.util.Locale.ROOT, "$f, $f", lat, lon)
    }

    fun compassName(deg: Float): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return names[(((deg % 360 + 360) % 360 + 22.5f) / 45f).toInt() % 8]
    }

    /** A made-up loop for the demo car (about 2.4 km), so the Map page shows a track without GPS. */
    fun demoLoop(into: TrackBuffer, centreLat: Double = 9.9667, centreLon: Double = 76.2833, points: Int = 120) {
        into.clear()
        for (i in 0 until points) {
            val a = 2 * PI * i / points
            val r = 380.0 * (1 + 0.25 * sin(3 * a))
            val dLat = r * cos(a) / (EARTH_M * PI / 180)
            val dLon = r * sin(a) / (EARTH_M * PI / 180 * cos(centreLat * PI / 180))
            into.add(centreLat + dLat, centreLon + dLon)
        }
    }
}
