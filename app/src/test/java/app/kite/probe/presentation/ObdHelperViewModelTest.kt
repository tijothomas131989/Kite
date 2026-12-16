package app.kite.probe.presentation

import app.kite.probe.domain.FakeBluetooth
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.presentation.obd.ObdHelperViewModel
import app.kite.probe.presentation.obd.ObdHelperViewModel.Step
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ObdHelperViewModelTest {
    private class FakeLink : ObdLink {
        override val status = MutableStateFlow(LinkStatus(LinkState.OFF, "Not connected"))
        val connects = ArrayList<String>()
        val bleConnects = ArrayList<String>()
        override fun connectClassic(name: String, address: String) {
            connects += address
            status.value = LinkStatus(LinkState.RUNNING, "Connected: ISO 15765-4", name)
        }
        override fun connectBle(name: String, address: String) {
            bleConnects += address
        }
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val vlink = FoundDevice("Android-Vlink", "BB", BtKind.CLASSIC, -60, bonded = false)

    @Test fun bluetoothOffStaysOnTheFirstStepUntilItIsOn() {
        val bt = FakeBluetooth().apply { status = BtStatus.OFF }
        val vm = ObdHelperViewModel(bt, FakeLink())
        assertEquals(Step.BLUETOOTH, vm.state.value.step)
        assertEquals(0, bt.scans)
        bt.status = BtStatus.READY
        vm.refresh()
        assertEquals(Step.FIND, vm.state.value.step)
        assertEquals("becoming ready starts a scan", 1, bt.scans)
    }

    @Test fun findPairConnect() {
        val bt = FakeBluetooth(mapOf("0000" to PairOutcome.Paired))
        val link = FakeLink()
        val vm = ObdHelperViewModel(bt, link)
        bt.found.value = listOf(FoundDevice("Redmi Note 12 Pro+ 5G", "AA", BtKind.CLASSIC, -50, bonded = true), vlink)
        assertEquals(listOf("BB"), vm.state.value.adapters.map { it.address })
        assertEquals(listOf("AA"), vm.state.value.others.map { it.address })

        vm.choose(vm.state.value.adapters[0])
        assertEquals(Step.PAIR, vm.state.value.step)
        vm.pair()
        assertEquals(listOf("1234", "0000"), bt.tried)
        assertEquals(Step.CONNECT, vm.state.value.step)
        assertTrue(vm.state.value.message!!.contains("0000"))

        vm.connect()
        assertEquals(listOf("BB"), link.connects)
        assertEquals(LinkState.RUNNING, vm.state.value.link.state)
    }

    @Test fun pairedAdapterSkipsPairing() {
        val bt = FakeBluetooth()
        val vm = ObdHelperViewModel(bt, FakeLink())
        vm.choose(vlink.copy(bonded = true))
        assertEquals(Step.CONNECT, vm.state.value.step)
    }

    @Test fun bleOnlyAdapterSkipsPairingAndUsesBle() {
        val link = FakeLink()
        val vm = ObdHelperViewModel(FakeBluetooth(), link)
        vm.choose(FoundDevice("IOS-Vlink", "CC", BtKind.BLE, -60, bonded = false))
        assertEquals(Step.CONNECT, vm.state.value.step)
        vm.connect()
        assertTrue(link.connects.isEmpty())
        assertEquals(listOf("CC"), link.bleConnects)
    }
}
