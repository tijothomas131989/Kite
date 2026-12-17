package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.CarPapers
import app.kite.probe.location.GpsMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.presentation.home.HomeCard
import app.kite.probe.trip.DashState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.Level
import app.kite.probe.trip.PapersStore
import app.kite.probe.trip.ServiceState
import app.kite.probe.trip.Warnings
import java.time.LocalDate

private enum class SpeedSource(val label: String) { OBD("OBD"), GPS("GPS"), BOTH("Both") }

/**
 * Home screen: a car cluster built for a landscape tablet. Three layouts by
 * width: wide (dials left, engine and fuel right, trip/service/car below),
 * medium (two columns) and narrow (one column, for phones). Read-only while
 * driving: the only buttons are for a parked car or a passenger.
 */
@Composable
fun DashboardScreen(onObd: () -> Unit, onCarSettings: () -> Unit, onPapers: () -> Unit, onHealth: () -> Unit) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    var src by rememberSaveable { mutableStateOf(SpeedSource.BOTH) }
    val d = Drive.dash
    val moving = Drive.isMoving()

    run {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 1000.dp
            val medium = maxWidth >= 600.dp
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (medium) 16.dp else 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ConnectionBanner(onObd)
                if (d == null) {
                    PlainText("Starting…", muted = true)
                    return@Column
                }
                when {
                    wide -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ClusterCard(d, src, { src = it })
                                LampsCard(d, moving, onHealth)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                EngineCard(d, columns = 2)
                                FuelCard(d)
                                PapersCard(moving, onPapers)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TripCard(d, moving, Modifier.weight(1.2f))
                            ServiceCard(d, moving, onCarSettings, Modifier.weight(1f))
                            CarDataCard(d, Modifier.weight(1f))
                        }
                    }
                    medium -> {
                        ClusterCard(d, src, { src = it })
                        LampsCard(d, moving, onHealth)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            EngineCard(d, columns = 1, modifier = Modifier.weight(1f))
                            FuelCard(d, Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TripCard(d, moving, Modifier.weight(1f))
                            ServiceCard(d, moving, onCarSettings, Modifier.weight(1f))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PapersCard(moving, onPapers, Modifier.weight(1f))
                            CarDataCard(d, Modifier.weight(1f))
                        }
                    }
                    else -> {
                        ClusterCard(d, src, { src = it })
                        LampsCard(d, moving, onHealth)
                        EngineCard(d, columns = 1)
                        FuelCard(d)
                        TripCard(d, moving)
                        ServiceCard(d, moving, onCarSettings)
                        PapersCard(moving, onPapers)
                        CarDataCard(d)
                    }
                }
                PlainText(
                    "Nothing here needs a tap while driving. Papers, expenses, health and trip reset are for a parked car or a passenger.",
                    muted = true,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Home cards

/** The detail cards behind the tablet Home dock (plan 3.3; 3.4 replaces them with the 8 new cards). */
@Composable
fun HomeCardContent(card: HomeCard, onCarSettings: () -> Unit) {
    val d = Drive.dash
    val moving = Drive.isMoving()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (d == null) {
            PlainText("Starting…", muted = true)
            return@Column
        }
        when (card) {
            HomeCard.ENGINE -> EngineCard(d, columns = 2)
            HomeCard.FUEL -> FuelCard(d)
            HomeCard.TRIP -> TripCard(d, moving)
            HomeCard.SERVICE -> ServiceCard(d, moving, onCarSettings)
            HomeCard.CODES -> CarDataCard(d)
        }
    }
}

// ---------------------------------------------------------------- top

@Composable
private fun ConnectionBanner(onObd: () -> Unit) {
    val context = LocalContext.current
    when {
        ObdManager.isDemo -> Banner("Demo car: simulated values, not your car.", DashColors.warn) {
            BannerAction("Stop demo", { ObdManager.disconnect() })
        }
        ObdManager.state == ObdState.OFF -> Banner("No OBD connection (${ObdManager.statusText.removeSuffix(".")}). Speed comes from GPS only.", DashColors.cold) {
            BannerAction("Connect", onObd)
            BannerAction("Demo", { ObdManager.connectDemo(context) })
        }
        ObdManager.state == ObdState.RETRYING || ObdManager.state == ObdState.FAILED -> Banner(ObdManager.statusText, DashColors.warn) {
            BannerAction("Details", onObd)
        }
        else -> Unit
    }
}

