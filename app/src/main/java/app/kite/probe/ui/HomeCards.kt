package app.kite.probe.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.ExpenseMath
import app.kite.probe.domain.usecase.CarLimits
import app.kite.probe.obd.ObdManager
import app.kite.probe.presentation.home.HomeCard
import app.kite.probe.sensors.MotionMonitor
import app.kite.probe.sensors.MotionReading
import app.kite.probe.trip.DashState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

/**
 * The 8 detail cards behind the Home dock (plan 3.4). Read-only while the car
 * moves (rule 4): the few buttons here wait for a parked car.
 */
@Composable
fun HomeCardContent(card: HomeCard, onCarSettings: () -> Unit, onCameras: () -> Unit, onHealth: () -> Unit) {
    val d = Drive.dash
    val moving = Drive.isMoving()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (card) {
            HomeCard.MOTION -> MotionCard()
            HomeCard.CAMERAS -> CamerasCard(moving, onCameras)
            else -> if (d == null) {
                PlainText("Starting…", muted = true)
            } else {
                when (card) {
                    HomeCard.ENGINE -> {
                        EngineCard(d, columns = 2)
                        AllValuesCard()
                    }
                    HomeCard.FUEL -> {
                        FuelCard(d)
                        FuelCostCard(d)
                    }
                    HomeCard.TEMPS -> TempsCard(d)
                    HomeCard.TRIP -> TripCard(d, moving)
                    HomeCard.ELECTRICAL -> ElectricalCard(d)
                    HomeCard.CODES -> CodesCard(d, moving, onHealth)
                    else -> Unit
                }
            }
        }
        if (card == HomeCard.TRIP && d != null) ServiceCard(d, moving, onCarSettings)
    }
}

/** Tiles in rows of three. */
@Composable
private fun Tiles(items: List<Pair<String, String>>) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth()) {
            row.forEach { (k, v) -> Tile(k, v, Modifier.weight(1f)) }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun AllValuesCard() {
    val rows = ObdManager.rows.filter { it.value != null }
    DashCard("Everything the car reports") {
        if (rows.isEmpty()) {
            Note("Connect the OBD adapter to see every value the car offers.")
        } else {
            Tiles(rows.map { r -> r.label to "${if (abs(r.value!!) >= 100) f0(r.value) else f1(r.value)} ${r.unit}".trim() })
        }
    }
}

@Composable
private fun FuelCostCard(d: DashState) {
    val price = ExpenseMath.lastFuelPrice(ExpensesStore.all)
    val now = ExpenseMath.fuelCostPerKm(price, d.instantKmPerL)
    val avg = ExpenseMath.fuelCostPerKm(price, d.tripAvgKmPerL)
    DashCard("Fuel cost") {
        Tiles(
            listOf(
                "Price" to (price?.let { "₹${f1(it)}/L" } ?: "—"),
                "Per km now" to (now?.let { "₹${f1(it)}" } ?: "—"),
                "Per km, trip" to (avg?.let { "₹${f1(it)}" } ?: "—"),
            ),
        )
        if (price == null) Note("Add a fuel fill with litres under Expenses to see the cost per km.")
    }
}

@Composable
private fun TempsCard(d: DashState) {
    val context = LocalContext.current
    var device by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            device = batteryTempC(context)
            delay(5_000)
        }
    }
    DashCard("Temperatures") {
        Tiles(
            listOf(
                "Coolant" to (d.coolantC?.let { "${f0(it)} °C" } ?: "—"),
                "Intake air" to (d.intakeC?.let { "${f0(it)} °C" } ?: "—"),
                "Engine oil" to (d.oilTempC?.let { "${f0(it)} °C" } ?: "not reported"),
                "Outside" to (d.ambientC?.let { "${f0(it)} °C" } ?: "not reported"),
                "This device" to (device?.let { "${f0(it)} °C" } ?: "no sensor"),
            ),
        )
        val coolant = d.coolantC
        Note(
            when {
                coolant == null -> "The car has not sent a coolant temperature yet."
                CarLimits.coolantHot(coolant) == true -> "Engine too hot: stop safely and let it cool."
                CarLimits.coolantCold(coolant) == true -> "Engine still warming up: drive gently."
                else -> "Engine at normal temperature."
            },
        )
        if ((device ?: 0.0) >= CarLimits.DEVICE_HOT_C) Note("This device is hot. Keep it out of direct sun.")
    }
}

