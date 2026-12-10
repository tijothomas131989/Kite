package app.kite.probe.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import app.kite.probe.core.MotionMath

/** One live motion snapshot for the screen. */
data class MotionReading(
    val pitchDeg: Float?,
    val rollDeg: Float?,
    val turnRateDegPerSec: Float?,
    val headingDeg: Float?,
    val gravity: Float?,
    val gravityEstimated: Boolean,
    /** Acceleration without gravity: braking, accelerating, cornering. */
    val linearAccel: Float?,
    val accelX: Float?,
    val accelY: Float?,
    val accelZ: Float?,
    val gyroDegPerSec: Float?,
)

/**
 * Live tilt, turning, heading and acceleration while the Sensors screen is open.
 * Buffers are preallocated; the screen gets a snapshot at most 5 times a second.
 */
class MotionMonitor(context: Context, private val onReading: (MotionReading) -> Unit) : SensorEventListener {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gyroSensor = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotationSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val gravity = FloatArray(3)
    private val accel = FloatArray(3)
    private val gyro = FloatArray(3)
    private val rotation = FloatArray(9)
    private val orientation = FloatArray(3)
    private var haveGravity = false
    private var haveAccel = false
    private var haveGyro = false
    private var haveHeading = false
    private var heading = 0f
    private var lastPublishNs = 0L

    fun start() {
        for (s in listOfNotNull(accelSensor, gravitySensor, gyroSensor, rotationSensor)) {
            sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                gravity[0] = v[0]; gravity[1] = v[1]; gravity[2] = v[2]
                haveGravity = true
            }
            Sensor.TYPE_ACCELEROMETER -> {
                accel[0] = v[0]; accel[1] = v[1]; accel[2] = v[2]
                haveAccel = true
                if (gravitySensor == null) {
                    // No gravity sensor: estimate it with a low-pass filter on the accelerometer.
                    for (i in 0..2) gravity[i] = if (haveGravity) 0.9f * gravity[i] + 0.1f * v[i] else v[i]
                    haveGravity = true
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                gyro[0] = v[0]; gyro[1] = v[1]; gyro[2] = v[2]
                haveGyro = true
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotation, v)
                SensorManager.getOrientation(rotation, orientation)
                heading = MotionMath.headingDeg(orientation[0])
                haveHeading = true
            }
        }
        val now = SystemClock.elapsedRealtimeNanos()
        if (now - lastPublishNs >= 200_000_000L) {
            lastPublishNs = now
            onReading(snapshot())
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun snapshot(): MotionReading {
        val g = haveGravity
        return MotionReading(
            pitchDeg = if (g) MotionMath.pitchDeg(gravity[0], gravity[1], gravity[2]) else null,
            rollDeg = if (g) MotionMath.rollDeg(gravity[0], gravity[1], gravity[2]) else null,
            turnRateDegPerSec = if (g && haveGyro) {
                MotionMath.turnRateDegPerSec(gyro[0], gyro[1], gyro[2], gravity[0], gravity[1], gravity[2])
            } else {
                null
            },
            headingDeg = if (haveHeading) heading else null,
            gravity = if (g) MotionMath.magnitude(gravity[0], gravity[1], gravity[2]) else null,
            gravityEstimated = gravitySensor == null,
            linearAccel = if (g && haveAccel) {
                MotionMath.magnitude(accel[0] - gravity[0], accel[1] - gravity[1], accel[2] - gravity[2])
            } else {
                null
            },
            accelX = if (haveAccel) accel[0] else null,
            accelY = if (haveAccel) accel[1] else null,
            accelZ = if (haveAccel) accel[2] else null,
            gyroDegPerSec = if (haveGyro) MotionMath.magnitude(gyro[0], gyro[1], gyro[2]) * 57.29578f else null,
        )
    }
}
