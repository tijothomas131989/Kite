package app.kite.probe.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.core.GpsSpeed
import app.kite.probe.log.AppLog
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog

/** The latest GPS fix, for the screens. Coordinates stay on the tablet. */
data class GpsFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float?,
    val speedKmh: Float?,
    val bearingDeg: Float?,
    val altitudeM: Double?,
    val elapsedNs: Long,
    /** Speed uncertainty in km/h (Android 8+), null if the chip gives none. */
    val speedAccuracyKmh: Float? = null,
)

/**
 * GPS through Android's own LocationManager: no Google Play services, no
 * network. Logs every fix to gps.csv in the session folder.
 */
object GpsMonitor {
    var fix by mutableStateOf<GpsFix?>(null)
        private set
    var satellitesUsed by mutableStateOf<Int?>(null)
        private set
    var satellitesVisible by mutableStateOf<Int?>(null)
        private set
    var constellations by mutableStateOf<List<String>>(emptyList())
        private set
    var running by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var fixCount by mutableStateOf(0)
        private set

    private var csv: CsvWriter? = null
    private var maxUsed = 0

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Trusted speed in km/h (noise below 3 km/h counts as 0) if the last fix is under [maxAgeMs] old. */
    fun freshSpeedKmh(maxAgeMs: Long = 3_000): Double? {
        val f = fix ?: return null
        val age = (SystemClock.elapsedRealtimeNanos() - f.elapsedNs) / 1_000_000
        return if (age <= maxAgeMs) GpsSpeed.trusted(f.speedKmh, f.speedAccuracyKmh)?.toDouble() else null
    }

    val maxSatellitesUsed: Int get() = maxUsed

    /** Accuracy of the last 4096 fixes, for the report's median. Preallocated ring. */
    private val accuracies = FloatArray(4096)
    private var accuracyCount = 0

    @Synchronized
    fun accuracyMedian(): Double? {
        val n = minOf(accuracyCount, accuracies.size)
        if (n == 0) return null
        val copy = accuracies.copyOf(n)
        copy.sort()
        return copy[n / 2].toDouble()
    }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val f = GpsFix(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyM = if (location.hasAccuracy()) location.accuracy else null,
                speedKmh = if (location.hasSpeed()) location.speed * 3.6f else null,
                bearingDeg = if (location.hasBearing()) location.bearing else null,
                altitudeM = if (location.hasAltitude()) location.altitude else null,
                elapsedNs = location.elapsedRealtimeNanos,
                speedAccuracyKmh = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond * 3.6f else null,
            )
            if (fix == null) AppLog.i("gps", "First fix: accuracy ${f.accuracyM} m, ${satellitesUsed ?: "?"} satellites")
            fix = f
            fixCount++
            TrackStore.onFix(f)
            HeadingMonitor.onFix(f)
            f.accuracyM?.let { a ->
                synchronized(this@GpsMonitor) {
                    accuracies[accuracyCount % accuracies.size] = a
                    accuracyCount++
                }
            }
            csv?.row(f.latitude, f.longitude, f.accuracyM, f.speedKmh, f.bearingDeg, f.altitudeM, satellitesUsed)
        }

        // Needed on Android 9 and older, where these are not default methods.
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) {
            problem = null
        }

        override fun onProviderDisabled(provider: String) {
            problem = "Location is switched off in the tablet's settings."
            AppLog.i("gps", "Location switched off")
        }
    }

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            val names = LinkedHashSet<String>()
            for (i in 0 until status.satelliteCount) {
                if (status.usedInFix(i)) used++
                names += constellation(status.getConstellationType(i))
            }
            satellitesUsed = used
            satellitesVisible = status.satelliteCount
            if (used > maxUsed) maxUsed = used
            constellations = names.toList()
        }
    }

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (running) return
        if (!hasPermission(context)) {
            problem = "Location permission not given."
            return
        }
        val lm = context.getSystemService(LocationManager::class.java)
        if (lm == null || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            problem = "This tablet has no GPS."
            return
        }
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            problem = "Location is switched off in the tablet's settings."
        }
        csv = SessionLog.csv(context, "gps.csv", "lat,lon,accuracy_m,speed_kmh,bearing_deg,altitude_m,satellites_used")
        val main = Looper.getMainLooper()
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, main)
            lm.registerGnssStatusCallback(gnss, Handler(main))
        } catch (e: RuntimeException) {
            // Permission taken away a moment ago, or a vendor GPS stack that refuses: report, don't crash.
            problem = "GPS could not start: ${e.javaClass.simpleName}."
            AppLog.i("gps", "GPS start failed: $e")
            runCatching { lm.removeUpdates(listener) }
            return
        }
        running = true
        AppLog.i("gps", "GPS started")
    }

    /** Whether the GPS chip offers raw measurements (pseudoranges), null if Android can't say. */
    fun rawMeasurements(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        return lm.gnssCapabilities.hasMeasurements()
    }

    fun constellation(type: Int): String = when (type) {
        GnssStatus.CONSTELLATION_GPS -> "GPS"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS"
        7 -> "NavIC (IRNSS)"
        else -> "other ($type)"
    }
}
