package app.kite.probe.domain.model

/** What the adapter and car said at start-up (plan 2.1, 2.7). */
data class ObdAdapterInfo(
    val elmVersion: String?,
    val description: String?,
    val voltage: Double?,
    val protocol: String?,
    val protocolNumber: String?,
    /** Mode 01 PIDs the car offers. */
    val supported: Set<Int>,
    val vin: String?,
    val faultCodes: List<String>,
    val notes: List<String>,
)

/** One live Mode 01 value with how often and how fast it comes. */
data class ObdValue(
    val pid: Int,
    val label: String,
    val value: Double?,
    val unit: String,
    val hz: Double,
    val rttMs: Int?,
    val noData: Int,
)

/** A paired Bluetooth device, as the OBD screen lists it. */
data class PairedDevice(
    val name: String,
    val address: String,
    val looksLikeObd: Boolean,
    /** What Android says the device is when it is clearly not an adapter, for example "headphones, a speaker or a car stereo" (D79). */
    val notAdapter: String? = null,
    /** Speaks only Bluetooth Low Energy: Kite connects over BLE. */
    val bleOnly: Boolean = false,
)

/** Everything the OBD screen shows (plan 2.1). */
data class ObdLive(
    val link: LinkStatus,
    val source: String?,
    val demo: Boolean,
    val info: ObdAdapterInfo?,
    val values: List<ObdValue>,
    val multiPid: Boolean,
    val multiPidWorks: Boolean?,
    val rawTail: List<String>,
    /** Mode 01 PIDs that Kite knows how to read. */
    val readable: Set<Int>,
) {
    companion object {
        val OFF = ObdLive(LinkStatus(LinkState.OFF, "Not connected"), null, false, null, emptyList(), false, null, emptyList(), emptySet())
    }
}
