package app.kite.probe.ui

import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.ExpenseMath
import app.kite.probe.trip.ServiceState
import app.kite.probe.trip.Warnings
import app.kite.probe.domain.usecase.CarLimits
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.obd.ObdManager
import app.kite.probe.presentation.home.HomeCard
import app.kite.probe.sensors.MotionMonitor
import app.kite.probe.sensors.MotionReading
import app.kite.probe.trip.DashState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ceil

/*
 * Home detail cards that fit on one screen (owner, 18 Dec 2026). Each card is a grid of readings
 * sized from the space it has, so a tablet, car unit or TV never scrolls it. Longer explanations
 * sit behind a bare (i) icon. "More" opens the full page with every detail (HomeCardContent).
 */

/** One reading on a card. [info]: the longer text behind its (i); [tone]: colour of the value. */
internal class CardMetric(val label: String, val value: String, val tone: Color? = null, val info: String? = null)

/** A button under the grid. [parkedOnly]: waits for a parked car (rule 4). */
internal class CardAction(val label: String, val parkedOnly: Boolean = true, val onClick: () -> Unit)

/** What a card shows: an optional one-line status, the readings, and its buttons. */
internal class CardSummary(
    val metrics: List<CardMetric>,
    val status: String? = null,
    val statusTone: Color? = null,
    val statusInfo: String? = null,
    val actions: List<CardAction> = emptyList(),
)

/** A Home card: the one-screen summary, or with [full] the page with every detail. */
@Composable
fun HomeCardView(card: HomeCard, full: Boolean, onMore: () -> Unit, onCarSettings: () -> Unit, onCameras: () -> Unit, onHealth: () -> Unit) {
    if (full) {
        HomeCardContent(card, onCarSettings, onCameras, onHealth)
    } else {
        CompactCard(cardSummary(card, onCarSettings, onCameras, onHealth), onMore)
    }
}

