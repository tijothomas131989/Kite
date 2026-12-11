package app.kite.probe.stress

import app.kite.probe.report.Status
import kotlin.math.max
import kotlin.math.roundToLong

/** Pure rules and sums for the stress test. Tested in StressMathTest. */
object StressMath {
    /** Android thermal status: 0 none … 3 severe, 4 critical, 5 emergency, 6 shutdown. */
    const val SEVERE = 3

    /**
     * Why to stop early, or null to carry on. Stops when the tablet says it is
     * severely hot, when its thermal headroom reaches 1.0 (throttling now),
     * when the battery is over 50 °C, or when less than 500 MB is free.
     */
    fun stopReason(thermalStatus: Int?, headroom: Float?, batteryTempC: Float?, freeMb: Long?): String? = when {
        thermalStatus != null && thermalStatus >= SEVERE -> "too hot (Android thermal status ${thermalName(thermalStatus)})"
        headroom != null && !headroom.isNaN() && headroom >= 1f -> "too hot (thermal headroom reached 1.0)"
        batteryTempC != null && batteryTempC > 50f -> "battery over 50 °C"
        freeMb != null && freeMb < 500 -> "storage almost full (${freeMb} MB free)"
        else -> null
    }

    fun thermalName(s: Int): String = when (s) {
        0 -> "none"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> "status $s"
    }

    /** Frames the camera should have given at [targetFps] over [seconds], minus what it gave. Never negative. */
    fun droppedFrames(targetFps: Int, seconds: Double, frames: Long, failed: Long): Long =
        max(0L, (targetFps * seconds).roundToLong() - frames) + failed

    /**
     * Average and slowest per-second write speed in MB/s from cumulative byte
     * counts sampled once a second. The first [warmup] seconds are skipped
     * (encoders start slowly). Null when there are too few samples.
     */
    fun writeSpeed(cumulativeBytes: LongArray, count: Int, warmup: Int = 2): Pair<Double, Double>? {
        if (count - warmup < 2) return null
        var min = Double.MAX_VALUE
        for (i in warmup + 1 until count) {
            val mbps = (cumulativeBytes[i] - cumulativeBytes[i - 1]) / 1e6
            if (mbps < min) min = mbps
        }
        val avg = (cumulativeBytes[count - 1] - cumulativeBytes[warmup]) / 1e6 / (count - 1 - warmup)
        return avg to min
    }

    /**
     * ok: every camera recorded to the end and nothing stopped the test early.
     * partial: some recorded, or it stopped early. failed: none recorded.
     */
    fun status(camerasTried: Int, camerasRecorded: Int, stoppedEarly: Boolean): Status = when {
        camerasTried == 0 || camerasRecorded == 0 -> Status.FAILED
        camerasRecorded < camerasTried || stoppedEarly -> Status.PARTIAL
        else -> Status.OK
    }

    /**
     * Free space to ask for before starting: twice what the recordings will
     * take. Measured 1.0 MB/s for one 1080p camera (SM-A546B); 1.1 used for headroom.
     */
    fun bytesNeeded(cameras: Int, seconds: Int): Long = (2.0 * cameras * 1.1e6 * seconds).toLong()

    /** CPU use of this app in percent of all cores, from CPU and wall milliseconds. */
    fun cpuPercent(cpuMsDelta: Long, wallMsDelta: Long, cores: Int): Float =
        if (wallMsDelta <= 0 || cores <= 0) 0f else (cpuMsDelta * 100f / (wallMsDelta * cores)).coerceIn(0f, 100f)
}
