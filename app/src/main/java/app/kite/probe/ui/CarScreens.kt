package app.kite.probe.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.Show
import app.kite.probe.location.GpsMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.report.CrossCheckApp
import app.kite.probe.report.CrossCheckCar
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.DashState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.Level
import app.kite.probe.trip.ServiceState
import app.kite.probe.trip.Warnings
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.roundToInt

private fun f0(v: Double?) = v?.roundToInt()?.toString() ?: "—"
private fun f1(v: Double?) = if (v == null) "—" else String.format(Locale.ROOT, "%.1f", v)
private fun duration(sec: Double): String {
    val s = sec.toLong()
    return if (s >= 3600) String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60) else String.format(Locale.ROOT, "%d min %02d s", s / 60, s % 60)
}

// ---------------------------------------------------------------- OBD-II

@Composable
fun ObdScreen(onBack: () -> Unit, onDashboard: () -> Unit) {
    val context = LocalContext.current
    val m = ObdManager
    val info = m.startInfo
    Page(title = "OBD-II", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(obdStatus(), running = m.state == ObdState.CONNECTING || m.state == ObdState.STARTING)
                Text(m.source ?: "", fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
            }
            PlainText(m.statusText)
            PlainText("Read only. Kite never clears fault codes or changes anything in the car.", muted = true)
            if (m.state == ObdState.OFF || m.state == ObdState.FAILED) {
                SectionTitle("Connect")
                PermissionGate(Perms.BLUETOOTH, "Kite needs the \"Nearby devices\" permission to talk to the paired OBD adapter.") {
                    val problem = m.bluetoothState(context)
                    if (problem != null) {
                        PlainText(problem)
                    } else {
                        val devices = m.pairedDevices(context)
                        if (devices.isEmpty()) {
                            PlainText("No paired devices. Pair the adapter first: tablet Settings → Bluetooth → Android-Vlink, PIN 1234.")
                        }
                        devices.forEach { (name, address) ->
                            BigButton(if (m.looksLikeObd(name)) "Connect to $name" else "Connect to $name (not an OBD name)") {
                                m.connectBluetooth(context, name, address)
                            }
                        }
                    }
                }
                OutlinedButton(onClick = { m.connectDemo(context) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp)) {
                    Text("Use the demo car (simulated, no adapter needed)", fontSize = 16.sp)
                }
            } else {
                BigButton("Open the car dashboard", onClick = onDashboard)
                OutlinedButton(onClick = { m.disconnect() }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Disconnect", fontSize = 18.sp)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                Text("Ask for several values at once (CAN cars)", fontSize = 16.sp, modifier = Modifier.weight(1f))
                Switch(checked = m.multiPid, onCheckedChange = { m.changeMultiPid(it) })
            }
            m.multiPidResult?.let { PlainText(if (it) "Several-at-once requests work on this car." else "This car refused several-at-once requests; using one at a time.", muted = true) }
        }
        if (info != null) {
            item {
                SectionTitle("Adapter and car")
                KeyValue("Adapter chip", Show.value(info.elmVersion))
                KeyValue("Adapter says", Show.value(info.description))
                KeyValue("Voltage at the port", info.adapterVoltage?.let { "$it V" } ?: Show.NOT_AVAILABLE)
                KeyValue("Protocol", "${Show.value(info.protocol)} (${Show.value(info.protocolNumber)})")
                KeyValue("Values the car offers", info.supported.size.toString())
                KeyValue("VIN", Show.value(info.vin))
                KeyValue("Stored fault codes", if (info.faultCodes.isEmpty()) "none" else info.faultCodes.joinToString(", "))
                info.notes.forEach { PlainText("• $it", muted = true) }
                SectionTitle("Live values")
            }
            items(m.rows) { r ->
                KeyValue(
                    "${r.label} (01${String.format(Locale.ROOT, "%02X", r.pid)})",
                    (if (r.value == null) "—" else String.format(Locale.ROOT, "%.1f %s", r.value, r.unit)) +
                        String.format(Locale.ROOT, "\n%.1f /s · %s ms", r.hz, r.rttMs?.toString() ?: "—") +
                        if (r.noData > 0) " · ${r.noData}× no data" else "",
                )
            }
        }
        item {
            SectionTitle("Adapter conversation (latest)")
            m.rawTail.takeLast(30).forEach {
                Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

fun obdStatus() = when (ObdManager.state) {
    ObdState.RUNNING -> app.kite.probe.report.Status.OK
    ObdState.RETRYING -> app.kite.probe.report.Status.PARTIAL
    ObdState.FAILED -> app.kite.probe.report.Status.FAILED
    else -> null
}

// ---------------------------------------------------------------- Location

@Composable
fun LocationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val g = GpsMonitor
    Page(title = "Location", onBack = onBack) {
        item {
            PermissionGate(Perms.LOCATION, "Kite uses GPS for speed and to judge GPS quality. Locations stay on this tablet.", onGranted = { g.start(context) }) {
                LaunchedEffect(Unit) { g.start(context) }
                g.problem?.let { PlainText(it) }
                val f = g.fix
                KeyValue("Fix", if (f == null) "waiting for satellites (go outside, give it a minute)" else "yes, ${g.fixCount} fixes so far")
                KeyValue("Satellites used / seen", "${Show.value(g.satellitesUsed)} / ${Show.value(g.satellitesVisible)} (best ${g.maxSatellitesUsed})")
                KeyValue("Constellations", g.constellations.joinToString(", ").ifEmpty { Show.NOT_AVAILABLE })
                KeyValue("Accuracy", f?.accuracyM?.let { String.format(Locale.ROOT, "%.1f m", it) } ?: Show.NOT_AVAILABLE)
                KeyValue("Speed", f?.speedKmh?.let { String.format(Locale.ROOT, "%.1f km/h", it) } ?: Show.NOT_AVAILABLE)
                KeyValue("Bearing", f?.bearingDeg?.let { String.format(Locale.ROOT, "%.0f°", it) } ?: Show.NOT_AVAILABLE)
                KeyValue("Altitude", f?.altitudeM?.let { String.format(Locale.ROOT, "%.0f m", it) } ?: Show.NOT_AVAILABLE)
                KeyValue("Position (rounded)", f?.let { String.format(Locale.ROOT, "%.3f, %.3f", it.latitude, it.longitude) } ?: Show.NOT_AVAILABLE)
                KeyValue("Raw GNSS measurements", Show.value(g.rawMeasurements(context)))
                PlainText("Every fix is written to gps.csv in this session's folder.", muted = true)
            }
        }
    }
}

// ---------------------------------------------------------------- Dashboard

private enum class SpeedSource(val label: String) { OBD("OBD"), GPS("GPS"), BOTH("Both") }

@Composable
fun DashboardScreen(onBack: () -> Unit, onSettings: () -> Unit, onObd: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        if (GpsMonitor.hasPermission(context)) GpsMonitor.start(context)
        onDispose { view.keepScreenOn = false }
    }
    var src by rememberSaveable { mutableStateOf(SpeedSource.BOTH) }
    val d = Drive.dash
    val prof = Drive.profile
    val moving = Drive.isMoving()

    Page(title = "Car dashboard", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val obd = when (ObdManager.state) {
                    ObdState.RUNNING -> if (ObdManager.isDemo) "OBD: demo car" else "OBD: connected"
                    ObdState.OFF -> "OBD: off"
                    ObdState.FAILED -> "OBD: stopped"
                    else -> "OBD: connecting…"
                }
                val gps = when {
                    !GpsMonitor.running -> "GPS: off"
                    GpsMonitor.fix == null -> "GPS: no fix"
                    else -> "GPS: ${GpsMonitor.satellitesUsed ?: 0} sats"
                }
                Text("$obd · $gps", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                SpeedSource.entries.forEach { s ->
                    val selected = s == src
                    OutlinedButton(onClick = { src = s }, modifier = Modifier.padding(start = 4.dp)) {
                        Text(if (selected) "● ${s.label}" else s.label, fontSize = 15.sp)
                    }
                }
            }
            if (ObdManager.state == ObdState.OFF) {
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        PlainText("No OBD connection. The dashboard can show GPS speed only.")
                        BigButton("Connect the OBD adapter", onClick = onObd)
                        OutlinedButton(onClick = { ObdManager.connectDemo(context) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Try the demo car", fontSize = 16.sp)
                        }
                    }
                }
            }
        }
        if (d == null) {
            item { PlainText("Starting…", muted = true) }
            return@Page
        }
        item { Cluster(d, src, prof.redlineRpm) }
        item { Lamps(d) }
        item { Bars(d) }
        item { TripPanel(d, moving) }
        item { ServicePanel(d, moving, onSettings) }
        item {
            PlainText(
                "Nothing here needs a tap while driving. Settings, trip reset and cross-checks are for a parked car or a passenger.",
                muted = true,
            )
        }
    }
}

