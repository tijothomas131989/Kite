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

        return SensorsSection(
            status = f.status,
            notes = f.notes,
            list = sensors.map { it.toInfo() }.sortedWith(compareBy<SensorInfo>({ it.typeId }, { it.wakeUp == true }, { it.name })),
        )
    }

    companion object {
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
