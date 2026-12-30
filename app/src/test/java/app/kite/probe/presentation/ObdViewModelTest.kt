package app.kite.probe.presentation

import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.ObdLive
import app.kite.probe.domain.model.PairedDevice
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.repository.ObdRepository
import app.kite.probe.domain.repository.UsbAdapters
import app.kite.probe.presentation.obd.ObdViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdViewModelTest {
    private class FakeObd : ObdRepository {
        override val live = MutableStateFlow(ObdLive.OFF)
        override val status = MutableStateFlow(ObdLive.OFF.link)
        var problem: String? = null
        val calls = ArrayList<String>()
        override fun connectClassic(name: String, address: String) { calls += "classic $address" }
        override fun connectBle(name: String, address: String) { calls += "ble $address" }
        override fun connectUsb(label: String, deviceName: String) { calls += "usb $deviceName" }
        override fun connectDemo() { calls += "demo" }
        override fun disconnect() { calls += "off" }
        override fun setMultiPid(on: Boolean) { calls += "multi $on" }
        override fun pairedDevices() = listOf(PairedDevice("Android-Vlink", "AA", true))
        override fun bluetoothProblem() = problem
    }

    private class FakeUsb(var allow: Boolean) : UsbAdapters {
        val adapter = UsbAdapter("/dev/bus/usb/001/002", "USB Serial", "1A86:7523", "CH340")
        override fun list() = listOf(adapter)
        override fun requestAccess(deviceName: String, onResult: (Boolean) -> Unit) = onResult(allow)
    }

    @Test fun refreshListsPairedAndUsbOnlyWhenAllowed() {
        val obd = FakeObd()
        val vm = ObdViewModel(obd, FakeUsb(true))
        vm.refresh(bluetoothAllowed = false)
        assertTrue(vm.extra.value.paired.isEmpty())
        assertEquals(1, vm.extra.value.usbList.size)
        vm.refresh(bluetoothAllowed = true)
        assertEquals("AA", vm.extra.value.paired.single().address)
        obd.problem = "Bluetooth is off."
        vm.refresh(bluetoothAllowed = true)
        assertTrue(vm.extra.value.paired.isEmpty())
        assertEquals("Bluetooth is off.", vm.extra.value.bluetoothProblem)
    }

    @Test fun usbConnectsOnlyAfterAndroidAllows() {
        val obd = FakeObd()
        val usb = FakeUsb(false)
        val vm = ObdViewModel(obd, usb)
        vm.connectUsb(usb.adapter)
        assertTrue(obd.calls.isEmpty())
        assertTrue(vm.extra.value.usbNote!!.contains("Allow"))
        usb.allow = true
        vm.connectUsb(usb.adapter)
        assertEquals(listOf("usb /dev/bus/usb/001/002"), obd.calls)
        assertNull(vm.extra.value.usbNote)
    }

    @Test fun actionsPassThrough() {
        val obd = FakeObd()
        val vm = ObdViewModel(obd, FakeUsb(true))
        vm.connectPaired(PairedDevice("Android-Vlink", "AA", true))
        vm.demo(); vm.setMultiPid(true); vm.disconnect()
        assertEquals(listOf("classic AA", "demo", "multi true", "off"), obd.calls)
        assertEquals(LinkStatus(ObdLive.OFF.link.state, "Not connected"), vm.live.value.link)
    }
}
