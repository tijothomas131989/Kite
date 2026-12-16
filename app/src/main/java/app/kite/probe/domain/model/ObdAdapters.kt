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

data class LinkStatus(val state: LinkState, val text: String, val adapter: String? = null)
