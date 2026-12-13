package app.kite.probe.obd

/** One Mode 01 PID: how many data bytes it has and how to turn them into a number. */
class Pid(
    val pid: Int,
    val key: String,
    val label: String,
    val unit: String,
    val bytes: Int,
    val decode: (IntArray) -> Double,
)

/** Mode 01 PIDs Kite knows. Formulas from SAE J1979; test vectors in the obd-elm327 skill. */
object Pids {
    private fun ab(d: IntArray) = d[0] * 256.0 + d[1]

    val ALL: List<Pid> = listOf(
        Pid(0x01, "monitor", "Check-engine light", "", 4) { d -> if (d[0] and 0x80 != 0) 1.0 else 0.0 },
        Pid(0x04, "load", "Engine load", "%", 1) { d -> d[0] * 100.0 / 255 },
        Pid(0x05, "coolant", "Coolant", "°C", 1) { d -> d[0] - 40.0 },
        Pid(0x06, "stft", "Short fuel trim", "%", 1) { d -> d[0] / 1.28 - 100 },
        Pid(0x07, "ltft", "Long fuel trim", "%", 1) { d -> d[0] / 1.28 - 100 },
        Pid(0x0A, "fuelPressure", "Fuel pressure", "kPa", 1) { d -> d[0] * 3.0 },
        Pid(0x0B, "map", "Manifold pressure", "kPa", 1) { d -> d[0].toDouble() },
        Pid(0x0C, "rpm", "Engine speed", "rpm", 2) { d -> ab(d) / 4 },
        Pid(0x0D, "speed", "Vehicle speed", "km/h", 1) { d -> d[0].toDouble() },
        Pid(0x0E, "timing", "Timing advance", "°", 1) { d -> d[0] / 2.0 - 64 },
        Pid(0x0F, "iat", "Intake air", "°C", 1) { d -> d[0] - 40.0 },
        Pid(0x10, "maf", "Air flow", "g/s", 2) { d -> ab(d) / 100 },
        Pid(0x11, "throttle", "Throttle", "%", 1) { d -> d[0] * 100.0 / 255 },
        Pid(0x1C, "obdStandard", "OBD standard", "", 1) { d -> d[0].toDouble() },
        Pid(0x1F, "runTime", "Run time", "s", 2) { d -> ab(d) },
        Pid(0x21, "distanceMil", "Distance with light on", "km", 2) { d -> ab(d) },
        Pid(0x2F, "fuelLevel", "Fuel level", "%", 1) { d -> d[0] * 100.0 / 255 },
        Pid(0x31, "distanceCleared", "Distance since codes cleared", "km", 2) { d -> ab(d) },
        Pid(0x33, "baro", "Barometric pressure", "kPa", 1) { d -> d[0].toDouble() },
        Pid(0x42, "voltage", "Module voltage", "V", 2) { d -> ab(d) / 1000 },
        Pid(0x46, "ambient", "Ambient air", "°C", 1) { d -> d[0] - 40.0 },
        Pid(0x51, "fuelType", "Fuel type", "", 1) { d -> d[0].toDouble() },
        Pid(0x5C, "oilTemp", "Oil temperature", "°C", 1) { d -> d[0] - 40.0 },
        Pid(0x5E, "fuelRate", "Fuel rate", "L/h", 2) { d -> ab(d) / 20 },
        Pid(0xA6, "odometer", "Odometer", "km", 4) { d ->
            ((d[0].toLong() shl 24) or (d[1].toLong() shl 16) or (d[2].toLong() shl 8) or d[3].toLong()) / 10.0
        },
    )

    private val BY_PID: Array<Pid?> = arrayOfNulls<Pid>(256).also { arr -> ALL.forEach { arr[it.pid] = it } }

    operator fun get(pid: Int): Pid? = if (pid in 0..255) BY_PID[pid] else null

    /** Data length for a PID in a reply, including the supported-PID bitmaps. Null if unknown. */
    fun dataBytes(pid: Int): Int? = when {
        pid % 0x20 == 0 && pid <= 0xC0 -> 4
        else -> get(pid)?.bytes
    }

    /** Request text for a PID: 0x0C to "010C". */
    fun request(pid: Int): String = "01" + hex2(pid)

    fun hex2(v: Int): String {
        val digits = "0123456789ABCDEF"
        return "" + digits[(v shr 4) and 0xF] + digits[v and 0xF]
    }
}
