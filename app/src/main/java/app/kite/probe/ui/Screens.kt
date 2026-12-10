package app.kite.probe.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.CodecNames
import app.kite.probe.core.Show
import app.kite.probe.location.GpsMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.report.Codec
import app.kite.probe.report.Status
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.Drive

enum class Screen { START, DEVICE, GRAPHICS, SENSORS, LOCATION, OBD, DASHBOARD, CAR_PROFILE, CROSS_CHECK }

/**
 * Routing: a small back stack kept as "START,OBD,DASHBOARD" so it survives
 * rotation and process death. Back pops one screen.
 */
@Composable
fun ProbeApp(buildLabel: String) {
    var stack by rememberSaveable { mutableStateOf(Screen.START.name) }
    val screen = Screen.valueOf(stack.substringAfterLast(','))
    val open = { s: Screen -> stack = "$stack,${s.name}" }
    val back = { stack = stack.substringBeforeLast(',', Screen.START.name) }
    BackHandler(enabled = screen != Screen.START) { back() }
    when (screen) {
        Screen.START -> StartScreen(buildLabel, open)
        Screen.DEVICE -> DeviceScreen(back)
        Screen.GRAPHICS -> GraphicsScreen(back)
        Screen.SENSORS -> SensorsScreen(back)
        Screen.LOCATION -> LocationScreen(back)
        Screen.OBD -> ObdScreen(back) { open(Screen.DASHBOARD) }
        Screen.DASHBOARD -> DashboardScreen(back, onSettings = { open(Screen.CAR_PROFILE) }, onObd = { open(Screen.OBD) })
        Screen.CAR_PROFILE -> CarProfileScreen(back)
        Screen.CROSS_CHECK -> CrossCheckScreen(back)
    }
}

/** One row of the Start checklist. [note] replaces the status chip for screens that are tools, not tests. */
private class Check(val title: String, val screen: Screen?, val status: Status?, val running: Boolean, val note: String? = null)

private fun locationStatus(): Status? = when {
    GpsMonitor.fix != null -> Status.OK
    GpsMonitor.problem != null -> Status.FAILED
    GpsMonitor.running -> Status.PARTIAL
    else -> null
}

@Composable
fun StartScreen(buildLabel: String, onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    val checks = listOf(
        Check("Device", Screen.DEVICE, r.device?.status, r.deviceRunning),
        Check("Graphics and codecs", Screen.GRAPHICS, r.graphics?.status, r.graphicsRunning),
        Check("Cameras", null, null, false),
        Check("Sensors and inputs", Screen.SENSORS, r.sensorsAndInputsStatus, r.sensorsRunning),
        Check("Location", Screen.LOCATION, locationStatus(), false),
        Check("OBD-II", Screen.OBD, obdStatus(), ObdManager.state == ObdState.CONNECTING || ObdManager.state == ObdState.STARTING),
        Check("Car dashboard", Screen.DASHBOARD, null, false, note = "open"),
        Check("Car settings", Screen.CAR_PROFILE, null, false, note = Drive.profile.name),
        Check("Cross-check", Screen.CROSS_CHECK, null, false, note = "${CrossCheckStore.entries.size} saved"),
        Check("Stress test", null, null, false),
        Check("Report", null, null, false),
    )
    Page(title = "Kite Probe", onBack = null) {
        item {
            PlainText(buildLabel, muted = true)
            PlainText("Offline. Nothing leaves this tablet until you export it.", muted = true)
            BigButton("Run all", enabled = !r.deviceRunning && !r.graphicsRunning && !r.sensorsRunning) { r.runAll(context) }
        }
        items(checks) { check -> CheckRow(check) { check.screen?.let(onOpen) } }
    }
}

