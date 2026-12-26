package app.kite.probe.obd

import app.kite.probe.domain.usecase.PidGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PidGridTest {
    @Test fun fourBlocksEvenWhenTheCarOffersFew() {
        val b = PidGrid.blocks(setOf(0x04, 0x05, 0x0C, 0x0D, 0x20))
        assertEquals(listOf(0x00, 0x20, 0x40, 0x60), b.map { it.base })
        assertEquals("01–20", b[0].range)
        assertEquals("61–80", b[3].range)
        assertEquals(32, b[0].pids.size)
        // 0x20 is the "next block" marker, not a value.
        assertEquals(listOf(0x04, 0x05, 0x0C, 0x0D), b[0].offered)
        assertEquals(0, b[1].offered.size)
    }

    @Test fun laterBlocksAppearWhenOffered() {
        val b = PidGrid.blocks(setOf(0x0C, 0x8E, 0xA6))
        assertEquals(listOf(0x00, 0x20, 0x40, 0x60, 0x80, 0xA0), b.map { it.base })
        assertEquals(listOf(0x8E), b[4].offered)
        assertEquals("A1–C0", b[5].range)
        assertEquals(listOf(0xA6), b[5].offered)
    }

    @Test fun parseRequests() {
        assertEquals(0x0C, PidGrid.parse("010C"))
        assertEquals(0xA6, PidGrid.parse("01A6"))
        assertNull(PidGrid.parse("0902"))
        assertNull(PidGrid.parse("01"))
    }
}
