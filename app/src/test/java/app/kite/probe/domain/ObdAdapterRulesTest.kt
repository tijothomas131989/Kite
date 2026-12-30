package app.kite.probe.domain

import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.repository.BluetoothAdapters
import app.kite.probe.domain.usecase.PairWithAutoPin
import app.kite.probe.domain.usecase.RankAdapters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pretend Bluetooth stack: answers pairing tries from a script. */
class FakeBluetooth(var answers: Map<String, PairOutcome> = emptyMap()) : BluetoothAdapters {
    var status = BtStatus.READY
    val tried = ArrayList<String>()
    var scans = 0
    override fun status() = status
    override val found = MutableStateFlow<List<FoundDevice>>(emptyList())
    override val scanning: StateFlow<Boolean> = MutableStateFlow(false)
    override fun startScan(): String? { scans++; return null }
    override fun stopScan() = Unit
    override suspend fun pair(address: String, pin: String): PairOutcome {
        tried += pin
        return answers[pin] ?: PairOutcome.Failed("wrong PIN")
    }
}

class ObdAdapterRulesTest {
    private fun dev(name: String?, addr: String, kind: BtKind, rssi: Int? = null, bonded: Boolean = false) = FoundDevice(name, addr, kind, rssi, bonded)

    @Test fun adaptersFirstAndDualModeMerged() {
        val list = RankAdapters()(
            listOf(
                dev("Redmi Note 12 Pro+ 5G", "AA", BtKind.CLASSIC, -50, bonded = true),
                dev("Android-Vlink", "BB", BtKind.CLASSIC, -70),
                dev(null, "BB", BtKind.BLE, -65),
                dev("IOS-Vlink", "CC", BtKind.BLE, -60),
                dev(null, "DD", BtKind.BLE, -40),
            ),
        )
        assertEquals(listOf("CC", "BB", "AA", "DD"), list.map { it.address })
        val vlink = list.first { it.address == "BB" }
        assertEquals(BtKind.DUAL, vlink.kind)
        assertEquals("Android-Vlink", vlink.name)
        assertEquals(-65, vlink.rssi)
    }

    @Test fun autoPinTriesTheUsualPinsInOrder() = runTest {
        val bt = FakeBluetooth(mapOf("6789" to PairOutcome.Paired))
        val r = PairWithAutoPin(bt)("BB")
        assertTrue(r.paired)
        assertEquals("6789", r.pin)
        assertEquals(listOf("1234", "0000", "6789"), bt.tried)
    }

    @Test fun autoPinStopsWhenTheAdapterDoesNotAnswer() = runTest {
        val bt = FakeBluetooth(mapOf("1234" to PairOutcome.TimedOut))
        val r = PairWithAutoPin(bt)("BB")
        assertFalse(r.paired)
        assertEquals(listOf("1234"), bt.tried)
        assertTrue(r.advice.contains("ignition"))
    }

    @Test fun autoPinGivesAdviceWhenNoPinWorks() = runTest {
        val r = PairWithAutoPin(FakeBluetooth())("BB")
        assertFalse(r.paired)
        assertEquals(4, r.tries.size)
    }

    @Test fun alreadyPaired() = runTest {
        assertTrue(PairWithAutoPin(FakeBluetooth(mapOf("1234" to PairOutcome.AlreadyPaired)))("BB").paired)
    }
}