@Composable
private fun CheckRow(check: Check, onClick: () -> Unit) {
    val enabled = check.screen != null
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = if (enabled) "${check.title}  ›" else check.title,
                fontSize = 20.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (enabled && check.note != null) {
                Text(check.note, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (enabled) {
                StatusChip(check.status, check.running)
            } else {
                Text("not built yet", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
    }
}

@Composable
fun DeviceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    LaunchedEffect(Unit) { if (r.device == null) r.runDevice(context) }
    val d = r.device
    Page(title = "Device", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(d?.status, r.deviceRunning)
            }
            BigButton("Read again", enabled = !r.deviceRunning) { r.runDevice(context) }
        }
        if (d == null) return@Page
        item {
            SectionTitle("Tablet")
            KeyValue("Manufacturer", Show.value(d.manufacturer))
            KeyValue("Model", Show.value(d.model))
            KeyValue("Chip (SoC)", Show.value(d.soc))
            KeyValue("Board", Show.value(d.board))
            KeyValue("ABIs", Show.value(d.abis))
            KeyValue("64-bit ABIs", Show.value(d.abis64))
            KeyValue("32-bit ABIs", Show.value(d.abis32))

            SectionTitle("Operating system")
            KeyValue("Android", "${Show.value(d.android.release)} (API ${Show.value(d.android.sdk)})")
            KeyValue("Security patch", Show.value(d.android.securityPatch))
            KeyValue("Build", Show.value(d.os?.buildId))
            KeyValue("Build number", Show.value(d.os?.incremental))
            KeyValue("Build type", Show.value(d.os?.buildType))
            KeyValue("Kernel", Show.value(d.os?.kernel))
            KeyValue("Device / product", "${Show.value(d.os?.device)} / ${Show.value(d.os?.product)}")
            KeyValue("Hardware", Show.value(d.os?.hardware))
            KeyValue("Bootloader", Show.value(d.os?.bootloader))
            KeyValue("Media performance class", d.os?.mediaPerformanceClass?.let { if (it == 0) "none declared" else it.toString() } ?: Show.NOT_AVAILABLE)
            KeyValue("Fingerprint", Show.value(d.os?.fingerprint))

            SectionTitle("Processor and memory")
            KeyValue("CPU cores", Show.value(d.cpu.cores))
            KeyValue("CPU core types", Show.value(d.cpu.coreTypes))
            KeyValue("CPU max clock", if (d.cpu.maxFreqMhz.isEmpty()) Show.NOT_AVAILABLE else d.cpu.maxFreqMhz.joinToString(", ") + " MHz")
            KeyValue("RAM total", Show.mb(d.ramTotalMb))
            KeyValue("RAM available now", Show.mb(d.ramAvailableMb))
            KeyValue("App memory limit", d.memoryClassMb?.let { "$it MB" } ?: Show.NOT_AVAILABLE)
            KeyValue("Low-RAM device", Show.value(d.lowRamDevice))
            KeyValue("Storage total", Show.mb(d.storage.totalMb))
            KeyValue("Storage free", Show.mb(d.storage.freeMb))

            SectionTitle("Screen")
            KeyValue("Resolution", if (d.display.widthPx == null || d.display.heightPx == null) Show.NOT_AVAILABLE else "${d.display.widthPx} × ${d.display.heightPx} px")
            KeyValue("Density", d.display.densityDpi?.let { "$it dpi" } ?: Show.NOT_AVAILABLE)
            KeyValue("Refresh rates", if (d.display.refreshRates.isEmpty()) Show.NOT_AVAILABLE else d.display.refreshRates.joinToString(", ") + " Hz")

            SectionTitle("Power and ports")
            KeyValue("Battery", batteryText(d.battery.present, d.battery.percent, d.battery.charging))
            KeyValue("USB host", Show.value(d.usbHost))
            KeyValue("Thermal status", Show.value(d.thermalStatus))

            SectionTitle("CPU features")
            PlainText(Show.value(d.cpu.features), muted = true)
            SectionTitle("System features (${d.features.size})")
            PlainText(Show.value(d.features.map { it.removePrefix("android.hardware.").removePrefix("android.software.") }), muted = true)

            Notes(d.notes)
        }
    }
}

private fun batteryText(present: Boolean?, percent: Int?, charging: Boolean?): String = when {
    present == false -> "none (powered by the car)"
    percent == null -> Show.NOT_AVAILABLE
    charging == true -> "$percent %, charging"
    charging == false -> "$percent %, not charging"
    else -> "$percent %"
}

@Composable
fun GraphicsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    LaunchedEffect(Unit) { if (r.graphics == null) r.runGraphics(context) }
    val g = r.graphics
    Page(title = "Graphics and codecs", onBack = onBack) {
        item {
            StatusChip(g?.status, r.graphicsRunning)
            BigButton("Read again", enabled = !r.graphicsRunning && !r.codecTestRunning) { r.runGraphics(context) }
        }
        if (g == null) return@Page
        item {
            SectionTitle("OpenGL ES")
            KeyValue("Version", Show.value(g.gles.version))
            KeyValue("Renderer (GPU)", Show.value(g.gles.renderer))
            KeyValue("Vendor", Show.value(g.gles.vendor))
            KeyValue("Declared maximum", Show.value(g.gles.maxSupported))

            SectionTitle("Vulkan")
            KeyValue("Version", Show.value(g.vulkan.version))
            KeyValue("Features", Show.value(g.vulkan.features))

            SectionTitle("Video codecs")
            val hwEnc = g.codecs.count { it.encoder && it.hardware == true }
            val hwDec = g.codecs.count { !it.encoder && it.hardware == true }
            PlainText("${g.codecs.size} video codecs: $hwEnc hardware encoders, $hwDec hardware decoders.")
            PlainText(
                "The concurrency test opens each hardware AVC, HEVC and AV1 codec again and again " +
                    "until it refuses (at most 16), then closes them all. It takes up to a minute.",
                muted = true,
            )
            BigButton(
                if (r.codecTestRunning) "Testing…" else "Test how many can run at once",
                enabled = !r.codecTestRunning && !r.graphicsRunning,
            ) { r.runCodecTest() }
            if (r.codecTestProgress.isNotEmpty()) PlainText(r.codecTestProgress)
        }
        items(g.codecs) { CodecCard(it) }
        item { Notes(g.notes) }
    }
}

@Composable
private fun CodecCard(c: Codec) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            val kind = if (c.encoder) "encoder" else "decoder"
            val hw = when (c.hardware) {
                true -> "hardware"
                false -> "software"
                null -> "hardware unknown"
            }
            Text("${CodecNames.shortMime(c.mime)} $kind · $hw", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(c.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val size = if (c.maxWidth == null || c.maxHeight == null) Show.NOT_AVAILABLE else "${c.maxWidth} × ${c.maxHeight}"
            Text("Max size $size, up to ${Show.value(c.maxFps)} fps", fontSize = 16.sp)
            Text("At 1080p: ${c.maxFps1080p?.let { "$it fps" } ?: "not supported or not reported"}", fontSize = 16.sp)
            Text("Instances it claims: ${Show.value(c.maxInstances)}", fontSize = 16.sp)
            if (c.instancesOpened != null) {
                Text(
                    "Instances opened: ${c.instancesOpened} at ${c.instancesTestSize} (${c.instancesStopReason})",
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
