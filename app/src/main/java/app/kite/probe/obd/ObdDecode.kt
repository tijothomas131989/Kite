package app.kite.probe.obd

/** Turns ELM327 reply lines into bytes, PID values, fault codes and the VIN. Pure Kotlin. */
object ObdDecode {

    /** "41 0C 1A F8", "410C1AF8" or "0:410C1AF8" to bytes. Null if the line is not hex. */
    fun hexBytes(line: String): IntArray? {
        var s = line.filterNot { it.isWhitespace() }
        val colon = s.indexOf(':')
        if (colon in 1..2) s = s.substring(colon + 1)
        if (s.isEmpty() || s.length % 2 != 0) return null
        val out = IntArray(s.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = hi * 16 + lo
        }
        return out
    }

    /**
     * Groups lines into whole messages. A CAN multi-frame reply arrives as a
     * length line ("014") and then numbered frames ("0:...", "1:..."); those are
     * joined. Every other line is a message of its own.
     */
    fun messages(lines: List<String>): List<IntArray> {
        val out = ArrayList<IntArray>()
        var frame: ArrayList<Int>? = null
        for (raw in lines) {
            val line = raw.filterNot { it.isWhitespace() }
            val isLength = line.length == 3 && line.all { Character.digit(it, 16) >= 0 }
            val isFrame = line.length > 2 && line[1] == ':' && Character.digit(line[0], 16) >= 0
            when {
                isLength -> {
                    frame?.let { out += it.toIntArray() }
                    frame = ArrayList()
                }
                isFrame && frame != null -> hexBytes(line)?.let { b -> b.forEach { frame!!.add(it) } }
                else -> {
                    frame?.let { out += it.toIntArray() }
                    frame = null
                    hexBytes(line)?.let { out += it }
                }
            }
        }
        frame?.let { out += it.toIntArray() }
        return out
    }

    /**
     * Mode 01 reply to PID data, for one or several PIDs per request. The first
     * ECU to answer a PID wins. Stops at a PID whose length is unknown.
     */
    fun mode01(lines: List<String>): Map<Int, IntArray> {
        val out = LinkedHashMap<Int, IntArray>()
        for (msg in messages(lines)) {
            if (msg.isEmpty() || msg[0] != 0x41) continue
            var i = 1
            while (i < msg.size) {
                val pid = msg[i]
                val n = Pids.dataBytes(pid) ?: break
                if (i + 1 + n > msg.size) break
                if (pid !in out) out[pid] = msg.copyOfRange(i + 1, i + 1 + n)
                i += 1 + n
            }
        }
        return out
    }

    /** One supported-PID bitmap (reply to 0100, 0120...): the PIDs it marks as supported. */
    fun supportedPids(base: Int, data: IntArray): Set<Int> {
        val out = LinkedHashSet<Int>()
        for (byte in 0 until 4) {
            for (bit in 0 until 8) {
                if (data[byte] and (0x80 shr bit) != 0) out += base + byte * 8 + bit + 1
            }
        }
        return out
    }

    /** PID 01 (monitor status): check-engine light on, and the number of stored codes. */
    fun monitorStatus(data: IntArray): Pair<Boolean, Int> = Pair(data[0] and 0x80 != 0, data[0] and 0x7F)

    /**
     * Mode 03 reply to fault codes such as "P0133". On CAN the byte after 0x43 is
     * the number of codes; on older protocols each line holds three codes padded with zeros.
     */
    fun faultCodes(lines: List<String>, isCan: Boolean): List<String> {
        val out = ArrayList<String>()
        for (msg in messages(lines)) {
            if (msg.isEmpty() || msg[0] != 0x43) continue
            var i = if (isCan) 2 else 1
            while (i + 1 < msg.size) {
                val a = msg[i]
                val b = msg[i + 1]
                if (a != 0 || b != 0) out += dtc(a, b)
                i += 2
            }
        }
        return out.distinct()
    }

    fun dtc(a: Int, b: Int): String {
        val letter = "PCBU"[(a shr 6) and 3]
        val digits = "0123456789ABCDEF"
        return "$letter${(a shr 4) and 3}${digits[a and 0xF]}${Pids.hex2(b)}"
    }

    /** Mode 09 PID 02 reply to the 17-character VIN, or null if it does not look like one. */
    fun vin(lines: List<String>): String? {
        val chars = StringBuilder()
        for (msg in messages(lines)) {
            if (msg.size < 4 || msg[0] != 0x49 || msg[1] != 0x02) continue
            for (i in 3 until msg.size) {
                val c = msg[i].toChar()
                if (c in '0'..'9' || c in 'A'..'Z') chars.append(c)
            }
        }
        return if (chars.length >= 17) chars.substring(chars.length - 17) else null
    }

    /** "12.6V" to 12.6. */
    fun voltage(text: String): Double? = text.trim().removeSuffix("V").removeSuffix("v").toDoubleOrNull()

    /** ATDPN reply ("A6", "6", "3") to whether the car talks CAN (protocols 6 to C). */
    fun isCan(protocolNumber: String): Boolean {
        val p = protocolNumber.trim().uppercase().removePrefix("A")
        return p.length == 1 && p[0] in "6789ABC"
    }
}
