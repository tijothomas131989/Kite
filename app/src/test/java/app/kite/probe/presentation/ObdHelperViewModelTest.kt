package app.kite.probe.presentation

import app.kite.probe.domain.FakeBluetooth
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.domain.repository.UsbAdapters
import app.kite.probe.domain.usecase.AdapterWay
import app.kite.probe.domain.usecase.WizardStep as Step
import app.kite.probe.presentation.obd.ObdHelperViewModel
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
        val usbConnects = ArrayList<String>()
        override fun connectUsb(label: String, deviceName: String) {
            usbConnects += deviceName
            status.value = LinkStatus(LinkState.RUNNING, "Connected over USB", label, carAnswers = true)
        }
    }

    private class FakeUsb(var adapters: List<UsbAdapter> = emptyList(), var allow: Boolean = true) : UsbAdapters {
        val asked = ArrayList<String>()
        override fun list() = adapters
        override fun requestAccess(deviceName: String, onResult: (Boolean) -> Unit) {
            asked += deviceName
            onResult(allow)
        }
    }

    private fun bluetoothVm(bt: FakeBluetooth, link: ObdLink = FakeLink()) =
        ObdHelperViewModel(bt, link, FakeUsb()).apply { chooseWay(AdapterWay.BLUETOOTH); plugged() }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val vlink = FoundDevice("Android-Vlink", "BB", BtKind.CLASSIC, -60, bonded = false)

    @Test fun bluetoothOffStaysOnTheBluetoothStepUntilItIsOn() {
        val bt = FakeBluetooth().apply { status = BtStatus.OFF }
        val vm = ObdHelperViewModel(bt, FakeLink(), FakeUsb())
        assertEquals(Step.TYPE, vm.state.value.step)
        vm.chooseWay(AdapterWay.BLUETOOTH)
        assertEquals(Step.BLUETOOTH, vm.state.value.step)
        bt.status = BtStatus.READY
        vm.refresh()
        assertEquals(Step.PLUG_IN, vm.state.value.step)
        assertEquals("no scan before the adapter is plugged in", 0, bt.scans)
        vm.plugged()
        assertEquals(Step.FIND, vm.state.value.step)
        assertEquals(1, bt.scans)
    }

    @Test fun usbCableSkipsBluetooth() {
        val adapter = UsbAdapter("/dev/bus/usb/001/002", "USB Serial", "1A86:7523", "CH340")
        val usb = FakeUsb(listOf(adapter))
        val link = FakeLink()
        val vm = ObdHelperViewModel(FakeBluetooth().apply { status = BtStatus.NO_BLUETOOTH }, link, usb)
        vm.chooseWay(AdapterWay.USB)
        assertEquals(Step.PLUG_IN, vm.state.value.step)
        vm.plugged()
        assertEquals(Step.FIND, vm.state.value.step)
        assertEquals(listOf(adapter), vm.state.value.usbList)
        vm.chooseUsb(adapter)
        assertEquals(Step.CONNECT, vm.state.value.step)
        usb.allow = false
        vm.connect()
        assertEquals(Step.CONNECT, vm.state.value.step)
        assertTrue(vm.state.value.message!!.contains("Allow"))
        usb.allow = true
        vm.connect()
        assertEquals(listOf(adapter.deviceName), link.usbConnects)
        assertEquals(Step.TEST, vm.state.value.step)
    }

    @Test fun findPairConnect() {
        val bt = FakeBluetooth(mapOf("0000" to PairOutcome.Paired))
        val link = FakeLink()
        val vm = bluetoothVm(bt, link)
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
        assertEquals(Step.TEST, vm.state.value.step)
    }

    @Test fun pairedAdapterSkipsPairing() {
        val bt = FakeBluetooth()
        val vm = bluetoothVm(bt)
        vm.choose(vlink.copy(bonded = true))
        assertEquals(Step.CONNECT, vm.state.value.step)
    }

    @Test fun bleOnlyAdapterSkipsPairingAndUsesBle() {
        val link = FakeLink()
        val vm = bluetoothVm(FakeBluetooth(), link)
        vm.choose(FoundDevice("IOS-Vlink", "CC", BtKind.BLE, -60, bonded = false))
        assertEquals(Step.CONNECT, vm.state.value.step)
        vm.connect()
        assertTrue(link.connects.isEmpty())
        assertEquals(listOf("CC"), link.bleConnects)
    }
}