@Composable
private fun Cluster(d: DashState, src: SpeedSource, redline: Int) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth > 700.dp
        val gauge = if (wide) minOf(maxWidth * 0.42f, 360.dp) else maxWidth * 0.49f
        val speed = when (src) {
            SpeedSource.OBD -> d.speedObd
            SpeedSource.GPS -> d.speedGps
            SpeedSource.BOTH -> d.speedObd ?: d.speedGps
        }
        val second = if (src == SpeedSource.BOTH) {
            if (d.speedObd != null) "GPS ${f0(d.speedGps)}" else if (d.speedGps != null) "(GPS only)" else null
        } else {
            null
        }
        val rpmMax = maxOf(8000.0, (redline + 1000).toDouble())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            DialGauge(
                value = speed, min = 0.0, max = 180.0, step = 20.0, label = "speed (${src.label})",
                valueText = f0(speed), unit = "km/h", size = gauge, secondary = second,
            )
            DialGauge(
                value = d.rpm, min = 0.0, max = rpmMax, step = 1000.0, label = "engine",
                valueText = f0(d.rpm), unit = "rpm", size = gauge, redFrom = redline.toDouble(),
                tickLabel = { (it / 1000).toInt().toString() },
            )
        }
    }
}

@Composable
private fun Lamps(d: DashState) {
    val cool = Warnings.coolant(d.coolantC)
    val volt = Warnings.voltage(d.voltage, d.engineRunning)
    val fuel = Warnings.fuel(d.fuelPct)
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val codes = d.storedCodes?.let { if (it > 0) " ($it)" else "" } ?: ""
        Lamp("CHECK ENGINE$codes", d.checkEngineOn, DashColors.warn, Modifier.weight(1.4f))
        Lamp("HOT", if (cool == Level.UNKNOWN) null else cool == Level.HIGH, DashColors.bad, Modifier.weight(1f))
        Lamp("BATTERY", if (volt == Level.UNKNOWN) null else volt != Level.NORMAL, DashColors.bad, Modifier.weight(1f))
        Lamp("FUEL", if (fuel == Level.UNKNOWN) null else fuel == Level.LOW, DashColors.warn, Modifier.weight(1f))
        val oil = when (d.oil.state) {
            ServiceState.UNKNOWN -> null
            ServiceState.OK -> false
            else -> true
        }
        Lamp("OIL CHANGE", oil, if (d.oil.state == ServiceState.OVERDUE) DashColors.bad else DashColors.warn, Modifier.weight(1.3f))
    }
}

