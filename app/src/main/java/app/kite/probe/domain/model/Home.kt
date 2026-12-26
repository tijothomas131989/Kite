package app.kite.probe.domain.model

import java.time.LocalDateTime

/** How a status icon looks: grey off, blue searching, green good, amber warn, red bad. */
enum class Tone { OFF, SEARCHING, OK, WARN, BAD }

/** A warning lamp on Home (plan 1.4). */
enum class LampKind(val label: String) {
    MIL("ENGINE"),
    BATTERY("BATTERY"),
    HOT("HOT"),
    FUEL("FUEL"),
    SERVICE("SERVICE"),
    PAPERS("PAPERS"),
}

/** UNKNOWN: the car or the owner gives no data for it (drawn faded). */
enum class LampState { UNKNOWN, OFF, WARN, BAD }

data class HomeLamp(val kind: LampKind, val state: LampState, val note: String? = null)

/** How an OBD link is doing, in Home's words. */
enum class ObdLinkState { OFF, CONNECTING, LIVE, RETRYING, STOPPED }

/** The oil-change state from the owner's service dates. */
enum class ServiceDue { UNKNOWN, OK, SOON, OVERDUE }

/** Car readings, as the OBD and GPS code last gave them. Null means not known. */
data class CarNow(
    val speedObd: Double? = null,
    val speedGps: Double? = null,
    val rpm: Double? = null,
    val coolantC: Double? = null,
    val fuelPct: Double? = null,
    val voltage: Double? = null,
    val engineRunning: Boolean = false,
    val checkEngineOn: Boolean? = null,
    val storedCodes: Int? = null,
    val tripKm: Double = 0.0,
    val rangeKm: Double? = null,
    val odometerKm: Double? = null,
    val oil: ServiceDue = ServiceDue.UNKNOWN,
)

/** Everything Home shows, in one snapshot (plan 3.1). */
data class HomeInputs(
    val now: LocalDateTime,
    /** Null until the first reading arrives. */
    val car: CarNow?,
    val obd: ObdLinkState,
    val demo: Boolean,
    val gpsOn: Boolean,
    val gpsFix: Boolean,
    val satellites: Int?,
    /** Null on a device without Bluetooth. */
    val bluetoothOn: Boolean?,
    /** The device's own temperature (battery sensor), null if it has none. */
    val deviceTempC: Double?,
    val papersOverdue: Int,
    val papersSoon: Int,
    val papersSet: Int,
    val redlineRpm: Int,
    val moving: Boolean,
    /** Which way the car points; null when unknown. */
    val heading: Heading? = null,
)