@Composable
private fun Banner(text: String, color: Color, actions: @Composable () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().background(color.copy(alpha = 0.22f), RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        actions()
    }
}

/** A banner button in the theme's text colour: the accent can clash with the banner (red on amber in Racing Red). */
@Composable
private fun BannerAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onBackground)) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

// ---------------------------------------------------------------- cards

@Composable
private fun DashCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(p.corner.dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = p.border?.let { BorderStroke(1.dp, it.c()) },
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(title.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp, color = p.accent.c(), modifier = Modifier.padding(start = 6.dp, bottom = 2.dp))
            content()
        }
    }
}

@Composable
private fun ClusterCard(d: DashState, src: SpeedSource, onSource: (SpeedSource) -> Unit) {
    val redline = Drive.profile.redlineRpm
    DashCard("Cluster") {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gauge: Dp = minOf(maxWidth / 2 - 8.dp, 380.dp)
            val speed = when (src) {
                SpeedSource.OBD -> d.speedObd
                SpeedSource.GPS -> d.speedGps
                SpeedSource.BOTH -> d.speedObd ?: d.speedGps
            }
            val second = when {
                src != SpeedSource.BOTH -> null
                d.speedObd != null -> "GPS ${f0(d.speedGps)}"
                d.speedGps != null -> "(GPS only)"
                else -> null
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                DialGauge(
                    value = speed, min = 0.0, max = 180.0, step = 20.0, label = "speed (${src.label})",
                    valueText = f0(speed), unit = "km/h", size = gauge, secondary = second,
                )
                DialGauge(
                    value = d.rpm, min = 0.0, max = maxOf(8000.0, (redline + 1000).toDouble()), step = 1000.0, label = "engine",
                    valueText = f0(d.rpm), unit = "rpm", size = gauge, redFrom = redline.toDouble(),
                    tickLabel = { (it / 1000).toInt().toString() },
                    secondary = if (d.engineRunning) "running" else "engine off",
                )
            }
        }
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Speed from", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SpeedSource.entries.forEach { s ->
                FilterChip(
                    selected = s == src,
                    onClick = { onSource(s) },
                    label = { Text(s.label, fontSize = 13.sp) },
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun LampsCard(d: DashState, moving: Boolean, onHealth: () -> Unit) {
    val cool = Warnings.coolant(d.coolantC)
    val volt = Warnings.voltage(d.voltage, d.engineRunning)
    val fuel = Warnings.fuel(d.fuelPct)
    val oil = when (d.oil.state) {
        ServiceState.UNKNOWN -> null
        ServiceState.OK -> false
        else -> true
    }
    DashCard("Warning lamps") {
        Row(Modifier.fillMaxWidth()) {
            val codes = d.storedCodes?.let { if (it > 0) " ($it)" else "" } ?: ""
            Lamp("ENGINE$codes", d.checkEngineOn, DashColors.warn, Modifier.weight(1f))
            Lamp("HOT", if (cool == Level.UNKNOWN) null else cool == Level.HIGH, DashColors.bad, Modifier.weight(1f))
            Lamp("BATTERY", if (volt == Level.UNKNOWN) null else volt != Level.NORMAL, DashColors.bad, Modifier.weight(1f))
            Lamp("FUEL", if (fuel == Level.UNKNOWN) null else fuel == Level.LOW, DashColors.warn, Modifier.weight(1f))
            Lamp("OIL", oil, if (d.oil.state == ServiceState.OVERDUE) DashColors.bad else DashColors.warn, Modifier.weight(1f))
        }
        Text("Lit = warning. Dark = fine. Faded = the car does not report it.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        OutlinedButton(onClick = onHealth, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
            Text(if (moving) "Car health (park first)" else "Car health: ${Health.now().verdict.title}", fontSize = 16.sp)
        }
    }
}

private fun frac(v: Double?, lo: Double, hi: Double) = v?.let { ((it - lo) / (hi - lo)).toFloat() }

@Composable
private fun EngineCard(d: DashState, columns: Int, modifier: Modifier = Modifier) {
    val bars: List<@Composable (Modifier) -> Unit> = listOf(
        { m ->
            BarGauge(
                "Coolant", d.coolantC?.let { "${f0(it)} °C" } ?: "—", frac(d.coolantC, 40.0, 130.0),
                DashColors.forLevel(Warnings.coolant(d.coolantC), lowIsCold = true), m,
                detail = when (Warnings.coolant(d.coolantC)) {
                    Level.LOW -> "warming up"
                    Level.HIGH -> "too hot: stop safely"
                    Level.NORMAL -> "normal"
                    Level.UNKNOWN -> null
                },
            )
        },
        { m ->
            if (d.oilTempC != null) {
                BarGauge("Oil temperature", "${f0(d.oilTempC)} °C", frac(d.oilTempC, 40.0, 150.0), DashColors.forLevel(Warnings.oilTemp(d.oilTempC), lowIsCold = true), m)
            } else {
                BarGauge("Intake air", d.intakeC?.let { "${f0(it)} °C" } ?: "—", frac(d.intakeC, -10.0, 80.0), DashColors.ok, m, detail = "car gives no oil temperature")
            }
        },
        { m ->
            BarGauge(
                "Battery", d.voltage?.let { "${f1(it)} V" } ?: "—", frac(d.voltage, 10.0, 16.0),
                DashColors.forLevel(Warnings.voltage(d.voltage, d.engineRunning)), m,
                detail = if (d.engineRunning) "charging: 13.2–14.8 V is normal" else "engine off: 12.2 V or more is healthy",
            )
        },
        { m -> BarGauge("Engine load", d.loadPct?.let { "${f0(it)} %" } ?: "—", frac(d.loadPct, 0.0, 100.0), DashColors.ok, m) },
        { m -> BarGauge("Throttle", d.throttlePct?.let { "${f0(it)} %" } ?: "—", frac(d.throttlePct, 0.0, 100.0), DashColors.ok, m) },
        { m ->
            BarGauge(
                "Manifold pressure", d.mapKpa?.let { "${f0(it)} kPa" } ?: "—", frac(d.mapKpa, 0.0, 120.0), DashColors.ok, m,
                detail = listOfNotNull(d.ambientC?.let { "outside ${f0(it)} °C" }, d.baroKpa?.let { "air ${f0(it)} kPa" }).joinToString(" · ").ifEmpty { null },
            )
        },
    )
    DashCard("Engine", modifier) {
        bars.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { it(Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun FuelCard(d: DashState, modifier: Modifier = Modifier) {
    val p = Drive.profile
    DashCard("Fuel", modifier) {
        BarGauge(
            "Tank (${f0(p.tankLitres)} L, ${p.fuelType})", d.fuelPct?.let { "${f0(it)} %" } ?: "not reported", frac(d.fuelPct, 0.0, 100.0),
            DashColors.forLevel(Warnings.fuel(d.fuelPct)),
            detail = if (d.fuelPct == null) "This car does not report fuel level over OBD." else null,
        )
        Row {
            Tile("Litres left", d.litresLeft?.let { "${f1(it)} L" } ?: "—", Modifier.weight(1f))
            Tile("Range", d.rangeKm?.let { "${f0(it)} km" } ?: "—", Modifier.weight(1f))
        }
        Row {
            val now = when {
                d.instantKmPerL != null -> "${f1(d.instantKmPerL)} km/L"
                d.litresPerHour != null && d.engineRunning -> "${f1(d.litresPerHour)} L/h idle"
                else -> "—"
            }
            Tile("Economy now", now, Modifier.weight(1f))
            Tile("Fuel flow", d.litresPerHour?.let { "${f1(it)} L/h" } ?: "—", Modifier.weight(1f))
        }
        Note("Flow from: ${d.fuelFlowSource ?: "nothing yet"}" + (d.rangeBasis?.let { ". Range uses $it" } ?: "") + ".")
    }
}

@Composable
private fun TripCard(d: DashState, moving: Boolean, modifier: Modifier = Modifier) {
    DashCard("Trip", modifier) {
        Row {
            Tile("Distance", "${f1(d.tripKm)} km", Modifier.weight(1f))
            Tile("Fuel used", "${f1(d.tripFuelL)} L", Modifier.weight(1f))
            Tile("Average", d.tripAvgKmPerL?.let { "${f1(it)} km/L" } ?: "after 0.5 km", Modifier.weight(1f))
        }
        Row {
            Tile("Driving", duration(d.tripMovingSec), Modifier.weight(1f))
            Tile("Idle", duration(d.tripIdleSec), Modifier.weight(1f))
            Tile("Engine on", duration(d.tripEngineSec), Modifier.weight(1f))
        }
        Row {
            Tile("Avg speed", d.tripAvgSpeed?.let { "${f0(it)} km/h" } ?: "—", Modifier.weight(1f))
            Tile("Top speed", "${f0(d.tripMaxSpeed)} km/h", Modifier.weight(1f))
            Spacer(Modifier.weight(1f))
        }
        OutlinedButton(onClick = { Drive.resetTrip() }, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
            Text(if (moving) "Reset trip (park first)" else "Reset trip", fontSize = 16.sp)
        }
    }
}

@Composable
private fun ServiceCard(d: DashState, moving: Boolean, onCarSettings: () -> Unit, modifier: Modifier = Modifier) {
    DashCard("Service", modifier) {
        val oil = d.oil
        val oilText = when (oil.state) {
            ServiceState.UNKNOWN -> "not set"
            else -> listOfNotNull(
                oil.dueInKm?.let { if (it >= 0) "${f0(it)} km" else "${f0(-it)} km over" },
                oil.dueInDays?.let { if (it >= 0) "$it days" else "${-it} days over" },
            ).joinToString(" / ")
        }
        Row {
            Tile("Odometer", d.odometerKm?.let { "${f0(it)} km" } ?: "not set", Modifier.weight(1f))
            Tile("Engine hours", f1(d.engineHours), Modifier.weight(1f))
        }
        Row {
            Tile(
                when (oil.state) {
                    ServiceState.OVERDUE -> "Oil change OVERDUE"
                    ServiceState.SOON -> "Oil change soon"
                    else -> "Oil change in"
                },
                oilText, Modifier.weight(1f),
            )
        }
        if (oil.state == ServiceState.UNKNOWN || d.odometerKm == null) Note("Enter the odometer and last oil change in Car settings.")
        OutlinedButton(onClick = onCarSettings, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
            Text(if (moving) "Car settings (park first)" else "Car settings", fontSize = 16.sp)
        }
    }
}

@Composable
private fun PapersCard(moving: Boolean, onPapers: () -> Unit, modifier: Modifier = Modifier) {
    val list = CarPapers.overview(PapersStore.dates, LocalDate.now())
    val set = list.filter { it.due != null }
    DashCard("Papers", modifier) {
        if (set.isEmpty()) {
            Note("Add PUC, insurance and other due dates to get reminders.")
        } else {
            set.take(3).forEach { due ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Text(due.kind.label, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Chip(CarPapers.text(due.daysLeft), urgencyColor(due.urgency))
                }
            }
        }
        OutlinedButton(onClick = onPapers, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
            Text(if (moving) "Papers (park first)" else "Papers and Parivahan", fontSize = 16.sp)
        }
    }
}

@Composable
private fun CarDataCard(d: DashState, modifier: Modifier = Modifier) {
    val info = ObdManager.startInfo
    val rpmHz = ObdManager.rows.firstOrNull { it.pid == 0x0C }?.hz
    DashCard("Car and data", modifier) {
        Line("Engine", if (d.engineRunning) "running" else if (d.rpm != null) "off" else "unknown")
        Line("Fault codes", info?.faultCodes?.let { if (it.isEmpty()) "none stored" else it.joinToString(", ") } ?: "—")
        Line("Protocol", info?.protocol ?: "—")
        Line("Values from car", info?.let { "${it.supported.size} supported" } ?: "—")
        Line("Update rate", rpmHz?.let { "rpm ${f1(it)}/s" } ?: "—")
        Line("Adapter voltage", info?.adapterVoltage?.let { "${f1(it)} V" } ?: "—")
        Line("VIN", info?.vin?.let { "…" + it.takeLast(6) } ?: "—")
        Line("GPS", GpsMonitor.fix?.let { "±${it.accuracyM?.toInt() ?: "?"} m, ${GpsMonitor.satellitesUsed ?: 0}/${GpsMonitor.satellitesVisible ?: 0} sats" } ?: "no fix")
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text(label, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Text(value, fontSize = 16.sp, modifier = Modifier.weight(0.55f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
}

@Composable
internal fun Tile(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(8.dp)) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
    }
}
