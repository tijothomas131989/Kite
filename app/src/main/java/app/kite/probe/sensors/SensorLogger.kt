package app.kite.probe.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import app.kite.probe.core.RateGate
import app.kite.probe.core.SensorNames
import app.kite.probe.log.AppLog
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog

/**
 * Logs the motion and environment sensors to sensors_<type>.csv at up to
 * 20 Hz (gated in software) for as long as the app runs (the GPS-and-sensors soak test). Runs on
 * its own thread; rows are written without boxing. Row count per sensor is
 * kept for the report.
 */
object SensorLogger : SensorEventListener {
    private const val PERIOD_US = 50_000
    private val TYPES = intArrayOf(
        Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ROTATION_VECTOR,
        Sensor.TYPE_PRESSURE, Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_LIGHT,
    )

    private var thread: HandlerThread? = null
    private val writers = HashMap<Int, CsvWriter>()
    private val counts = HashMap<Int, IntArray>()
    private val gates = HashMap<Int, RateGate>()

    /** file name per sensor type id, for the report. */
    val files = HashMap<Int, String>()

    @Synchronized
    fun start(context: Context) {
        if (thread != null) return
        val sm = context.getSystemService(SensorManager::class.java) ?: return
        val t = HandlerThread("kite-sensor-log").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        val started = ArrayList<String>()
        for (type in TYPES) {
            val s = sm.getDefaultSensor(type) ?: continue
            val short = SensorNames.shortType(s.stringType, s.type)
            val axes = when (type) {
                Sensor.TYPE_PRESSURE, Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_LIGHT -> "value"
                Sensor.TYPE_ROTATION_VECTOR -> "x,y,z,w"
                else -> "x,y,z"
            }
            val name = "sensors_$short.csv"
            writers[type] = SessionLog.csv(context, name, axes)
            counts[type] = IntArray(1)
            // Android treats the period as a hint (a Samsung phone sent 122 Hz for 20 Hz asked), so gate in software.
            gates[type] = RateGate(if (type == Sensor.TYPE_LIGHT || type == Sensor.TYPE_PRESSURE || type == Sensor.TYPE_AMBIENT_TEMPERATURE) 200_000_000L else 50_000_000L)
            files[type] = name
            sm.registerListener(this, s, PERIOD_US, handler)
            started += short
        }
        AppLog.i("sensors", "Logging ${started.size} sensors at up to 20 Hz (light, pressure, temperature 5 Hz): ${started.joinToString()}")
    }

    fun samples(typeId: Int): Int = counts[typeId]?.get(0) ?: 0

    override fun onSensorChanged(event: SensorEvent) {
        val w = writers[event.sensor.type] ?: return
        if (gates[event.sensor.type]?.accept(event.timestamp) == false) return
        val n = when (event.sensor.type) {
            Sensor.TYPE_PRESSURE, Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_LIGHT -> 1
            Sensor.TYPE_ROTATION_VECTOR -> minOf(4, event.values.size)
            else -> minOf(3, event.values.size)
        }
        w.rowFloats(event.timestamp, event.values, n)
        counts[event.sensor.type]?.let { it[0]++ }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun flush() {
        writers.values.forEach { it.flush() }
    }
}
