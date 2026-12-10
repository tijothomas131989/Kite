package app.kite.probe.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdDecodeTest {

    private fun value(reply: String): Double {
        val lines = (ElmReply.parse("01", reply) as ElmReply.Lines).lines
        val (pid, data) = ObdDecode.mode01(lines).entries.first()
        return Pids[pid]!!.decode(data)
    }

    @Test
    fun skillTestVectors() {
        assertEquals(1726.0, value("41 0C 1A F8"), 0.001)
        assertEquals(60.0, value("41 0D 3C"), 0.001)
        assertEquals(83.0, value("41 05 7B"), 0.001)
        assertEquals(50.2, value("41 11 80"), 0.05)
        assertEquals(14.5, value("41 42 38 A4"), 0.001)
        assertEquals(100.0, value("41 0B 64"), 0.001)
        assertEquals(500.0, value("41 31 01 F4"), 0.001)
    }

    @Test
    fun spacesRemovedEchoAndSearching() {
        assertEquals(1726.0, value("410C1AF8"), 0.001)
        assertEquals(1726.0, value("010C\r410C1AF8\r\r>"), 0.001)
        assertEquals(60.0, value("SEARCHING...\r41 0D 3C\r\r>"), 0.001)
    }

    @Test
    fun supportedBitmap() {
        val data = ObdDecode.mode01(listOf("41 00 BE 3F A8 13"))[0x00]!!
        val expected = setOf(0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x15, 0x1C, 0x1F, 0x20)
        assertEquals(expected, ObdDecode.supportedPids(0x00, data))
    }

    @Test
    fun monitorStatus() {
        val on = ObdDecode.mode01(listOf("41 01 83 07 65 04"))[0x01]!!
        assertEquals(Pair(true, 3), ObdDecode.monitorStatus(on))
        val off = ObdDecode.mode01(listOf("41 01 00 07 65 04"))[0x01]!!
        assertEquals(Pair(false, 0), ObdDecode.monitorStatus(off))
    }

    @Test
    fun noDataAndErrors() {
        assertEquals(ElmReply.NoData, ElmReply.parse("012F", "NO DATA\r\r>"))
        assertTrue(ElmReply.parse("0100", "SEARCHING...\rUNABLE TO CONNECT\r\r>") is ElmReply.Error)
        assertTrue(ElmReply.parse("0100", "BUS INIT: ERROR\r>") is ElmReply.Error)
        assertTrue(ElmReply.parse("0100", "?\r>") is ElmReply.Error)
        assertTrue(ElmReply.parse("0100", "STOPPED\r>") is ElmReply.Error)
        assertTrue(ElmReply.parse("0100", ">") is ElmReply.Error)
    }

    @Test
    fun wrongPidIsIgnored() {
        val data = ObdDecode.mode01(listOf("41 0D 3C"))
        assertNull(data[0x0C])
    }

    @Test
    fun multiPidAndMultiEcu() {
        val d = ObdDecode.mode01(listOf("410C1AF80D3C1180"))
        assertEquals(1726.0, Pids[0x0C]!!.decode(d[0x0C]!!), 0.001)
        assertEquals(60.0, Pids[0x0D]!!.decode(d[0x0D]!!), 0.001)
        assertEquals(50.2, Pids[0x11]!!.decode(d[0x11]!!), 0.05)
        // Two ECUs answer: the first wins.
        val two = ObdDecode.mode01(listOf("41 05 7B", "41 05 80"))
        assertEquals(83.0, Pids[0x05]!!.decode(two[0x05]!!), 0.001)
        // A multi-PID reply split over CAN frames.
        val framed = ObdDecode.mode01(listOf("00A", "0:410C1AF80D3C", "1:11800000000000"))
        assertEquals(60.0, Pids[0x0D]!!.decode(framed[0x0D]!!), 0.001)
        assertEquals(50.2, Pids[0x11]!!.decode(framed[0x11]!!), 0.05)
    }

    @Test
    fun faultCodes() {
        assertEquals("P0133", ObdDecode.dtc(0x01, 0x33))
        assertEquals("U0123", ObdDecode.dtc(0xC1, 0x23))
        assertEquals("C0220", ObdDecode.dtc(0x42, 0x20))
        assertEquals("B1A2F", ObdDecode.dtc(0x9A, 0x2F))
        assertEquals(listOf("P0133", "P0420"), ObdDecode.faultCodes(listOf("430201330420"), isCan = true))
        assertEquals(emptyList<String>(), ObdDecode.faultCodes(listOf("4300"), isCan = true))
        assertEquals(listOf("P0133", "P0300"), ObdDecode.faultCodes(listOf("43 01 33 03 00 00 00"), isCan = false))
    }

    @Test
    fun vinCanAndOlderProtocols() {
        val can = listOf("014", "0:490201314434", "1:47503030523535", "2:42313233343536")
        assertEquals("1D4GP00R55B123456", ObdDecode.vin(can))
        val legacy = listOf(
            "49 02 01 00 00 00 31", "49 02 02 44 34 47 50", "49 02 03 30 30 52 35",
            "49 02 04 35 42 31 32", "49 02 05 33 34 35 36",
        )
        assertEquals("1D4GP00R55B123456", ObdDecode.vin(legacy))
        assertNull(ObdDecode.vin(listOf("49 02 01 00 00 00 31")))
    }

    @Test
    fun adapterTexts() {
        assertEquals(12.6, ObdDecode.voltage("12.6V")!!, 0.001)
        assertNull(ObdDecode.voltage("?"))
        assertTrue(ObdDecode.isCan("A6"))
        assertTrue(ObdDecode.isCan("6"))
        assertFalse(ObdDecode.isCan("3"))
        assertFalse(ObdDecode.isCan("A5"))
    }
}