@Composable
private fun CompactCard(s: CardSummary, onMore: () -> Unit) {
    val p = LocalPalette.current
    val moving = Drive.isMoving()
    var info by remember { mutableStateOf<Pair<String, String>?>(null) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        s.status?.let { status ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
                Box(Modifier.size(10.dp).background(s.statusTone ?: p.muted.c(), CircleShape))
                Text(status, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false))
                s.statusInfo?.let { t -> InfoIcon("More about this") { info = status to t } }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val n = s.metrics.size.coerceAtLeast(1)
            val cols = (maxWidth / 170.dp).toInt().coerceIn(2, 5).coerceAtMost(maxOf(2, n))
            val rows = ceil(n / cols.toDouble()).toInt().coerceAtLeast(1)
            val gap = 6.dp
            val fitH = (maxHeight - gap * (rows - 1)) / rows
            // Too little room (a small phone): keep tiles readable and let only this grid scroll.
            val fits = fitH >= 56.dp
            val tileH = if (fits) minOf(fitH, 140.dp) else 64.dp
            val valueSp = textSize((tileH * 0.32f).coerceIn(15.dp, 30.dp))
            val labelSp = textSize((tileH * 0.15f).coerceIn(11.dp, 15.dp))
            Column(
                if (fits) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                s.metrics.chunked(cols).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(tileH), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEach { m ->
                            MetricTile(m, Modifier.weight(1f).fillMaxHeight(), labelSp, valueSp) { info = m.label to (m.info ?: "") }
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            s.actions.forEach { a ->
                val locked = a.parkedOnly && moving
                OutlinedButton(onClick = a.onClick, enabled = !locked) {
                    Text(if (locked) "${a.label} (park first)" else a.label, fontSize = 15.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onMore) {
                Text("More", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            }
        }
    }
    info?.let { (title, text) ->
        AlertDialog(
            onDismissRequest = { info = null },
            confirmButton = { TextButton(onClick = { info = null }) { Text("Close") } },
            title = { Text(title) },
            text = { Text(text, fontSize = 16.sp) },
        )
    }
}

@Composable
private fun MetricTile(m: CardMetric, modifier: Modifier, labelSp: TextUnit, valueSp: TextUnit, onInfo: () -> Unit) {
    val p = LocalPalette.current
    Column(
        modifier.background(p.card.c(), RoundedCornerShape(p.corner.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.label, fontSize = labelSp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (m.info != null) InfoIcon("About ${m.label}", onInfo)
        }
        Text(m.value, fontSize = valueSp, fontWeight = FontWeight.SemiBold, color = m.tone ?: p.text.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The (i): only the icon, no circle or padding drawn around it (owner, 18 Dec). */
@Composable
internal fun InfoIcon(description: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    Icon(
        Icons.Outlined.Info, contentDescription = description, tint = p.accent.c(),
        modifier = Modifier
            .padding(start = 4.dp)
            .size(18.dp)
            .focusRing(CircleShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun textSize(d: Dp): TextUnit = with(LocalDensity.current) { d.toPx().toSp() }

// ---------------------------------------------------------------- what each card shows

@Composable
private fun cardSummary(card: HomeCard, onCarSettings: () -> Unit, onCameras: () -> Unit, onHealth: () -> Unit): CardSummary {
    when (card) {
        HomeCard.MOTION -> return motionSummary()
        HomeCard.CAMERAS -> return camerasSummary(onCameras)
        HomeCard.TEMPS -> return tempsSummary(Drive.dash)
        else -> Unit
    }
    val d = Drive.dash ?: return CardSummary(emptyList(), status = "Starting…")
    return when (card) {
        HomeCard.ENGINE -> engineSummary(d)
        HomeCard.FUEL -> fuelSummary(d)
        HomeCard.TRIP -> tripSummary(d, onCarSettings)
        HomeCard.ELECTRICAL -> electricalSummary(d)
        HomeCard.CODES -> codesSummary(d, onHealth)
        else -> CardSummary(emptyList())
    }
}

private const val NO_OBD = "Shows when the OBD adapter is connected and the car sends this value."

private fun deg(v: Double?) = v?.let { "${f0(it)} °C" } ?: "—"

private fun engineSummary(d: DashState): CardSummary {
    val reported = ObdManager.rows.count { it.value != null }
    return CardSummary(
        listOf(
            CardMetric("Engine", if (d.engineRunning) "running" else if (d.rpm != null) "off" else "—"),
            CardMetric("Engine speed", d.rpm?.let { "${f0(it)} rpm" } ?: "—"),
            CardMetric(
                "Coolant", deg(d.coolantC), d.coolantC?.let { DashColors.forLevel(Warnings.coolant(it), lowIsCold = true) },
                "Normal when warm: about 80–105 °C. Lower means the engine is still warming up: drive gently. " +
                    "Higher means too hot: stop safely and let it cool.",
            ),
            CardMetric(
                "Oil temperature", deg(d.oilTempC), d.oilTempC?.let { DashColors.forLevel(Warnings.oilTemp(it), lowIsCold = true) },
                if (d.oilTempC == null) "This car does not send the engine oil temperature over OBD. Many cars do not." else null,
            ),
            CardMetric("Intake air", deg(d.intakeC), info = "Temperature of the air going into the engine."),
            CardMetric(
                "Battery", d.voltage?.let { "${f1(it)} V" } ?: "—", d.voltage?.let { DashColors.forLevel(Warnings.voltage(it, d.engineRunning)) },
                "Engine running: 13.2–14.8 V means it is charging normally. Engine off: 12.2 V or more is a healthy battery.",
            ),
            CardMetric("Engine load", d.loadPct?.let { "${f0(it)} %" } ?: "—", info = "How hard the engine works, from 0 to 100 %."),
            CardMetric("Throttle", d.throttlePct?.let { "${f0(it)} %" } ?: "—"),
            CardMetric(
                "Manifold pressure", d.mapKpa?.let { "${f0(it)} kPa" } ?: "—",
                info = "Air pressure in the intake. Low at idle, near the outside air pressure at full throttle.",
            ),
            CardMetric("Outside air", d.baroKpa?.let { "${f0(it)} kPa" } ?: "—", info = "Outside air pressure, as the car measures it." + (d.ambientC?.let { " Outside temperature ${f0(it)} °C." } ?: "")),
            CardMetric(
                "Values from car", if (reported == 0) "—" else "$reported",
                info = if (reported == 0) NO_OBD else "Every value the car reports is on the More page.",
            ),
        ),
    )
}

@Composable
private fun fuelSummary(d: DashState): CardSummary {
    val p = Drive.profile
    val price = ExpenseMath.lastFuelPrice(ExpensesStore.all)
    val now = ExpenseMath.fuelCostPerKm(price, d.instantKmPerL)
    val avg = ExpenseMath.fuelCostPerKm(price, d.tripAvgKmPerL)
    val economy = when {
        d.instantKmPerL != null -> "${f1(d.instantKmPerL)} km/L"
        d.litresPerHour != null && d.engineRunning -> "${f1(d.litresPerHour)} L/h idle"
        else -> "—"
    }
    val noPrice = "Add a fuel fill with litres under Expenses to see the cost per km."
    return CardSummary(
        listOf(
            CardMetric(
                "Tank", d.fuelPct?.let { "${f0(it)} %" } ?: "—", d.fuelPct?.let { DashColors.forLevel(Warnings.fuel(it)) },
                "${f0(p.tankLitres)} L tank, ${p.fuelType}." + if (d.fuelPct == null) " This car does not report the fuel level over OBD." else "",
            ),
            CardMetric("Litres left", d.litresLeft?.let { "${f1(it)} L" } ?: "—"),
            CardMetric("Range", d.rangeKm?.let { "${f0(it)} km" } ?: "—", info = d.rangeBasis?.let { "Range uses $it." }),
            CardMetric("Economy now", economy),
            CardMetric("Fuel flow", d.litresPerHour?.let { "${f1(it)} L/h" } ?: "—", info = "Flow from: ${d.fuelFlowSource ?: "nothing yet"}."),
            CardMetric("Fuel price", price?.let { "₹${f1(it)}/L" } ?: "—", info = if (price == null) noPrice else "From your last fuel fill under Expenses."),
            CardMetric("Cost per km now", now?.let { "₹${f1(it)}" } ?: "—", info = if (price == null) noPrice else null),
            CardMetric("Cost per km, trip", avg?.let { "₹${f1(it)}" } ?: "—", info = if (price == null) noPrice else null),
        ),
    )
}

@Composable
private fun tempsSummary(d: DashState?): CardSummary {
    val context = LocalContext.current
    var device by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            device = batteryTempC(context)
            delay(5_000)
        }
    }
    val coolant = d?.coolantC
    val hotDevice = (device ?: 0.0) >= CarLimits.DEVICE_HOT_C
    val (status, tone) = when {
        coolant == null -> "The car has not sent a coolant temperature yet." to null
        CarLimits.coolantHot(coolant) == true -> "Engine too hot: stop safely and let it cool." to DashColors.bad
        CarLimits.coolantCold(coolant) == true -> "Engine still warming up: drive gently." to DashColors.cold
        else -> "Engine at normal temperature." to DashColors.ok
    }
    return CardSummary(
        listOf(
            CardMetric("Coolant", deg(coolant), coolant?.let { DashColors.forLevel(Warnings.coolant(it), lowIsCold = true) }, "Normal when warm: about 80–105 °C."),
            CardMetric("Intake air", deg(d?.intakeC)),
            CardMetric("Engine oil", deg(d?.oilTempC), info = if (d?.oilTempC == null) "This car does not report the oil temperature." else null),
            CardMetric("Outside", deg(d?.ambientC), info = if (d?.ambientC == null) "This car does not report the outside temperature." else null),
            CardMetric(
                "This device", device?.let { "${f0(it)} °C" } ?: "—", if (hotDevice) DashColors.warn else null,
                if (device == null) "This device has no temperature sensor." else if (hotDevice) "This device is hot. Keep it out of direct sun." else null,
            ),
        ),
        status = status, statusTone = tone,
    )
}

private fun tripSummary(d: DashState, onCarSettings: () -> Unit): CardSummary {
    val oil = d.oil
    val oilText = when (oil.state) {
        ServiceState.UNKNOWN -> "not set"
        else -> listOfNotNull(
            oil.dueInKm?.let { if (it >= 0) "${f0(it)} km" else "${f0(-it)} km over" },
            oil.dueInDays?.let { if (it >= 0) "$it days" else "${-it} days over" },
        ).joinToString(" / ")
    }
    val setUp = "Enter the odometer and the last oil change in Car settings."
    return CardSummary(
        listOf(
            CardMetric("Distance", "${f1(d.tripKm)} km"),
            CardMetric("Fuel used", "${f1(d.tripFuelL)} L"),
            CardMetric("Average", d.tripAvgKmPerL?.let { "${f1(it)} km/L" } ?: "—", info = if (d.tripAvgKmPerL == null) "Shows after 0.5 km." else null),
            CardMetric("Driving", duration(d.tripMovingSec)),
            CardMetric("Idle", duration(d.tripIdleSec)),
            CardMetric("Engine on", duration(d.tripEngineSec)),
            CardMetric("Avg speed", d.tripAvgSpeed?.let { "${f0(it)} km/h" } ?: "—"),
            CardMetric("Top speed", "${f0(d.tripMaxSpeed)} km/h"),
            CardMetric("Odometer", d.odometerKm?.let { "${f0(it)} km" } ?: "not set", info = if (d.odometerKm == null) setUp else null),
            CardMetric("Engine hours", f1(d.engineHours)),
            CardMetric(
                when (oil.state) {
                    ServiceState.OVERDUE -> "Oil change OVERDUE"
                    ServiceState.SOON -> "Oil change soon"
                    else -> "Oil change in"
                },
                oilText,
                when (oil.state) {
                    ServiceState.OVERDUE -> DashColors.bad
                    ServiceState.SOON -> DashColors.warn
                    else -> null
                },
                if (oil.state == ServiceState.UNKNOWN) setUp else null,
            ),
        ),
        actions = listOf(CardAction("Reset trip") { Drive.resetTrip() }, CardAction("Car settings", onClick = onCarSettings)),
    )
}

private fun electricalSummary(d: DashState): CardSummary {
    val info = ObdManager.startInfo
    val ranges = "Engine running: 13.2–14.8 V is normal. Engine off: 12.2 V or more is a healthy battery."
    return CardSummary(
        listOf(
            CardMetric("Battery", d.voltage?.let { "${f1(it)} V" } ?: "—", d.voltage?.let { DashColors.forLevel(Warnings.voltage(it, d.engineRunning)) }, ranges),
            CardMetric("Adapter read", info?.adapterVoltage?.let { "${f1(it)} V" } ?: "—", info = "The voltage the OBD adapter measures at the socket."),
            CardMetric("Engine", if (d.engineRunning) "running" else "off"),
        ),
        status = CarLimits.charging(d.voltage, d.engineRunning) ?: "No battery voltage yet.",
        statusInfo = ranges,
    )
}

private fun codesSummary(d: DashState, onHealth: () -> Unit): CardSummary {
    val h = Health.now()
    val shown = 8
    val codes = h.codes.take(shown).map { c ->
        CardMetric(
            c.code, c.meaning ?: "not in the list", severityColor(c.severity),
            (c.meaning ?: "Not in the app's list. System: ${c.system}.") + "\n\n${c.severity.label} · ${c.area}\n\nCheck first:\n" +
                c.checks.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n"),
        )
    }
    return CardSummary(
        listOf(
            CardMetric(
                "Check-engine lamp",
                when (d.checkEngineOn) {
                    true -> "ON"
                    false -> "off"
                    null -> "—"
                },
                if (d.checkEngineOn == true) DashColors.warn else null,
                if (d.checkEngineOn == null) NO_OBD else null,
            ),
            CardMetric("Stored codes", d.storedCodes?.toString() ?: "—", info = if (d.storedCodes == null) "Connect the OBD adapter to read fault codes." else null),
            CardMetric("Verdict", h.verdict.title, verdictColor(h.verdict), h.verdict.detail),
        ) + codes,
        status = when {
            h.codes.size > shown -> "${h.codes.size - shown} more codes on the More page."
            h.codes.isEmpty() && d.storedCodes != null -> "No stored fault codes."
            else -> null
        },
        actions = listOf(CardAction("Car health", onClick = onHealth)),
    )
}

@Composable
private fun motionSummary(): CardSummary {
    val context = LocalContext.current
    val hasSensors = remember { context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null }
    var r by remember { mutableStateOf<MotionReading?>(null) }
    if (hasSensors) {
        DisposableEffect(Unit) {
            val m = MotionMonitor(context) { r = it }
            m.start()
            onDispose { m.stop() }
        }
    }
    if (!hasSensors) {
        return CardSummary(
            emptyList(),
            status = "This device has no motion sensors.",
            statusInfo = "The car unit in field report 1 has none. A phone or tablet with sensors shows g-force, tilt and compass here.",
        )
    }
    val g = r?.linearAccel?.let { it / 9.81f }
    return CardSummary(
        listOf(
            CardMetric("g-force", g?.let { String.format(Locale.ENGLISH, "%.2f g", it) } ?: "—", info = "Measured by this device, so mount it firmly for steady numbers."),
            CardMetric("Tilt front/back", r?.pitchDeg?.let { "${f0(it.toDouble())}°" } ?: "—"),
            CardMetric("Tilt side", r?.rollDeg?.let { "${f0(it.toDouble())}°" } ?: "—"),
            CardMetric("Compass", r?.headingDeg?.let { "${f0(it.toDouble())}° ${TrackMath.compassName(it)}" } ?: "—", info = if (r?.headingDeg == null) "This device has no compass." else null),
            CardMetric("Turning", r?.turnRateDegPerSec?.let { "${f0(it.toDouble())}°/s" } ?: "—"),
        ),
    )
}

@Composable
private fun camerasSummary(onCameras: () -> Unit): CardSummary {
    val context = LocalContext.current
    val cams = remember { cameraList(context) }
    val shown = 7
    return CardSummary(
        listOf(CardMetric("Cameras found", "${cams.size}", info = "Found through Android's camera service. Live pictures open on the Cameras page, for a parked car.")) +
            cams.take(shown).map { (id, facing) -> CardMetric("Camera $id", facing) },
        status = if (cams.size > shown) "${cams.size - shown} more cameras on the More page." else if (cams.isEmpty()) "No cameras found." else null,
        actions = listOf(CardAction("Open cameras", onClick = onCameras)),
    )
}
