package app.kite.probe.core

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.sqrt

// Pure helpers for CPU, sensor, input and motion readings. No Android imports, unit tested.

object CpuCores {
    // Arm Ltd. (implementer 0x41) part numbers, from Arm's technical reference manuals.
    private val ARM = mapOf(
        0xc07 to "Cortex-A7", 0xc09 to "Cortex-A9", 0xc0e to "Cortex-A17", 0xc0f to "Cortex-A15",
        0xd03 to "Cortex-A53", 0xd04 to "Cortex-A35", 0xd05 to "Cortex-A55", 0xd07 to "Cortex-A57",
        0xd08 to "Cortex-A72", 0xd09 to "Cortex-A73", 0xd0a to "Cortex-A75", 0xd0b to "Cortex-A76",
        0xd0d to "Cortex-A77", 0xd41 to "Cortex-A78", 0xd44 to "Cortex-X1", 0xd46 to "Cortex-A510",
        0xd47 to "Cortex-A710", 0xd48 to "Cortex-X2", 0xd4b to "Cortex-A78C", 0xd4d to "Cortex-A715",
        0xd4e to "Cortex-X3", 0xd80 to "Cortex-A520", 0xd81 to "Cortex-A720", 0xd82 to "Cortex-X4",
    )

    /** One name per processor block in /proc/cpuinfo, in order. Unknown parts keep their raw ids. */
    fun perCore(cpuinfo: String): List<String> {
        val out = ArrayList<String>()
        var implementer: Int? = null
        var part: Int? = null
        fun flush() {
            if (part != null) out += name(implementer, part!!)
            implementer = null
            part = null
        }
        for (raw in cpuinfo.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("processor") -> flush()
                line.startsWith("CPU implementer") -> implementer = hex(line)
                line.startsWith("CPU part") -> part = hex(line)
            }
        }
        flush()
        return out
    }

    /** ["Cortex-A55", "Cortex-A55", "Cortex-A76"] to ["2x Cortex-A55", "1x Cortex-A76"], first-seen order. */
    fun summary(perCore: List<String>): List<String> =
        perCore.groupingBy { it }.eachCount().map { (name, n) -> "${n}x $name" }

    /** The "Features" (arm64) or "flags" (x86) line, split into words. */
    fun features(cpuinfo: String): List<String> =
        cpuinfo.lineSequence()
            .map { it.trim() }
            .firstOrNull { (it.startsWith("Features") || it.startsWith("flags")) && it.contains(':') }
            ?.substringAfter(':')
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    private fun name(implementer: Int?, part: Int): String =
        if (implementer == 0x41) ARM[part] ?: "Arm part 0x%03x".format(Locale.ROOT, part)
        else "implementer 0x%02x part 0x%03x".format(Locale.ROOT, implementer ?: 0, part)

    private fun hex(line: String): Int? =
        line.substringAfter(':').trim().removePrefix("0x").toIntOrNull(16)
}

object SensorNames {
    /** "android.sensor.accelerometer" to "accelerometer". Vendor types keep their full name. */
    fun shortType(stringType: String?, typeId: Int): String {
        val t = stringType?.takeIf { it.isNotBlank() } ?: return "type $typeId"
        return t.removePrefix("android.sensor.")
    }

    /** Sensor.REPORTING_MODE_*: 0 continuous, 1 on change, 2 one shot, 3 special trigger. */
    fun reportingMode(mode: Int): String = when (mode) {
        0 -> "continuous"
        1 -> "on_change"
        2 -> "one_shot"
        3 -> "special"
        else -> "unknown ($mode)"
    }
}

object InputNames {
    // InputDevice.SOURCE_* values. A source matches when all its bits are set.
    private val SOURCES = listOf(
        0x00001002 to "touchscreen",
        0x00002002 to "mouse",
        0x00004002 to "stylus",
        0x00100008 to "touchpad",
        0x00200000 to "touch navigation",
        0x00400000 to "rotary encoder",
        0x00000101 to "keyboard",
        0x00000201 to "dpad",
        0x00000401 to "gamepad",
        0x01000010 to "joystick",
        0x00010004 to "trackball",
        0x00020004 to "mouse (relative)",
        0x02000001 to "hdmi (cec)",
        0x04000000 to "sensor",
    )

    fun sources(bits: Int): List<String> =
        SOURCES.filter { (mask, _) -> bits and mask == mask }.map { it.second }

    /** InputDevice.KEYBOARD_TYPE_*. */
    fun keyboardType(type: Int): String = when (type) {
        0 -> "none"
        1 -> "non_alphabetic"
        2 -> "alphabetic"
        else -> "unknown ($type)"
    }
}

/**
 * Motion maths for Android sensor axes: x to the right of the screen, y up the
 * screen, z out of the screen. A gravity reading points up: flat on a table it
 * reads about (0, 0, 9.81).
 */
object MotionMath {
    private const val RAD_TO_DEG = (180.0 / Math.PI).toFloat()

    /** Forward/back tilt in degrees: 0 lying flat, 90 standing upright (portrait). */
    fun pitchDeg(gx: Float, gy: Float, gz: Float): Float = atan2(gy, gz) * RAD_TO_DEG

    /** Side tilt in degrees: 0 level, positive when the right edge is lower. */
    fun rollDeg(gx: Float, gy: Float, gz: Float): Float = atan2(-gx, sqrt(gy * gy + gz * gz)) * RAD_TO_DEG

    /**
     * Turn rate around the vertical in degrees per second, whatever way the
     * tablet is mounted: the gyroscope projected on the gravity direction.
     * Positive is a left turn (counter-clockwise seen from above).
     */
    fun turnRateDegPerSec(wx: Float, wy: Float, wz: Float, gx: Float, gy: Float, gz: Float): Float {
        val g = sqrt(gx * gx + gy * gy + gz * gz)
        if (g < 1e-3f) return 0f
        return (wx * gx + wy * gy + wz * gz) / g * RAD_TO_DEG
    }

    /** Azimuth in radians (-pi..pi, from SensorManager.getOrientation) to a compass heading 0..360. */
    fun headingDeg(azimuthRad: Float): Float {
        val d = azimuthRad * RAD_TO_DEG
        return if (d < 0f) d + 360f else d
    }

    fun magnitude(x: Float, y: Float, z: Float): Float = sqrt(x * x + y * y + z * z)
}

/** Plain-words description of the touch screen from the system features, best first. */
object TouchFeatures {
    fun describe(jazzhand: Boolean, distinct: Boolean, multitouch: Boolean, touchscreen: Boolean, faketouch: Boolean): String = when {
        jazzhand -> "multi-touch, 5 or more points"
        distinct -> "multi-touch, 2 or more independent points"
        multitouch -> "multi-touch, 2 points"
        touchscreen -> "single touch"
        faketouch -> "no real touch screen (emulated touch only)"
        else -> "no touch screen"
    }
}
