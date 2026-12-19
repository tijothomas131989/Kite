package app.kite.probe.domain.model

/** How a Bluetooth device talks: Classic (serial port), Low Energy, or both. */
enum class BtKind { CLASSIC, BLE, DUAL, UNKNOWN }

/** A Bluetooth device seen while scanning, or already paired. */
data class FoundDevice(
    val name: String?,
    val address: String,
    val kind: BtKind,
    /** Signal strength in dBm (about -40 near, -90 far); null if unknown. */
    val rssi: Int?,
    val bonded: Boolean,
)

/** Whether Kite can use Bluetooth right now, and if not, what the user can do. */
enum class BtStatus { READY, NO_BLUETOOTH, OFF, NO_PERMISSION, LOCATION_OFF }

/** How one pairing try ended. */
sealed interface PairOutcome {
    data object Paired : PairOutcome
    data object AlreadyPaired : PairOutcome
    data class Failed(val why: String) : PairOutcome
    data object TimedOut : PairOutcome
}

/** The OBD link as the helper needs to see it. */
enum class LinkState { OFF, CONNECTING, STARTING, RUNNING, RETRYING, FAILED }

/** The link, with what the adapter test shows (plan step 2.7). */
data class LinkStatus(
    val state: LinkState,
    val text: String,
    val adapter: String? = null,
    val elmVersion: String? = null,
    val voltage: String? = null,
    val protocol: String? = null,
    /** True when the car answered (ignition on), false when only the adapter did. */
    val carAnswers: Boolean? = null,
    /** The demo car (pretend data), not a real adapter. */
    val demo: Boolean = false,
)

/** A USB serial adapter plugged in now (plan 2.10, D65). */
data class UsbAdapter(
    /** Android's device name, for example /dev/bus/usb/001/002. */
    val deviceName: String,
    /** The product name it reports, or the chip family. */
    val label: String,
    /** Vendor and product id, for example 1A86:7523. */
    val ids: String,
    val chip: String,
)
