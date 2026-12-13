package app.kite.probe.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import app.kite.probe.report.SensorsSection
import kotlinx.coroutines.delay
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/**
 * Runs every continuous sensor at its fastest rate for a few seconds and
 * counts events. Counting only: no per-event allocation in our code.
 */
class SensorRateTester(private val context: Context) {

    suspend fun measure(current: SensorsSection, seconds: Int = 5): SensorsSection {
        val sm = context.getSystemService(SensorManager::class.java)
        val sensors = sm.getSensorList(Sensor.TYPE_ALL)
            .filter { it.reportingMode == Sensor.REPORTING_MODE_CONTINUOUS }
        val index = IdentityHashMap<Sensor, Int>(sensors.size)
        sensors.forEachIndexed { i, s -> index[s] = i }
        val counts = IntArray(sensors.size)

        val thread = HandlerThread("kite-sensor-rate").apply { start() }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val i = index[event.sensor] ?: return
                counts[i]++
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val startNs = SystemClock.elapsedRealtimeNanos()
        try {
            val handler = Handler(thread.looper)
            for (s in sensors) sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_FASTEST, handler)
            delay(seconds * 1000L)
        } finally {
            sm.unregisterListener(listener)
            thread.quitSafely()
            thread.join(1000)
        }
        val elapsedSec = (SystemClock.elapsedRealtimeNanos() - startNs) / 1e9

        val hz = HashMap<String, Float>()
        sensors.forEachIndexed { i, s -> hz[key(s.type, s.name, s.vendor)] = ((counts[i] / elapsedSec) * 10).roundToInt() / 10f }
        return current.copy(
            list = current.list.map { info ->
                val measured = hz[key(info.typeId, info.name, info.vendor)]
                if (measured != null) info.copy(achievedHz = measured) else info
            },
            rateTestSec = seconds,
        )
    }

    private fun key(type: Int, name: String, vendor: String) = "$type|$name|$vendor"
}
