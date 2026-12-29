package app.kite.probe.presentation.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kite.probe.domain.model.HomeInputs
import app.kite.probe.domain.model.HomeLamp
import app.kite.probe.domain.model.ObdLinkState
import app.kite.probe.domain.model.Tone
import app.kite.probe.domain.repository.HomeSource
import app.kite.probe.domain.usecase.CarLimits
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.HomeRules
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** One status icon: what it says in words, how it looks, and the little Home writes beside the icon. */
data class StatusChip(val label: String, val tone: Tone, val short: String? = null)

/** A value for the middle column, with its warning tone. */
data class Reading(val label: String, val value: String, val tone: Tone = Tone.OK, val fraction: Float? = null)

/** Everything the Home screen draws (plan 3.1). Text is ready to show. */
data class HomeUiState(
    val ready: Boolean = false,
    val time: String = "",
    val day: String = "",
    val gps: StatusChip = StatusChip("GPS", Tone.OFF),
    /** "NE 42°"; null when the heading is unknown. */
    val heading: StatusChip? = null,
    /** The same heading in degrees, to turn its arrow. */
    val headingDegrees: Float = 0f,
    val obd: StatusChip = StatusChip("OBD", Tone.OFF),
    val bluetooth: StatusChip? = null,
    val voltage: StatusChip? = null,
    val deviceTemp: StatusChip? = null,
    val warnings: Int = 0,
    val demo: Boolean = false,
    val moving: Boolean = false,
    val speed: Double? = null,
    val speedText: String = "—",
    val speedFrom: String? = null,
    val rpm: Double? = null,
    val rpmText: String = "—",
    val rpmMax: Double = 8000.0,
    val redline: Double = 6000.0,
    val engineRunning: Boolean = false,
    val readings: List<Reading> = emptyList(),
    val lamps: List<HomeLamp> = emptyList(),
)

class HomeViewModel(source: HomeSource) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state

    init {
        viewModelScope.launch { source.inputs.collect { _state.value = build(it) } }
    }

    companion object {
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        fun build(i: HomeInputs): HomeUiState {
            val c = i.car
            val lamps = HomeRules.lamps(i)
            val (speed, from) = HomeRules.speed(c)
            return HomeUiState(
                ready = true,
                time = i.now.format(TIME),
                day = i.now.format(DAY),
                gps = when {
                    !i.gpsOn -> StatusChip("GPS off", Tone.OFF)
                    !i.gpsFix -> StatusChip("GPS …", Tone.SEARCHING)
                    else -> StatusChip("GPS ${i.satellites ?: 0}", Tone.OK, "${i.satellites ?: 0}")
                },
                heading = i.heading?.let { h ->
                    StatusChip(
                        "${HeadingRules.name16(h.degrees)} ${h.degrees.roundToInt() % 360}°",
                        if (h.source.trusted) Tone.OK else Tone.SEARCHING,
                        HeadingRules.name16(h.degrees),
                    )
                },
                headingDegrees = i.heading?.degrees ?: 0f,
                obd = when {
                    i.demo -> StatusChip("OBD demo", Tone.WARN)
                    else -> when (i.obd) {
                        ObdLinkState.OFF -> StatusChip("OBD off", Tone.OFF)
                        ObdLinkState.CONNECTING -> StatusChip("OBD …", Tone.SEARCHING)
                        ObdLinkState.LIVE -> StatusChip("OBD", Tone.OK)
                        ObdLinkState.RETRYING -> StatusChip("OBD reconnecting", Tone.WARN)
                        ObdLinkState.STOPPED -> StatusChip("OBD not connected", Tone.BAD)
                    }
                },
                bluetooth = i.bluetoothOn?.let { StatusChip(if (it) "BT" else "BT off", if (it) Tone.OK else Tone.OFF) },
                voltage = c?.voltage?.let { v ->
                    val bad = CarLimits.voltageBad(v, c.engineRunning) == true
                    val text = String.format(Locale.ENGLISH, "%.1f V", v)
                    StatusChip(text, if (bad) Tone.BAD else Tone.OK, text)
                },
                deviceTemp = i.deviceTempC?.let { t ->
                    StatusChip("${t.roundToInt()}°C", if (t >= CarLimits.DEVICE_HOT_C) Tone.BAD else Tone.OK, "${t.roundToInt()}°")
                },
                warnings = HomeRules.warningCount(lamps, i.deviceTempC),
                demo = i.demo,
                moving = i.moving,
                speed = speed,
                speedText = speed?.roundToInt()?.toString() ?: "—",
                speedFrom = from,
                rpm = c?.rpm,
                rpmText = c?.rpm?.roundToInt()?.toString() ?: "—",
                rpmMax = HomeRules.rpmMax(i.redlineRpm),
                redline = i.redlineRpm.toDouble(),
                engineRunning = c?.engineRunning ?: false,
                readings = readings(i),
                lamps = lamps,
            )
        }

        private fun readings(i: HomeInputs): List<Reading> {
            val c = i.car
            val fuel = c?.fuelPct
            val cool = c?.coolantC
            return listOf(
                Reading(
                    "Fuel", fuel?.let { "${it.roundToInt()} %" } ?: "—",
                    when (CarLimits.fuelLow(fuel)) { true -> Tone.WARN; false -> Tone.OK; null -> Tone.OFF },
                    fuel?.let { (it / 100).toFloat().coerceIn(0f, 1f) },
                ),
                Reading(
                    "Coolant", cool?.let { "${it.roundToInt()} °C" } ?: "—",
                    when {
                        cool == null -> Tone.OFF
                        CarLimits.coolantHot(cool) == true -> Tone.BAD
                        CarLimits.coolantCold(cool) == true -> Tone.SEARCHING
                        else -> Tone.OK
                    },
                    cool?.let { ((it - 40) / 90).toFloat().coerceIn(0f, 1f) },
                ),
                Reading("Trip", c?.let { String.format(Locale.ENGLISH, "%.1f km", it.tripKm) } ?: "—"),
                Reading("Range", c?.rangeKm?.let { "${it.roundToInt()} km" } ?: "—"),
                Reading("ODO", c?.odometerKm?.let { "${group(it.roundToInt())} km" } ?: "—"),
            )
        }

        /** 48213 → "48 213": a thin gap reads well on a car screen. */
        fun group(n: Int): String = String.format(Locale.ENGLISH, "%,d", n).replace(',', ' ')
    }
}
