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
import androidx.compose.runtime.produceState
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
import app.kite.probe.domain.model.CatalogueCar
import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.CatalogueFill
import app.kite.probe.domain.usecase.Place
import app.kite.probe.domain.usecase.RtoList
import app.kite.probe.presentation.profile.LocalAppContainer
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

internal fun f0(v: Double?) = v?.roundToInt()?.toString() ?: "—"
internal fun f1(v: Double?) = if (v == null) "—" else String.format(Locale.ROOT, "%.1f", v)
internal fun duration(sec: Double): String {
    val s = sec.toLong()
    return if (s >= 3600) String.format(Locale.ROOT, "%d h %02d min", s / 3600, (s % 3600) / 60) else String.format(Locale.ROOT, "%d min %02d s", s / 60, s % 60)
}

// ---------------------------------------------------------------- OBD-II

@Composable
fun ObdScreen(onBack: () -> Unit, onHelper: () -> Unit = {}, onDashboard: () -> Unit) {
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
            PlainText("Read only. ${AppBrand.name} never clears fault codes or changes anything in the car.", muted = true)
            if (m.state == ObdState.OFF || m.state == ObdState.FAILED) {
                SectionTitle("Connect")
                BigButton("Find and pair an adapter (helper)", onClick = onHelper)
                PermissionGate(Perms.BLUETOOTH, "${AppBrand.name} needs the \"Nearby devices\" permission to talk to the paired OBD adapter.") {
                    val problem = m.bluetoothState(context)
                    if (problem != null) {
                        PlainText(problem)
                    } else {
                        val devices = m.pairedDevices(context)
                        if (devices.isEmpty()) {
                            PlainText("No paired devices. Use the helper above to find and pair the adapter.")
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
        if (info != null && info.supported.isNotEmpty()) {
            item {
                // OBD LAB (plan step 2.11): every Mode 01 value the car offers, read or not.
                SectionTitle("Values the car offers (${info.supported.size})")
                val known = app.kite.probe.obd.Pids.ALL.associateBy { it.pid }
                Text(
                    info.supported.sorted().joinToString("\n") { pid ->
                        String.format(Locale.ROOT, "01%02X  ", pid) + (known[pid]?.label ?: "not read by Kite yet")
                    },
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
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

fun obdStatus() = when {
    ObdManager.isDemo -> null
    else -> when (ObdManager.state) {
        ObdState.RUNNING -> if (ObdManager.startInfo?.supported.isNullOrEmpty()) app.kite.probe.report.Status.PARTIAL else app.kite.probe.report.Status.OK
    ObdState.RETRYING -> app.kite.probe.report.Status.PARTIAL
        ObdState.FAILED -> app.kite.probe.report.Status.FAILED
        else -> null
    }
}

// ---------------------------------------------------------------- Location

@Composable
fun LocationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val g = GpsMonitor
    Page(title = "Location", onBack = onBack) {
        item {
            PermissionGate(Perms.LOCATION, "${AppBrand.name} uses GPS for speed and to judge GPS quality. Locations stay on this tablet.", onGranted = { g.start(context) }) {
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

// ---------------------------------------------------------------- Car settings

@Composable
fun CarProfileScreen(onBack: () -> Unit) {
    val p = Drive.profile
    val moving = Drive.isMoving()
    val context = LocalContext.current
    val carData = LocalAppContainer.current.carData
    val catalogue by produceState(CarCatalogue.EMPTY) { value = carData.catalogue() }
    val rto by produceState(RtoList.EMPTY) { value = carData.rtoList() }
    var carId by remember { mutableStateOf(p.catalogueId) }
    var picking by remember { mutableStateOf<String?>(null) }
    var pickBrand by remember { mutableStateOf("") }
    var pickModel by remember { mutableStateOf("") }
    var listNote by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf(p.name) }
    var plate by remember { mutableStateOf(p.plate ?: "") }
    var make by remember { mutableStateOf(p.make ?: "") }
    var model by remember { mutableStateOf(p.model ?: "") }
    var variant by remember { mutableStateOf(p.variant ?: "") }
    var year by remember { mutableStateOf(p.year?.toString() ?: "") }
    var answer by remember { mutableStateOf("") }
    var aiNote by remember { mutableStateOf<String?>(null) }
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
            Field("Registration number (as on the plate)", plate, KeyboardType.Text) { plate = it.uppercase().take(16) }
            if (plate.isNotBlank()) PlainText(plateNote(plate, rto), muted = true)
            SectionTitle("Your car")
            if (!catalogue.isEmpty) {
                PlainText("Pick your car from Kite's list (${catalogue.brands().size} brands, ${catalogue.cars.size} variants), or type it below.", muted = true)
                OutlinedButton(enabled = !moving, onClick = { picking = "brand" }) { Text("Choose from the list") }
            }
            Field("Make (for example Maruti Suzuki)", make, KeyboardType.Text) { make = it }
            Field("Model (for example Swift)", model, KeyboardType.Text) { model = it }
            Field("Variant (for example VXi)", variant, KeyboardType.Text) { variant = it }
            Field("Year", year, KeyboardType.Number) { year = it.filter(Char::isDigit).take(4) }
            listNote?.let { PlainText(it) }
            val listed = catalogue.byId(carId)?.takeIf { it.brand == make.trim() && it.model == model.trim() && it.variant == variant.trim() }
                ?: catalogue.find(make, model, variant)
            listed?.let { CatalogueCarCard(it) }
            SectionTitle("Fill in with your AI app")
            PlainText("Kite writes a question about this model for your own Gemini app (or any AI app). Copy its whole answer, paste it below, and check each value before saving.", muted = true)
            OutlinedButton(enabled = make.isNotBlank() && model.isNotBlank(), onClick = {
                askAiApp(context, app.kite.probe.domain.usecase.AskAi.carPrompt(app.kite.probe.domain.usecase.CarAsk(make, model, variant, year, fuel)))
            }) { Text("Ask Gemini") }
            OutlinedTextField(
                value = answer,
                onValueChange = { answer = it.take(8000) },
                label = { Text("Paste the answer here") },
                minLines = 2,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            Row {
                OutlinedButton(onClick = { clipboardText(context)?.let { answer = it.take(8000) } }, modifier = Modifier.padding(end = 6.dp)) { Text("Paste") }
                OutlinedButton(enabled = answer.isNotBlank(), onClick = {
                    val r = app.kite.probe.domain.usecase.AskAi.read(answer)
                    val sp = r.specs
                    sp.fuel?.let { fuel = it }
                    sp.tankLitres?.let { tank = it.toString() }
                    sp.engineLitres?.let { engine = it.toString() }
                    sp.redlineRpm?.let { redline = it.toString() }
                    sp.kmPerLitre?.let { typical = it.toString() }
                    sp.oilIntervalKm?.let { intervalKm = it.roundToInt().toString() }
                    sp.oilIntervalMonths?.let { intervalMonths = it.toString() }
                    aiNote = (if (sp.filled.isEmpty()) "Nothing filled in." else "From the AI, please check: " + sp.filled.joinToString() + ". Not saved yet.") +
                        r.notes.joinToString("") { " $it" }
                    app.kite.probe.log.AppLog.i("car", "AI answer read: filled ${sp.filled.size}, skipped ${r.notes.size}")
                }) { Text("Use these values") }
            }
            aiNote?.let { PlainText(it) }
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
            PlainText(redlineNote(p.highestRpmSeen, redline.toIntOrNull()), muted = true)
            Field("Typical economy (km/L, for range)", typical, KeyboardType.Decimal) { typical = it }
            SectionTitle("Odometer and oil")
            Field("Odometer now (km, from the car's display)", odometer, KeyboardType.Number) { odometer = it }
            val obdOdo = ObdManager.poller?.fresh(0xA6)?.takeIf { !ObdManager.isDemo }
            if (obdOdo != null) {
                OutlinedButton(onClick = { odometer = obdOdo.roundToInt().toString() }) { Text("Use the car's own reading: ${obdOdo.roundToInt()} km") }
            } else {
                PlainText("Most cars do not report the odometer over OBD; type it from the display.", muted = true)
            }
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
                        make = make.trim().ifEmpty { null },
                        model = model.trim().ifEmpty { null },
                        variant = variant.trim().ifEmpty { null },
                        catalogueId = listed?.id,
                        year = year.toIntOrNull()?.takeIf { it in 1950..2100 },
                        plate = plate.trim().ifEmpty { null }?.let { t -> (app.kite.probe.domain.usecase.Plates.check(t) as? app.kite.probe.domain.usecase.PlateCheck.State)?.text ?: (app.kite.probe.domain.usecase.Plates.check(t) as? app.kite.probe.domain.usecase.PlateCheck.Bharat)?.text ?: t },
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

    when (picking) {
        "brand" -> PickDialog("Brand", catalogue.brands().map { Place(it, it) }, onDismiss = { picking = null }) { b ->
            pickBrand = b.name
            picking = "model"
        }
        "model" -> PickDialog("$pickBrand: model", catalogue.models(pickBrand).map { Place(it, it) }, onDismiss = { picking = null }) { m ->
            pickModel = m.name
            picking = "variant"
        }
        "variant" -> PickDialog(
            "$pickBrand $pickModel: variant",
            catalogue.variants(pickBrand, pickModel).map { Place(it.id, "${it.variant} · ${it.fuel} · ${it.gearbox}") },
            onDismiss = { picking = null },
        ) { v ->
            picking = null
            val car = catalogue.byId(v.code) ?: return@PickDialog
            carId = car.id
            make = car.brand
            model = car.model
            variant = car.variant
            val f = CatalogueFill.from(car)
            f.fuel?.let { fuel = it }
            f.tankLitres?.let { tank = it.toString() }
            f.engineLitres?.let { engine = it.toString() }
            f.kmPerLitre?.let { typical = it.toString() }
            listNote = (if (f.filled.isEmpty()) "Make, model and variant filled in." else "From Kite's list, please check: " + f.filled.joinToString() + ". Not saved yet.") +
                f.notes.joinToString("") { " $it" }
            app.kite.probe.log.AppLog.i("car", "Catalogue car picked: ${car.id}, filled ${f.filled.size}")
        }
    }
}

/** Brochure facts for the picked car (plan 4.4). Read-only; the fields above are what Kite uses. */
@Composable
private fun CatalogueCarCard(c: CatalogueCar) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(c.name, fontWeight = FontWeight.SemiBold)
            val lines = listOfNotNull(
                listOf(c.body, c.fuel, c.gearbox, c.drive).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null },
                if (c.electric) {
                    listOfNotNull(c.batteryKwh?.let { "battery ${f1(it)} kWh" }, c.evRangeKm?.let { "claimed range $it km" }).joinToString(", ").ifEmpty { null }
                } else {
                    listOfNotNull(c.engineCc?.let { "$it cc" }, c.cylinders?.let { "$it cylinders" }, c.engineCode).joinToString(", ").ifEmpty { null }
                },
                listOfNotNull(c.powerPs?.let { "${f0(it)} PS" }, c.torqueNm?.let { "${f0(it)} Nm" }).joinToString(", ").ifEmpty { null },
                c.tankLitres?.let { "Tank ${f0(it)} L" + (c.claimedKmpl?.let { k -> ", claimed ${f1(k)} ${if (c.cng) "km/kg" else "km/L"}" } ?: "") },
                c.tyreFront?.let { "Tyres $it" + (c.tyreRear?.takeIf { r -> r != it }?.let { r -> " front, $r rear" } ?: "") },
                if (c.lengthMm != null && c.widthMm != null && c.heightMm != null) "Size ${c.lengthMm} × ${c.widthMm} × ${c.heightMm} mm" else null,
                listOfNotNull(c.wheelbaseMm?.let { "wheelbase $it mm" }, c.groundClearanceMm?.let { "ground clearance $it mm" }).joinToString(", ").ifEmpty { null },
                listOfNotNull(c.kerbKg?.let { "Kerb weight $it kg" }, c.bootLitres?.let { "boot $it L" }, c.turningRadiusM?.let { "turning radius ${f1(it)} m" }).joinToString(", ").ifEmpty { null },
            )
            lines.forEach { Text(it, fontSize = 14.sp) }
            Text(
                "Brochure figures" + (c.specYear?.let { " for the $it model" } ?: "") + ". Older cars of the same name may differ; your RC and owner's manual come first.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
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

/** One line under the plate field: the tidy form and its RTO, or what looks wrong. */
private fun plateNote(text: String, rto: RtoList): String = when (val c = app.kite.probe.domain.usecase.Plates.check(text)) {
    is app.kite.probe.domain.usecase.PlateCheck.State ->
        "Looks right: ${c.text}" + (if (c.oldCode) " (an older state code, still valid)" else "") +
            (rto.forPlate(c)?.let { ". ${it.code}: ${RtoList.describe(it)}" } ?: if (rto.isEmpty) "" else ". Kite's list has no office for this code.")
    is app.kite.probe.domain.usecase.PlateCheck.Bharat -> "Looks right: ${c.text}, Bharat series from ${c.year}"
    is app.kite.probe.domain.usecase.PlateCheck.Problem -> c.reason + " You can still save it."
}

/**
 * Hands the question to the Gemini app, or any app through the share sheet,
 * and copies it too (plan 4.7). Kite itself never goes online for this.
 */
private fun askAiApp(context: android.content.Context, prompt: String) {
    context.getSystemService(android.content.ClipboardManager::class.java)
        ?.setPrimaryClip(android.content.ClipData.newPlainText("Question for the AI", prompt))
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, prompt)
    try {
        context.startActivity(android.content.Intent(send).setPackage("com.google.android.apps.bard").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        app.kite.probe.log.AppLog.i("car", "Question handed to the Gemini app")
    } catch (e: android.content.ActivityNotFoundException) {
        context.startActivity(android.content.Intent.createChooser(send, "Ask an AI app").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        app.kite.probe.log.AppLog.i("car", "No Gemini app; question shared through the share sheet")
    }
}

private fun clipboardText(context: android.content.Context): String? =
    context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }

/** Under the red-line field: what Kite has seen over OBD (plan 4.5). */
private fun redlineNote(highest: Double, typed: Int?): String = when {
    highest < 1000 -> "Kite learns the highest engine speed it sees over OBD. Brochures rarely give the red line; the rev counter's red band shows it."
    typed != null && highest > typed -> "Seen up to ${highest.roundToInt()} rpm, above this red line. Check the rev counter's red band."
    else -> "Highest seen over OBD so far: ${highest.roundToInt()} rpm."
}
