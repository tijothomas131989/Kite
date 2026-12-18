package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.LinkState

/**
 * What a paired Bluetooth device is, from Android's device class (D79). Pure: tested in ObdLinkRulesTest.
 *
 * Field test 0.4.1: the user tapped "Connect" on EB-TWS18 (earbuds). Kite tried
 * six times and showed "Link lost" and "Disconnect" although nothing was ever
 * connected. Android knows the device class, so Kite now says what it is.
 */
object BtDeviceRules {
    // android.bluetooth.BluetoothClass.Device.Major
    const val MAJOR_MISC = 0x0000
    const val MAJOR_COMPUTER = 0x0100
    const val MAJOR_PHONE = 0x0200
    const val MAJOR_NETWORKING = 0x0300
    const val MAJOR_AUDIO_VIDEO = 0x0400
    const val MAJOR_PERIPHERAL = 0x0500
    const val MAJOR_IMAGING = 0x0600
    const val MAJOR_WEARABLE = 0x0700
    const val MAJOR_TOY = 0x0800
    const val MAJOR_HEALTH = 0x0900
    const val MAJOR_UNCATEGORIZED = 0x1F00

    // android.bluetooth.BluetoothDevice.DEVICE_TYPE_*
    const val TYPE_UNKNOWN = 0
    const val TYPE_CLASSIC = 1
    const val TYPE_LE = 2
    const val TYPE_DUAL = 3

    /**
     * Null when the device may be an OBD adapter. Otherwise what Android says it
     * is, for example "headphones, a speaker or a car stereo". A name that looks
     * like an adapter always wins: some clones report odd classes.
     */
    fun notAdapter(name: String?, major: Int?): String? {
        if (ObdNames.looksLikeObd(name)) return null
        return when (major) {
            MAJOR_AUDIO_VIDEO -> "headphones, a speaker or a car stereo"
            MAJOR_PHONE -> "a phone"
            MAJOR_COMPUTER -> "a computer or tablet"
            MAJOR_PERIPHERAL -> "a keyboard, mouse or game controller"
            MAJOR_WEARABLE -> "a watch or fitness band"
            MAJOR_IMAGING -> "a printer or camera"
            MAJOR_TOY -> "a toy"
            MAJOR_HEALTH -> "a health device"
            else -> null
        }
    }

    /** A paired device that only speaks Bluetooth Low Energy: the serial-port link can never work, use BLE. */
    fun bleOnly(type: Int?): Boolean = type == TYPE_LE
}

/**
 * The words for the OBD link (D79): never "connected", "lost" or "Disconnect"
 * unless the adapter really answered. Pure: tested in ObdLinkRulesTest.
 */
object ObdLinkText {
    /** Android's socket errors in plain words. The raw text stays in the log. */
    fun plainReason(message: String?): String {
        val m = message?.lowercase().orEmpty()
        return when {
            m.isBlank() -> "no reason given"
            "read failed" in m || "socket might closed" in m || "read ret: -1" in m ->
                "the device did not accept a serial (SPP) link"
            "service discovery failed" in m -> "the device has no serial port: it is probably not an OBD adapter"
            "host is down" in m || "connection refused" in m || "timeout" in m || "timed out" in m ->
                "the device is off, out of range or busy with another phone"
            "closed the connection" in m -> "the adapter closed the link right away"
            "did not answer atz" in m || "no answer within" in m -> "the link opened but the adapter did not answer"
            else -> message!!.trim()
        }
    }

    /** A try failed before the adapter ever answered. */
    fun notYet(name: String, reason: String, tryNo: Int, maxTries: Int, waitS: Long): String =
        "Not connected yet: $reason. Try $tryNo of $maxTries, trying $name again in $waitS s."

    /** Kite gave up before the adapter ever answered. */
    fun gaveUp(name: String, tries: Int, reason: String, notAdapter: String?): String =
        if (notAdapter != null) {
            "Not connected. Android says $name is $notAdapter, not an OBD adapter. Pick the adapter (often named OBDII, V-LINK or Vgate)."
        } else {
            "Not connected. $name did not answer after $tries tries ($reason). Check: the adapter sits in the car's OBD port with its light on, " +
                "the ignition is on, and no other phone or app is using it. Then turn Bluetooth off and on and tap Connect again."
        }

    /** The adapter had answered and then the link broke. */
    fun lost(reason: String, waitS: Long): String = "Connection lost: $reason. Reconnecting in $waitS s…"
}

/** What the OBD screen shows for a link state (D79). Pure: tested in ObdLinkRulesTest. */
data class ObdLinkView(
    /** Short chip word, for example "connected" or "connecting…". */
    val chip: String,
    val tone: Tone,
    /** True only when the adapter really answered (or the demo car runs). */
    val connected: Boolean,
    /** Show the device list and Connect buttons. */
    val canConnect: Boolean,
    /** The label of the button that stops, or null for none. */
    val stopLabel: String?,
) {
    enum class Tone { OFF, BUSY, OK, WARN, BAD }

    companion object {
        fun of(state: LinkState, demo: Boolean, carAnswers: Boolean?): ObdLinkView = when (state) {
            LinkState.OFF -> ObdLinkView("not connected", Tone.OFF, false, true, null)
            LinkState.CONNECTING -> ObdLinkView("connecting…", Tone.BUSY, false, false, "Stop trying")
            LinkState.STARTING -> ObdLinkView("checking the adapter…", Tone.BUSY, false, false, "Stop trying")
            LinkState.RETRYING -> ObdLinkView("reconnecting…", Tone.WARN, false, false, "Stop reconnecting")
            LinkState.FAILED -> ObdLinkView("not connected", Tone.BAD, false, true, null)
            LinkState.RUNNING -> when {
                demo -> ObdLinkView("demo car", Tone.OFF, true, false, "Stop the demo car")
                carAnswers == false -> ObdLinkView("adapter only", Tone.WARN, true, false, "Disconnect")
                else -> ObdLinkView("connected", Tone.OK, true, false, "Disconnect")
            }
        }
    }
}
