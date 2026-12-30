package app.kite.probe.obd

import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.usecase.AdapterWay
import app.kite.probe.domain.usecase.ObdWizard
import app.kite.probe.domain.usecase.WizardInput
import app.kite.probe.domain.usecase.WizardStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdWizardTest {
    private val start = WizardInput(null, BtStatus.READY, false, null, null, LinkState.OFF, false, null)
    private val classic = FoundDevice("Android-Vlink", "AA:BB", BtKind.CLASSIC, -60, bonded = false)
    private val ble = FoundDevice("IOS-Vlink", "CC:DD", BtKind.BLE, -60, bonded = false)
    private val usb = UsbAdapter("/dev/bus/usb/001/002", "USB Serial", "1A86:7523", "CH340")

    @Test fun bluetoothPathWalksAllEightSteps() {
        assertEquals(WizardStep.TYPE, ObdWizard.step(start))
        val bt = start.copy(way = AdapterWay.BLUETOOTH)
        assertEquals(WizardStep.ALLOW, ObdWizard.step(bt.copy(bt = BtStatus.NO_PERMISSION)))
        assertEquals(WizardStep.BLUETOOTH, ObdWizard.step(bt.copy(bt = BtStatus.OFF)))
        assertEquals(WizardStep.BLUETOOTH, ObdWizard.step(bt.copy(bt = BtStatus.LOCATION_OFF)))
        assertEquals(WizardStep.PLUG_IN, ObdWizard.step(bt))
        val plugged = bt.copy(pluggedIn = true)
        assertEquals(WizardStep.FIND, ObdWizard.step(plugged))
        assertEquals(WizardStep.PAIR, ObdWizard.step(plugged.copy(chosen = classic)))
        val paired = plugged.copy(chosen = classic.copy(bonded = true))
        assertEquals(WizardStep.CONNECT, ObdWizard.step(paired))
        assertEquals(WizardStep.CONNECT, ObdWizard.step(paired.copy(link = LinkState.CONNECTING, connectAsked = true)))
        assertEquals(WizardStep.TEST, ObdWizard.step(paired.copy(link = LinkState.RUNNING, connectAsked = true)))
    }

    @Test fun bleNeedsNoPairing() {
        val i = start.copy(way = AdapterWay.BLUETOOTH, pluggedIn = true, chosen = ble)
        assertEquals(WizardStep.CONNECT, ObdWizard.step(i))
    }

    @Test fun usbSkipsBluetoothSteps() {
        val u = start.copy(way = AdapterWay.USB, bt = BtStatus.NO_BLUETOOTH)
        assertEquals(WizardStep.PLUG_IN, ObdWizard.step(u))
        assertEquals(WizardStep.FIND, ObdWizard.step(u.copy(pluggedIn = true)))
        assertEquals(WizardStep.CONNECT, ObdWizard.step(u.copy(pluggedIn = true, chosenUsb = usb)))
        assertEquals(WizardStep.TEST, ObdWizard.step(u.copy(pluggedIn = true, chosenUsb = usb, link = LinkState.RUNNING, connectAsked = true)))
        assertEquals(setOf(WizardStep.ALLOW, WizardStep.BLUETOOTH, WizardStep.PAIR), ObdWizard.skipped(AdapterWay.USB))
        assertTrue(ObdWizard.skipped(AdapterWay.BLUETOOTH).isEmpty())
    }

    @Test fun anOldLinkDoesNotSkipConnect() {
        // A new adapter is being set up while the old one still runs: wait for this wizard's Connect.
        val i = start.copy(way = AdapterWay.USB, pluggedIn = true, chosenUsb = usb, link = LinkState.RUNNING)
        assertEquals(WizardStep.CONNECT, ObdWizard.step(i))
        // Opened while connected, no choice made yet: show the test.
        assertEquals(WizardStep.TEST, ObdWizard.step(start.copy(link = LinkState.RUNNING)))
        assertEquals(WizardStep.TYPE, ObdWizard.step(start.copy(link = LinkState.RUNNING, restart = true)))
        // The demo car proves nothing about a real adapter: start at step 1.
        assertEquals(WizardStep.TYPE, ObdWizard.step(start.copy(link = LinkState.RUNNING, demo = true)))
    }

    @Test fun adviceForFailures() {
        val failed = start.copy(way = AdapterWay.BLUETOOTH, pluggedIn = true, chosen = ble, link = LinkState.FAILED, connectAsked = true)
        assertNotNull(ObdWizard.advice(failed))
        val usbFailed = failed.copy(way = AdapterWay.USB, chosen = null, chosenUsb = usb)
        assertTrue(ObdWizard.advice(usbFailed)!!.contains("USB"))
        assertTrue(ObdWizard.advice(start.copy(way = AdapterWay.BLUETOOTH, bt = BtStatus.NO_BLUETOOTH))!!.contains("USB cable"))
        assertNull(ObdWizard.advice(start))
        val noCar = start.copy(link = LinkState.RUNNING, carAnswers = false)
        assertTrue(ObdWizard.advice(noCar)!!.contains("ignition"))
        assertNull(ObdWizard.advice(noCar.copy(carAnswers = true)))
    }
}
