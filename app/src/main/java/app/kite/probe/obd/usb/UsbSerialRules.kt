package app.kite.probe.obd.usb

/** The USB-to-serial chips found in ELM327 cable adapters (plan 2.10, D65). */
enum class UsbChip(val label: String) {
    FTDI("FTDI"),
    CH34X("CH340/CH341"),
    CP210X("Silicon Labs CP210x"),
    PL2303("Prolific PL2303"),
    CDC("USB serial (CDC-ACM)"),
}

/**
 * Pure rules for Kite's own small USB serial driver (D65): which chip a device
 * is, and the bytes each chip needs for the line speed. No Android here, so the
 * maths is unit-tested; [UsbTransport] does the USB calls.
 */
object UsbSerialRules {
    /** Speeds to try, most common first: ELM327 cable adapters ship at 38400, some at 115200 or 9600. */
    val BAUDS = intArrayOf(38_400, 115_200, 9_600, 230_400, 57_600)

    private val CH34X_PIDS = setOf(0x7523, 0x5523, 0x7522)
    private val CP210X_PIDS = setOf(0xEA60, 0xEA61, 0xEA63, 0xEA70, 0xEA71, 0xEA7A, 0xEA7B)

    /**
     * The chip for a vendor and product id. [hasCdcData] is true when the device has a
     * CDC data interface (class 0x0A), which any standard USB serial device has.
     * Newer PL2303 types (HXN, product 0x23A3 and up) speak another protocol: not supported.
     */
    fun chipFor(vendorId: Int, productId: Int, hasCdcData: Boolean): UsbChip? = when {
        vendorId == 0x0403 -> UsbChip.FTDI
        vendorId == 0x1A86 && productId in CH34X_PIDS -> UsbChip.CH34X
        vendorId == 0x10C4 && productId in CP210X_PIDS -> UsbChip.CP210X
        vendorId == 0x067B && productId == 0x2303 -> UsbChip.PL2303
        hasCdcData -> UsbChip.CDC
        else -> null
    }

    /**
     * FTDI baud divisor: 3 MHz over the speed, in eighths, with the chip's odd
     * order of the fraction codes. Returns the 17-bit value; the low 16 bits go in
     * wValue and bit 16 in wIndex. 9600 -> 0x4138, 38400 -> 0xC04E, 115200 -> 0x1A.
     */
    fun ftdiDivisor(baud: Int): Int {
        require(baud in 300..3_000_000)
        val eighths = (3_000_000L * 8 + baud / 2) / baud
        // Divisor 0 means 3 MHz and 1 means 2 MHz on these chips (special cases).
        if (eighths < 12) return 0
        if (eighths < 16) return 1
        val whole = (eighths shr 3).toInt()
        val frac = (eighths and 7).toInt()
        val code = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)[frac]
        return whole or (code shl 14)
    }

    /**
     * FTDI sends 2 status bytes at the start of every USB packet, data or not.
     * Copies only the data bytes of [src] (length [length], packets of [maxPacket]) into [dst].
     */
    fun ftdiStrip(src: ByteArray, length: Int, maxPacket: Int, dst: ByteArray): Int {
        var out = 0
        var p = 0
        while (p < length) {
            val end = minOf(p + maxPacket, length)
            var i = p + 2
            while (i < end && out < dst.size) {
                dst[out++] = src[i]
                i++
            }
            p = end
        }
        return out
    }

    /**
     * CH340/CH341 speed registers: (value for register 0x1312, value for 0x0F2C).
     * Bit 7 of the first keeps the chip from waiting for a full buffer.
     */
    fun ch34xBaud(baud: Int): Pair<Int, Int> {
        var factor = 1_532_620_800L / baud
        var divisor = 3
        while (factor > 0xFFF0 && divisor > 0) {
            factor = factor shr 3
            divisor--
        }
        require(factor <= 0xFFF0) { "speed $baud not possible on CH34x" }
        factor = 0x10000 - factor
        return ((factor and 0xFF00).toInt() or divisor or 0x80) to (factor and 0xFF).toInt()
    }

    /** CDC SET_LINE_CODING (also PL2303): speed little-endian, 1 stop bit, no parity, 8 data bits. */
    fun lineCoding(baud: Int): ByteArray = byteArrayOf(
        (baud and 0xFF).toByte(), (baud shr 8 and 0xFF).toByte(), (baud shr 16 and 0xFF).toByte(), (baud shr 24 and 0xFF).toByte(),
        0, 0, 8,
    )

    /** CP210x SET_BAUDRATE data: the speed as 4 bytes, little-endian. */
    fun cp210xBaud(baud: Int): ByteArray = lineCoding(baud).copyOf(4)

    /** True when an answer to ATI came from an ELM327-style adapter. */
    fun looksLikeElm(reply: String): Boolean = reply.contains("ELM", ignoreCase = true) || reply.contains("OBD", ignoreCase = true) || reply.contains("STN", ignoreCase = true)

    /** "1A86:7523" */
    fun ids(vendorId: Int, productId: Int): String = String.format("%04X:%04X", vendorId, productId)
}