@Composable
private fun Bars(d: DashState) {
    fun frac(v: Double?, lo: Double, hi: Double) = v?.let { ((it - lo) / (hi - lo)).toFloat() }
    Row(Modifier.fillMaxWidth()) {
        BarGauge(
            "Coolant", d.coolantC?.let { "${f0(it)} °C" } ?: "—", frac(d.coolantC, 40.0, 130.0),
            DashColors.forLevel(Warnings.coolant(d.coolantC), lowIsCold = true), Modifier.weight(1f),
            detail = when (Warnings.coolant(d.coolantC)) {
                Level.LOW -> "warming up"
                Level.HIGH -> "too hot: stop safely"
                else -> null
            },
        )
        BarGauge(
            "Fuel", d.fuelPct?.let { "${f0(it)} %" } ?: "not reported", frac(d.fuelPct, 0.0, 100.0),
            DashColors.forLevel(Warnings.fuel(d.fuelPct)), Modifier.weight(1f),
            detail = d.litresLeft?.let { "${f1(it)} L left · range ${f0(d.rangeKm)} km" },
        )
    }
    Row(Modifier.fillMaxWidth()) {
        BarGauge(
            "Battery", d.voltage?.let { "${f1(it)} V" } ?: "—", frac(d.voltage, 10.0, 16.0),
            DashColors.forLevel(Warnings.voltage(d.voltage, d.engineRunning)), Modifier.weight(1f),
            detail = if (d.engineRunning) "charging range 13.2–14.8 V" else "engine off: 12.2 V or more is healthy",
        )
        if (d.oilTempC != null) {
            BarGauge("Oil temperature", "${f0(d.oilTempC)} °C", frac(d.oilTempC, 40.0, 150.0), DashColors.forLevel(Warnings.oilTemp(d.oilTempC), lowIsCold = true), Modifier.weight(1f))
        } else {
            BarGauge("Intake air", d.intakeC?.let { "${f0(it)} °C" } ?: "—", frac(d.intakeC, -10.0, 80.0), DashColors.ok, Modifier.weight(1f), detail = "no oil temperature from this car")
        }
    }
    Row(Modifier.fillMaxWidth()) {
        BarGauge("Engine load", d.loadPct?.let { "${f0(it)} %" } ?: "—", frac(d.loadPct, 0.0, 100.0), DashColors.ok, Modifier.weight(1f))
        BarGauge("Throttle", d.throttlePct?.let { "${f0(it)} %" } ?: "—", frac(d.throttlePct, 0.0, 100.0), DashColors.ok, Modifier.weight(1f))
        BarGauge(
            "Manifold", d.mapKpa?.let { "${f0(it)} kPa" } ?: "—", frac(d.mapKpa, 0.0, 120.0), DashColors.ok, Modifier.weight(1f),
            detail = d.ambientC?.let { "outside ${f0(it)} °C" },
        )
    }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(8.dp)) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TripPanel(d: DashState, moving: Boolean) {
    SectionTitle("Trip computer")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            val now = when {
                d.instantKmPerL != null -> "${f1(d.instantKmPerL)} km/L"
                d.litresPerHour != null && d.engineRunning -> "idle ${f1(d.litresPerHour)} L/h"
                else -> "—"
            }
            Row {
                Tile("Economy now", now, Modifier.weight(1f))
                Tile("Trip average", d.tripAvgKmPerL?.let { "${f1(it)} km/L" } ?: "after 0.5 km", Modifier.weight(1f))
                Tile("Fuel used", "${f1(d.tripFuelL)} L", Modifier.weight(1f))
            }
            Row {
                Tile("Distance", "${f1(d.tripKm)} km", Modifier.weight(1f))
                Tile("Driving time", duration(d.tripMovingSec), Modifier.weight(1f))
                Tile("Idle time", duration(d.tripIdleSec), Modifier.weight(1f))
            }
            Row {
                Tile("Average speed", d.tripAvgSpeed?.let { "${f0(it)} km/h" } ?: "—", Modifier.weight(1f))
                Tile("Top speed", "${f0(d.tripMaxSpeed)} km/h", Modifier.weight(1f))
                Tile("Range", d.rangeKm?.let { "${f0(it)} km" } ?: "—", Modifier.weight(1f))
            }
            PlainText(
                "Fuel flow from: ${d.fuelFlowSource ?: "nothing yet"}" + (d.rangeBasis?.let { ". Range uses $it" } ?: "") + ".",
                muted = true,
            )
            OutlinedButton(onClick = { Drive.resetTrip() }, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
                Text(if (moving) "Reset trip (park first)" else "Reset trip", fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun ServicePanel(d: DashState, moving: Boolean, onSettings: () -> Unit) {
    SectionTitle("Service")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            val oil = d.oil
            val oilText = when (oil.state) {
                ServiceState.UNKNOWN -> "set the last oil change in Car settings"
                else -> listOfNotNull(
                    oil.dueInKm?.let { if (it >= 0) "in ${f0(it)} km" else "${f0(-it)} km overdue" },
                    oil.dueInDays?.let { if (it >= 0) "in $it days" else "${-it} days overdue" },
                ).joinToString(" or ")
            }
            Row {
                Tile("Odometer", d.odometerKm?.let { "${f0(it)} km" } ?: "set in Car settings", Modifier.weight(1f))
                Tile("Oil change due", oilText, Modifier.weight(1.4f))
                Tile("Engine hours", f1(d.engineHours), Modifier.weight(0.8f))
            }
            BigButton(if (moving) "Car settings (park first)" else "Car settings", enabled = !moving, onClick = onSettings)
        }
    }
}

// ---------------------------------------------------------------- Car settings

@Composable
fun CarProfileScreen(onBack: () -> Unit) {
    val p = Drive.profile
    val moving = Drive.isMoving()
    var name by remember { mutableStateOf(p.name) }
    var fuel by remember { mutableStateOf(p.fuelType) }
    var tank by remember { mutableStateOf(p.tankLitres.toString()) }
    var engine by remember { mutableStateOf(p.displacementLitres.toString()) }
    var redline by remember { mutableStateOf(p.redlineRpm.toString()) }
    var typical by remember { mutableStateOf(p.typicalKmPerLitre.toString()) }
    val odoNow = app.kite.probe.trip.Service.odometerNow(p, null)
    var odometer by remember { mutableStateOf(odoNow?.roundToInt()?.toString() ?: "") }
    var oilKm by remember { mutableStateOf(p.lastOilChangeKm?.roundToInt()?.toString() ?: "") }
    var oilDate by remember { mutableStateOf(p.lastOilChangeDate ?: "") }
    var intervalKm by remember { mutableStateOf(p.oilIntervalKm.roundToInt().toString()) }
    var intervalMonths by remember { mutableStateOf(p.oilIntervalMonths.toString()) }
    var message by remember { mutableStateOf<String?>(null) }

    Page(title = "Car settings", onBack = onBack) {
        item {
            if (moving) PlainText("The car is moving. Park to change settings.")
            PlainText("Things the car cannot report over OBD. Saved on this tablet only.", muted = true)
            Field("Car name", name, KeyboardType.Text) { name = it }
            Text("Fuel", fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
            Row {
                listOf("petrol", "diesel", "cng", "lpg").forEach { f ->
                    OutlinedButton(onClick = { fuel = f }, modifier = Modifier.padding(end = 6.dp)) { Text(if (f == fuel) "● $f" else f) }
                }
            }
            if (fuel == "cng") PlainText("CNG: fuel use cannot be worked out from air flow, so economy and range stay empty.", muted = true)
            if (fuel == "diesel") PlainText("Diesel: fuel use from air flow reads high (diesels run lean). Prefer the car's fuel-rate value if it has one.", muted = true)
            Field("Tank size (litres)", tank, KeyboardType.Decimal) { tank = it }
            Field("Engine size (litres, e.g. 1.2)", engine, KeyboardType.Decimal) { engine = it }
            Field("Red line (rpm)", redline, KeyboardType.Number) { redline = it }
            Field("Typical economy (km/L, for range)", typical, KeyboardType.Decimal) { typical = it }
            SectionTitle("Odometer and oil")
            Field("Odometer now (km, from the car's display)", odometer, KeyboardType.Number) { odometer = it }
            Field("Odometer at last oil change (km)", oilKm, KeyboardType.Number) { oilKm = it }
            Field("Date of last oil change (YYYY-MM-DD)", oilDate, KeyboardType.Text) { oilDate = it }
            OutlinedButton(onClick = {
                oilKm = odometer
                oilDate = LocalDate.now().toString()
            }) { Text("Oil changed today, at the odometer above") }
            Field("Change oil every (km)", intervalKm, KeyboardType.Number) { intervalKm = it }
            Field("…or every (months)", intervalMonths, KeyboardType.Number) { intervalMonths = it }
            message?.let { PlainText(it) }
            BigButton("Save", enabled = !moving) {
                val tankV = tank.toDoubleOrNull()
                val engineV = engine.toDoubleOrNull()
                val redV = redline.toIntOrNull()
                val typV = typical.toDoubleOrNull()
                val odoV = odometer.trim().ifEmpty { null }?.toDoubleOrNull()
                val oilKmV = oilKm.trim().ifEmpty { null }?.toDoubleOrNull()
                val dateOk = oilDate.isBlank() || runCatching { LocalDate.parse(oilDate.trim()) }.isSuccess
                val ivKm = intervalKm.toDoubleOrNull()
                val ivMo = intervalMonths.toIntOrNull()
                if (tankV == null || engineV == null || redV == null || typV == null || ivKm == null || ivMo == null || !dateOk ||
                    (odometer.isNotBlank() && odoV == null) || (oilKm.isNotBlank() && oilKmV == null)
                ) {
                    message = "Please check the numbers and the date (YYYY-MM-DD)."
                    return@BigButton
                }
                val current = Drive.profile
                val odoChanged = odoV != null && odoV.roundToInt() != odoNow?.roundToInt()
                Drive.updateProfile(
                    current.copy(
                        name = name.trim().ifEmpty { "My car" },
                        fuelType = fuel,
                        tankLitres = tankV,
                        displacementLitres = engineV,
                        redlineRpm = redV,
                        typicalKmPerLitre = typV,
                        odometerKm = if (odoChanged) odoV else current.odometerKm,
                        odometerSetAtAppKm = if (odoChanged) current.appDistanceKm else current.odometerSetAtAppKm,
                        lastOilChangeKm = oilKmV,
                        lastOilChangeDate = oilDate.trim().ifEmpty { null },
                        oilIntervalKm = ivKm,
                        oilIntervalMonths = ivMo,
                    ),
                )
                message = "Saved."
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

// ---------------------------------------------------------------- Cross-check

@Composable
fun CrossCheckScreen(onBack: () -> Unit) {
    var frozen by remember { mutableStateOf<Pair<OffsetDateTime, CrossCheckApp>?>(null) }
    var speed by remember { mutableStateOf("") }
    var rpm by remember { mutableStateOf("") }
    var coolant by remember { mutableStateOf<String?>(null) }
    var bars by remember { mutableStateOf("") }
    var barsTotal by remember { mutableStateOf("8") }
    var message by remember { mutableStateOf<String?>(null) }

    Page(title = "Cross-check", onBack = onBack) {
        item {
            PlainText("For a parked car, or a passenger. The driver watches the road.")
            PlainText("1. Tap Take reading. 2. Type what the car's own dashboard shows. 3. Save. Do this parked, after a short drive, and once at slow speed (passenger).", muted = true)
            BigButton(if (frozen == null) "Take reading" else "Take a new reading") {
                val d = Drive.dash
                frozen = OffsetDateTime.now() to CrossCheckApp(d?.speedObd, d?.speedGps, d?.rpm, d?.coolantC, d?.fuelPct)
                message = null
            }
            frozen?.let { (at, app) ->
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("App at ${at.toLocalTime().withNano(0)}", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Text("Speed OBD ${f0(app.speedObd)} · GPS ${f0(app.speedGps)} km/h · ${f0(app.rpm)} rpm", fontSize = 16.sp)
                        Text("Coolant ${f0(app.coolantC)} °C · fuel ${app.fuelPercent?.let { "${f0(it)} %" } ?: "not reported"}", fontSize = 16.sp)
                    }
                }
                Field("Car shows speed (km/h)", speed, KeyboardType.Number) { speed = it }
                Field("Car shows rpm (leave empty if no rev counter)", rpm, KeyboardType.Number) { rpm = it }
                Text("Temperature needle", fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                Row {
                    listOf("cold", "middle", "hot", "no_gauge").forEach { c ->
                        OutlinedButton(onClick = { coolant = c }, modifier = Modifier.padding(end = 6.dp)) {
                            val label = c.replace('_', ' ')
                            Text(if (c == coolant) "● $label" else label)
                        }
                    }
                }
                Field("Fuel bars lit", bars, KeyboardType.Number) { bars = it }
                Field("Fuel bars in total", barsTotal, KeyboardType.Number) { barsTotal = it }
                BigButton("Save this cross-check") {
                    CrossCheckStore.add(
                        app,
                        CrossCheckCar(
                            speed = speed.toDoubleOrNull(),
                            rpm = rpm.toDoubleOrNull(),
                            coolantPosition = coolant,
                            fuelBars = bars.toIntOrNull(),
                            fuelBarsTotal = barsTotal.toIntOrNull(),
                        ),
                        at,
                    )
                    frozen = null
                    speed = ""
                    rpm = ""
                    coolant = null
                    bars = ""
                    message = "Saved. ${CrossCheckStore.entries.size} cross-checks so far."
                }
            }
            message?.let { PlainText(it) }
            PlainText("A photo of the car's dashboard will be added with the camera screen.", muted = true)
            SectionTitle("Saved (${CrossCheckStore.entries.size})")
        }
        val saved = CrossCheckStore.entries
        items(saved.indices.reversed().toList()) { i ->
            val e = saved[i]
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(e.at.substringBefore('.').replace('T', ' '), fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text(e.differenceNotes.ifBlank { "nothing to compare" }, fontSize = 16.sp)
                    OutlinedButton(onClick = { CrossCheckStore.delete(i) }) { Text("Delete") }
                }
            }
        }
    }
}
