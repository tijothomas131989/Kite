package app.kite.probe.location

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.TrackBuffer
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.log.AppLog
import kotlin.math.abs

/**
 * Which way the car points, for Home and the Map (see [HeadingRules]).
 * GPS feeds it on every fix. The device compass (rotation-vector sensor) runs
 * only while a screen that shows the heading is open, and only on devices
 * that have one; the car unit of field report 1 has none.
 */
object HeadingMonitor : SensorEventListener {
    /** The smoothed compass reading, null without a sensor or while no screen needs it. */
    var compassDeg by mutableStateOf<Float?>(null)
        private set

    private var last: Heading? = null
    private var lastAtMs = 0L
    private var users = 0
    private var sm: SensorManager? = null

    private val rot = FloatArray(9)
    private val upright = FloatArray(9)
    private val angles = FloatArray(3)

    /** The heading now, from the newest GPS fix, the track, the compass or the last one. */
    fun now(): Heading? {
        val f = GpsMonitor.fix
        val t = TrackStore.track
        val trackBearing = if (TrackStore.version >= 0 && t.size >= 2) {
            HeadingRules.bearing(t.lat(t.size - 2), t.lon(t.size - 2), t.lat(t.size - 1), t.lon(t.size - 1))
        } else {
            null
        }
        val age = if (last == null) null else (SystemClock.elapsedRealtime() - lastAtMs) / 1000
        return HeadingRules.pick(f?.bearingDeg, f?.speedKmh, trackBearing, compassDeg, last, age)
    }

    /** The demo car's heading: the end of the demo loop the Map draws. */
    private val demoHeading: Heading by lazy {
        val t = TrackBuffer(120).also { TrackMath.demoLoop(it) }
        val n = t.size
        Heading(HeadingRules.bearing(t.lat(n - 2), t.lon(n - 2), t.lat(n - 1), t.lon(n - 1)), HeadingSource.DEMO)
    }

    /**
     * The heading to show. In demo mode with no real drive yet, the demo car's,
     * so a phone's own compass never contradicts the demo dials.
     */
    fun shown(demo: Boolean): Heading? = if (demo && TrackStore.track.size < 2) demoHeading else now()

    /**
     * Magnetic declination where the car is (true = magnetic + declination), from
     * Android's built-in World Magnetic Model (a degree or two in Kerala). Updated
     * every 10 minutes from GPS; 0 before the first fix.
     */
    @Volatile
    var declination = 0f
        private set
    private var declinationAtMs = 0L

    /** Called by [GpsMonitor] for every fix: remembers a good moving heading. */
    fun onFix(f: GpsFix) {
        val now = SystemClock.elapsedRealtime()
        if (declinationAtMs == 0L || now - declinationAtMs > 600_000L) {
            declination = GeomagneticField(
                f.latitude.toFloat(), f.longitude.toFloat(), (f.altitudeM ?: 0.0).toFloat(), System.currentTimeMillis(),
            ).declination
            declinationAtMs = now
        }
        val b = f.bearingDeg ?: return
        if ((f.speedKmh ?: 0f) >= HeadingRules.GPS_MIN_KMH) {
            last = Heading(HeadingRules.norm(b), HeadingSource.GPS)
            lastAtMs = SystemClock.elapsedRealtime()
        }
    }

    /** A screen showing the heading opened: start the compass if the device has one. */
    fun acquire(context: Context) {
        users++
        if (users > 1) return
        val m = context.getSystemService(SensorManager::class.java) ?: return
        val s = m.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        sm = m
        m.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        AppLog.i("heading", "Compass on (${s.name})")
    }

    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users > 0) return
        sm?.unregisterListener(this)
        sm = null
        compassDeg = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, event.values)
        // Flat (a phone on the seat): the top edge points the way. Upright (a
        // screen on the dashboard): the back of the screen points the way.
        SensorManager.getOrientation(rot, angles)
        val pitchDeg = Math.toDegrees(angles[1].toDouble())
        val azimuth = if (abs(pitchDeg) < 45) {
            angles[0]
        } else {
            SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_X, SensorManager.AXIS_Z, upright)
            SensorManager.getOrientation(upright, angles)
            angles[0]
        }
        // The sensor points to magnetic north; the map uses true north (docs/MAP-PLAN.md).
        val deg = HeadingRules.norm(Math.toDegrees(azimuth.toDouble()).toFloat() + declination)
        val next = HeadingRules.smooth(compassDeg, deg, 0.15f)
        // Skip tiny changes: fewer redraws on a budget tablet.
        if (compassDeg == null || abs(next - (compassDeg ?: next)) >= 1f) compassDeg = next
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
