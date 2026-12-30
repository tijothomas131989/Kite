package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.UsbAdapter

/** The 8 steps of the OBD connect wizard (plan 2.6). */
enum class WizardStep(val title: String) {
    TYPE("Type"),
    ALLOW("Allow"),
    BLUETOOTH("Bluetooth"),
    PLUG_IN("Plug in"),
    FIND("Find"),
    PAIR("Pair"),
    CONNECT("Connect"),
    TEST("Test"),
}

/** How the adapter reaches the tablet. */
enum class AdapterWay { BLUETOOTH, USB }

/** What the wizard knows right now. */
data class WizardInput(
    val way: AdapterWay?,
    val bt: BtStatus,
    val pluggedIn: Boolean,
    val chosen: FoundDevice?,
    val chosenUsb: UsbAdapter?,
    val link: LinkState,
    /** True once the user tapped Connect in this wizard (so an older link does not count). */
    val connectAsked: Boolean,
    val carAnswers: Boolean?,
    /** The user asked to set up another adapter while one already works. */
    val restart: Boolean = false,
    /** The running link is the demo car, so it proves nothing about a real adapter. */
    val demo: Boolean = false,
)

/** Which step to show and what to do when a step goes wrong. Pure, unit-tested. */
object ObdWizard {
    /** Steps a USB cable does not need: no Bluetooth permission, no Bluetooth, no pairing. */
    fun skipped(way: AdapterWay?): Set<WizardStep> = when (way) {
        AdapterWay.USB -> setOf(WizardStep.ALLOW, WizardStep.BLUETOOTH, WizardStep.PAIR)
        else -> emptySet()
    }

    fun needsPairing(d: FoundDevice): Boolean = !d.bonded && d.kind != BtKind.BLE

    fun step(i: WizardInput): WizardStep {
        // Opened while an adapter already works: show the test straight away.
        if (i.way == null) return if (i.link == LinkState.RUNNING && !i.restart && !i.demo) WizardStep.TEST else WizardStep.TYPE
        if (i.way == AdapterWay.BLUETOOTH) {
            when (i.bt) {
                BtStatus.NO_PERMISSION -> return WizardStep.ALLOW
                BtStatus.NO_BLUETOOTH, BtStatus.OFF, BtStatus.LOCATION_OFF -> return WizardStep.BLUETOOTH
                BtStatus.READY -> Unit
            }
        }
        if (!i.pluggedIn) return WizardStep.PLUG_IN
        when (i.way) {
            AdapterWay.BLUETOOTH -> {
                val d = i.chosen ?: return WizardStep.FIND
                if (needsPairing(d)) return WizardStep.PAIR
            }
            AdapterWay.USB -> if (i.chosenUsb == null) return WizardStep.FIND
        }
        return if (i.connectAsked && i.link == LinkState.RUNNING) WizardStep.TEST else WizardStep.CONNECT
    }

    /** One "what to do" line for the current step when something is wrong, else null. */
    fun advice(i: WizardInput, step: WizardStep = step(i)): String? = when (step) {
        WizardStep.TYPE, WizardStep.ALLOW, WizardStep.PLUG_IN -> null
        WizardStep.BLUETOOTH -> when (i.bt) {
            BtStatus.NO_BLUETOOTH -> "This device has no Bluetooth. Go back and choose USB cable."
            BtStatus.OFF -> "Turn on Bluetooth with the button below."
            BtStatus.LOCATION_OFF -> "Turn on Location: older Android finds Bluetooth devices only with Location on."
            else -> null
        }
        WizardStep.FIND -> when (i.way) {
            AdapterWay.USB -> "Not listed? Push the cable in fully. A phone may need an OTG adapter. Some tablets power USB only when the screen is on."
            else -> "Not listed? Check the adapter's light, switch the ignition off and on, and disconnect it from any phone."
        }
        WizardStep.PAIR -> null
        WizardStep.CONNECT -> when (i.link) {
            LinkState.FAILED -> if (i.way == AdapterWay.USB) {
                "No answer over USB. Unplug the cable, plug it in again, and tap Connect."
            } else {
                "No answer. Check the adapter's light, switch the ignition off and on, then tap Connect again. Still failing? Choose another device."
            }
            LinkState.RETRYING -> "The adapter stopped answering. Kite tries again by itself; check the plug and the ignition."
            else -> null
        }
        WizardStep.TEST -> if (i.carAnswers == false) "The adapter works, but the car does not answer yet. Switch the ignition on (engine running is best)." else null
    }
}
