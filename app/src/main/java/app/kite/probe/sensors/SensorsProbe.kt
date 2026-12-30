package app.kite.probe.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import app.kite.probe.core.Findings
import app.kite.probe.core.SensorNames
import app.kite.probe.report.SensorInfo
import app.kite.probe.report.SensorsSection

/** Lists every sensor with what it claims. Quick: it reads no data. */
class SensorsProbe(private val context: Context) {

    fun collect(): SensorsSection {
        val f = Findings()
        val sm = context.getSystemService(SensorManager::class.java)
        val sensors = f.read("Sensor list") { sm.getSensorList(Sensor.TYPE_ALL).ifEmpty { null } }.orEmpty()

        // The motion sensors Kite needs. A missing one is a finding, not a crash.
        val types = sensors.map { it.type }.toSet()
        for ((type, label) in KEY_SENSORS) {
            if (type !in types) f.skipped(label, "this tablet has no such sensor")
        }
        // Field report 1: the car unit claims an accelerometer and gyroscope in its
        // feature list, but Android has no such sensor. Say so plainly.
        val pm = context.packageManager
        for ((feature, type, label) in CLAIMED) {
            if (pm.hasSystemFeature(feature) && type !in types) {
                f.remark("The system says it has a $label, but there is none in the sensor list. Motion checks will use GPS and OBD speed instead.")
            }
        }
        if (Sensor.TYPE_ACCELEROMETER !in types && Sensor.TYPE_GYROSCOPE !in types) {
            f.remark("No motion sensors: hard braking and bumps will be judged from GPS and OBD speed. An external Bluetooth motion sensor is an option later.")
        }

        return SensorsSection(
            status = f.status,
            notes = f.notes,
            list = sensors.map { it.toInfo() }.sortedWith(compareBy<SensorInfo>({ it.typeId }, { it.wakeUp == true }, { it.name })),
        )
    }

    companion object {
        private val CLAIMED = listOf(
            Triple(android.content.pm.PackageManager.FEATURE_SENSOR_ACCELEROMETER, Sensor.TYPE_ACCELEROMETER, "accelerometer"),
            Triple(android.content.pm.PackageManager.FEATURE_SENSOR_GYROSCOPE, Sensor.TYPE_GYROSCOPE, "gyroscope"),
            Triple(android.content.pm.PackageManager.FEATURE_SENSOR_COMPASS, Sensor.TYPE_MAGNETIC_FIELD, "compass"),
        )

        val KEY_SENSORS = listOf(
            Sensor.TYPE_ACCELEROMETER to "Accelerometer",
            Sensor.TYPE_GYROSCOPE to "Gyroscope (turning)",
            Sensor.TYPE_MAGNETIC_FIELD to "Magnetometer (compass)",
            Sensor.TYPE_GRAVITY to "Gravity",
            Sensor.TYPE_ROTATION_VECTOR to "Rotation vector",
            Sensor.TYPE_LINEAR_ACCELERATION to "Linear acceleration",
        )

        fun Sensor.toInfo() = SensorInfo(
            type = SensorNames.shortType(stringType, type),
            typeId = type,
            name = name,
            vendor = vendor,
            version = version,
            range = maximumRange,
            resolution = resolution,
            powerMa = power,
            minDelayUs = minDelay,
            maxDelayUs = maxDelay,
            reportingMode = SensorNames.reportingMode(reportingMode),
            wakeUp = isWakeUpSensor,
            fifoMaxEvents = fifoMaxEventCount,
        )
    }
}
