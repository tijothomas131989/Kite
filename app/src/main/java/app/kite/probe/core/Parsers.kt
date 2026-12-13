package app.kite.probe.core

import kotlin.math.roundToInt

// Small pure helpers for device readings. No Android imports, unit tested.

object CpuInfo {
    /** The value of the "Hardware" line in /proc/cpuinfo, often the chip name on older Android. */
    fun hardwareLine(cpuinfo: String): String? =
        cpuinfo.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("Hardware") && it.contains(':') }
            ?.substringAfter(':')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /** Counts CPUs in a kernel range list such as "0-7" or "0-3,6-7". Null if it cannot be read. */
    fun countCpus(rangeList: String): Int? {
        val text = rangeList.trim()
        if (text.isEmpty()) return null
        var count = 0
        for (part in text.split(',')) {
            val p = part.trim()
            val dash = p.indexOf('-')
            if (dash < 0) {
                p.toIntOrNull() ?: return null
                count += 1
            } else {
                val lo = p.substring(0, dash).toIntOrNull() ?: return null
                val hi = p.substring(dash + 1).toIntOrNull() ?: return null
                if (hi < lo) return null
                count += hi - lo + 1
            }
        }
        return count
    }

    /** "1800000" (kHz, as in cpuinfo_max_freq) to 1800 MHz. */
    fun khzToMhz(text: String): Int? = text.trim().toLongOrNull()?.takeIf { it > 0 }?.let { (it / 1000).toInt() }
}

object Versions {
    /** ConfigurationInfo.reqGlEsVersion (0x00030002) to "3.2". */
    fun glesFromReq(req: Int): String? =
        if (req <= 0) null else "${req ushr 16}.${req and 0xffff}"

    /** Vulkan packed version (as in android.hardware.vulkan.version) to "1.1.0". */
    fun vulkan(packed: Int): String? =
        if (packed <= 0) null else "${packed ushr 22}.${(packed ushr 12) and 0x3ff}.${packed and 0xfff}"
}

object Thermal {
    /** PowerManager.THERMAL_STATUS_* to a word. */
    fun name(status: Int): String = when (status) {
        0 -> "none"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> "unknown ($status)"
    }
}

object BatteryMath {
    /** Level and scale from ACTION_BATTERY_CHANGED to a whole percent. Null if missing. */
    fun percent(level: Int, scale: Int): Int? =
        if (level < 0 || scale <= 0) null else (level * 100f / scale).roundToInt()

    /** BatteryManager.BATTERY_STATUS_*: 2 = charging, 5 = full. Null if unknown (-1 or 1). */
    fun charging(status: Int): Boolean? = when (status) {
        2, 5 -> true
        3, 4 -> false
        else -> null
    }
}

object RefreshRate {
    /** 60.000004 to 60.0: one decimal is enough for refresh rates. */
    fun roundRate(hz: Float): Float = (hz * 10f).roundToInt() / 10f
}

object CodecNames {
    /** Used only below Android 10, where the system does not say if a codec is hardware. */
    fun looksSoftware(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") ||
            n.startsWith("omx.ffmpeg.") || n.startsWith("c2.ffmpeg.") || n.contains(".sw.")
    }

    /** A short, readable name for a video MIME type. */
    fun shortMime(mime: String): String = when (mime.lowercase()) {
        "video/avc" -> "AVC (H.264)"
        "video/hevc" -> "HEVC (H.265)"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/mp4v-es" -> "MPEG-4"
        "video/3gpp" -> "H.263"
        "video/mpeg2" -> "MPEG-2"
        "video/dolby-vision" -> "Dolby Vision"
        else -> mime
    }

    /** The codecs worth a concurrent-instance test: the ones R1 may record or play with. */
    fun worthInstanceTest(mime: String): Boolean =
        mime.lowercase() in setOf("video/avc", "video/hevc", "video/av01")

    /** Secure (DRM) decoders cannot open without protected content: skip them in the instance test. */
    fun isSecure(name: String): Boolean = name.lowercase().endsWith(".secure")
}

object Show {
    const val NOT_AVAILABLE = "not available"

    /** Text for one value on screen. Null is "not available", never a made-up default. */
    fun value(v: Any?): String = when (v) {
        null -> NOT_AVAILABLE
        is Boolean -> if (v) "yes" else "no"
        is Collection<*> -> if (v.isEmpty()) "none reported" else v.joinToString(", ")
        is String -> v.ifBlank { NOT_AVAILABLE }
        else -> v.toString()
    }

    /** "3712 MB", or "not available". */
    fun mb(v: Long?): String = if (v == null) NOT_AVAILABLE else "$v MB"
}
