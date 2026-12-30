package app.kite.probe.obd

import app.kite.probe.obd.usb.UsbChip
import app.kite.probe.obd.usb.UsbSerialRules
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbSerialRulesTest {
    @Test
    fun chips() {
        assertEquals(UsbChip.FTDI, UsbSerialRules.chipFor(0x0403, 0x6001, false))
        assertEquals(UsbChip.CH34X, UsbSerialRules.chipFor(0x1A86, 0x7523, false))
        assertEquals("CH9102 is a standard CDC device", UsbChip.CDC, UsbSerialRules.chipFor(0x1A86, 0x55D4, true))
        assertEquals(UsbChip.CP210X, UsbSerialRules.chipFor(0x10C4, 0xEA60, false))
        assertEquals(UsbChip.PL2303, UsbSerialRules.chipFor(0x067B, 0x2303, false))
        assertNull("PL2303 HXN is another protocol", UsbSerialRules.chipFor(0x067B, 0x23A3, false))
        assertNull("a USB camera is not a serial port", UsbSerialRules.chipFor(0x046D, 0x0825, false))
        assertEquals(UsbChip.CDC, UsbSerialRules.chipFor(0x2341, 0x0043, true))
        assertEquals("1A86:7523", UsbSerialRules.ids(0x1A86, 0x7523))
    }

    /** Known values from FTDI's application note AN232B-05 and common drivers. */
    @Test
    fun ftdiDivisors() {
        assertEquals(0x4138, UsbSerialRules.ftdiDivisor(9_600))
        assertEquals(0xC04E, UsbSerialRules.ftdiDivisor(38_400))
        assertEquals(0x001A, UsbSerialRules.ftdiDivisor(115_200))
        assertEquals(0x0000, UsbSerialRules.ftdiDivisor(3_000_000))
    }

    @Test
    fun ftdiStatusBytesAreDropped() {
        // Two 8-byte packets (small for the test): [status status d d d d d d] then [status status d d] .
        val src = byteArrayOf(0x31, 0x60, 'E'.code.toByte(), 'L'.code.toByte(), 'M'.code.toByte(), '3'.code.toByte(), '2'.code.toByte(), '7'.code.toByte(),
            0x31, 0x60, '\r'.code.toByte(), '>'.code.toByte())
        val dst = ByteArray(32)
        val n = UsbSerialRules.ftdiStrip(src, src.size, 8, dst)
        assertEquals("ELM327\r>", String(dst, 0, n, Charsets.US_ASCII))
        assertEquals("an empty poll is only status bytes", 0, UsbSerialRules.ftdiStrip(byteArrayOf(0x31, 0x60), 2, 64, dst))
    }

    @Test
    fun ch34xSpeeds() {
        assertEquals(0x6483 to 0x18, UsbSerialRules.ch34xBaud(38_400))
        assertEquals(0xCC83 to 0x08, UsbSerialRules.ch34xBaud(115_200))
        // 9600: factor 159647 > 0xFFF0, so one step down: divisor 2, factor 19956.
        assertEquals(0xB282 to 0x0C, UsbSerialRules.ch34xBaud(9_600))
    }

    @Test
    fun lineCodingBytes() {
        assertArrayEquals(byteArrayOf(0x00, 0x96.toByte(), 0x00, 0x00, 0, 0, 8), UsbSerialRules.lineCoding(38_400))
        assertArrayEquals(byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00), UsbSerialRules.cp210xBaud(115_200))
    }

    @Test
    fun elmAnswers() {
        assertTrue(UsbSerialRules.looksLikeElm("ATI\rELM327 v1.5\r\r>"))
        assertTrue(UsbSerialRules.looksLikeElm("STN1110 v4.2"))
        assertFalse(UsbSerialRules.looksLikeElm("?\r>"))
        assertFalse(UsbSerialRules.looksLikeElm(""))
    }
}