private fun batteryTempC(context: Context): Double? = runCatching {
    val i: Intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
    if (!i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)) return null
    val tenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
    if (tenths == Int.MIN_VALUE || tenths <= 0) null else tenths / 10.0
}.getOrNull()

@Composable
private fun ElectricalCard(d: DashState) {
    val info = ObdManager.startInfo
    DashCard("Electrical") {
        Tiles(
            listOf(
                "Battery" to (d.voltage?.let { "${f1(it)} V" } ?: "—"),
                "Adapter read" to (info?.adapterVoltage?.let { "${f1(it)} V" } ?: "—"),
                "Engine" to if (d.engineRunning) "running" else "off",
            ),
        )
        Note(CarLimits.charging(d.voltage, d.engineRunning) ?: "No battery voltage yet.")
        Note("Engine running: 13.2–14.8 V is normal. Engine off: 12.2 V or more is a healthy battery.")
    }
}

@Composable
private fun CodesCard(d: DashState, moving: Boolean, onHealth: () -> Unit) {
    val h = Health.now()
    DashCard("Fault codes") {
        Tiles(
            listOf(
                "Check-engine lamp" to when (d.checkEngineOn) {
                    true -> "ON"
                    false -> "off"
                    null -> "—"
                },
                "Stored codes" to (d.storedCodes?.toString() ?: "—"),
                "Verdict" to h.verdict.title,
            ),
        )
        if (h.codes.isEmpty()) Note(if (d.storedCodes == null) "Connect the OBD adapter to read fault codes." else "No stored fault codes.")
    }
    h.codes.forEach { CodeCard(it) }
    OutlinedButton(onClick = onHealth, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
        Text(if (moving) "Car health (park first)" else "Car health", fontSize = 16.sp)
    }
}

@Composable
private fun MotionCard() {
    val context = LocalContext.current
    val hasSensors = remember {
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }
    var r by remember { mutableStateOf<MotionReading?>(null) }
    if (hasSensors) {
        DisposableEffect(Unit) {
            val m = MotionMonitor(context) { r = it }
            m.start()
            onDispose { m.stop() }
        }
    }
    DashCard("Motion") {
        if (!hasSensors) {
            Note("This device has no motion sensors (the car unit in field report 1 has none). A phone or tablet with sensors shows g-force, tilt and compass here.")
            return@DashCard
        }
        val g = r?.linearAccel?.let { it / 9.81f }
        Tiles(
            listOf(
                "g-force" to (g?.let { String.format(Locale.ENGLISH, "%.2f g", it) } ?: "—"),
                "Tilt front/back" to (r?.pitchDeg?.let { "${f0(it.toDouble())}°" } ?: "—"),
                "Tilt side" to (r?.rollDeg?.let { "${f0(it.toDouble())}°" } ?: "—"),
                "Compass" to (r?.headingDeg?.let { "${f0(it.toDouble())}° ${compass(it)}" } ?: "no compass"),
                "Turning" to (r?.turnRateDegPerSec?.let { "${f0(it.toDouble())}°/s" } ?: "—"),
            ),
        )
        Note("Measured by this device, so mount it firmly for steady numbers.")
    }
}

private fun compass(deg: Float): String {
    val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return names[(((deg % 360 + 360) % 360 + 22.5f) / 45f).toInt() % 8]
}

@Composable
private fun CamerasCard(moving: Boolean, onCameras: () -> Unit) {
    val context = LocalContext.current
    val cams = remember { cameraList(context) }
    DashCard("Cameras") {
        if (cams.isEmpty()) {
            Note("No cameras found through Android's camera service.")
        } else {
            cams.forEach { (id, facing) -> Line("Camera $id", facing) }
        }
        Note("Live pictures open on the Cameras page, for a parked car.")
    }
    OutlinedButton(onClick = onCameras, enabled = !moving, modifier = Modifier.fillMaxWidth()) {
        Text(if (moving) "Cameras (park first)" else "Open cameras", fontSize = 16.sp)
    }
}

private fun cameraList(context: Context): List<Pair<String, String>> = runCatching {
    val cm = context.getSystemService(CameraManager::class.java) ?: return emptyList()
    cm.cameraIdList.map { id ->
        val facing = runCatching { cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
        id to when (facing) {
            CameraCharacteristics.LENS_FACING_FRONT -> "front"
            CameraCharacteristics.LENS_FACING_BACK -> "back"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
            else -> "unknown direction"
        }
    }
}.getOrDefault(emptyList())
