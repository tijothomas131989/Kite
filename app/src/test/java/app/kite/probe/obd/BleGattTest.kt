package app.kite.probe.obd

import app.kite.probe.obd.BleGatt.Characteristic
import app.kite.probe.obd.BleGatt.PROP_INDICATE
import app.kite.probe.obd.BleGatt.PROP_NOTIFY
import app.kite.probe.obd.BleGatt.PROP_READ
import app.kite.probe.obd.BleGatt.PROP_WRITE
import app.kite.probe.obd.BleGatt.PROP_WRITE_NO_RESPONSE
import app.kite.probe.obd.BleGatt.Service
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleGattTest {
    private fun u(short: String) = "0000$short-0000-1000-8000-00805f9b34fb"
    private val generic = Service(u("1800"), listOf(Characteristic(u("2a00"), PROP_READ)))

    @Test fun vgateStyleFff0() {
        val p = BleGatt.choose(listOf(generic, Service(u("fff0"), listOf(
            Characteristic(u("fff1"), PROP_NOTIFY or PROP_READ),
            Characteristic(u("fff2"), PROP_WRITE or PROP_WRITE_NO_RESPONSE),
        ))))!!
        assertEquals(u("fff1"), p.notify)
        assertEquals(u("fff2"), p.write)
        assertEquals(false, p.writeNoResponse)
        assertTrue(p.why.startsWith("known"))
    }

    @Test fun oneCharacteristicForBothWays() {
        val p = BleGatt.choose(listOf(Service(u("ffe0"), listOf(Characteristic(u("ffe1"), PROP_NOTIFY or PROP_WRITE_NO_RESPONSE)))))!!
        assertEquals(p.notify, p.write)
        assertTrue(p.writeNoResponse)
    }

    @Test fun vlinker18f0() {
        val p = BleGatt.choose(listOf(Service(u("18f0"), listOf(
            Characteristic(u("2af0"), PROP_NOTIFY),
            Characteristic(u("2af1"), PROP_WRITE),
        ))))!!
        assertEquals(u("2af1"), p.write)
    }

    @Test fun unknownVendorServiceWithIndicate() {
        val vendor = "e7810a71-73ae-499d-8c15-faa9aef0c3f2"
        val p = BleGatt.choose(listOf(generic, Service(vendor, listOf(
            Characteristic("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f", PROP_INDICATE or PROP_WRITE),
        ))))!!
        assertEquals(vendor, p.service)
        assertTrue(p.indicate)
    }

    /** The service table of the "IOS-Vlink" adapter in the field report of 18 Dec 2026 (Vgate). */
    @Test fun iosVlinkUsesVgateServiceFirstThenTheOthers() {
        val table = listOf(
            generic,
            Service(u("1801"), listOf(Characteristic(u("2a05"), PROP_READ))),
            Service(u("180a"), listOf(Characteristic(u("2a25"), PROP_READ))),
            Service(u("18f0"), listOf(
                Characteristic(u("2af0"), PROP_NOTIFY or PROP_INDICATE),
                Characteristic(u("2af1"), PROP_WRITE or PROP_WRITE_NO_RESPONSE),
            )),
            Service(BleGatt.VGATE_SERVICE, listOf(
                Characteristic(BleGatt.VGATE_DATA, PROP_READ or PROP_WRITE or PROP_WRITE_NO_RESPONSE or PROP_NOTIFY or PROP_INDICATE),
            )),
            Service(u("ff12"), listOf(
                Characteristic(u("ff14"), PROP_NOTIFY),
                Characteristic(u("ff15"), PROP_READ or PROP_WRITE_NO_RESPONSE),
            )),
        )
        val c = BleGatt.candidates(table)
        assertEquals(3, c.size)
        assertEquals(BleGatt.VGATE_SERVICE, c[0].service)
        assertEquals(BleGatt.VGATE_DATA, c[0].notify)
        assertEquals(BleGatt.VGATE_DATA, c[0].write)
        assertEquals(false, c[0].indicate)
        assertTrue(c[0].canWriteNoResponse)
        assertEquals(u("2af1"), c[1].write)
        assertEquals(u("ff15"), c[2].write)
        assertTrue(c[2].writeNoResponse)
        assertEquals(c[0], BleGatt.choose(table))
    }

    @Test fun nothingUsable() {
        assertNull(BleGatt.choose(listOf(generic, Service(u("180f"), listOf(Characteristic(u("2a19"), PROP_READ or PROP_NOTIFY))))))
    }

    @Test fun chunksFitThePacketSize() {
        val c = BleGatt.chunks("0100 0D 0C\r".toByteArray(), 4)
        assertEquals(3, c.size)
        assertArrayEquals("0100".toByteArray(), c[0])
        assertArrayEquals("0C\r".toByteArray(), c[2])
        assertEquals(0, BleGatt.chunks(ByteArray(0), 20).size)
    }

    @Test fun byteQueueKeepsOrderAndDropsOldestWhenFull() {
        val q = ByteQueue(8)
        q.put("41 0C".toByteArray())
        q.put(" 1A".toByteArray())
        val out = ByteArray(5)
        assertEquals(5, q.take(out))
        assertArrayEquals("41 0C".toByteArray(), out)
        assertEquals(3, q.available())
        q.put("ABCDEFGH".toByteArray()) // overflow: keeps the newest 8
        val all = ByteArray(16)
        assertEquals(8, q.take(all))
        assertArrayEquals("ABCDEFGH".toByteArray(), all.copyOf(8))
    }
}
