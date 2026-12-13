package app.kite.probe.ui

import app.kite.probe.BuildConfig

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.Show
import app.kite.probe.report.InputDeviceInfo
import app.kite.probe.report.SensorInfo
import app.kite.probe.sensors.MotionMonitor
import app.kite.probe.sensors.MotionReading
import java.util.Locale

@Composable
fun SensorsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    LaunchedEffect(Unit) { if (r.sensors == null) r.runSensors(context) }

    // Live motion only while this screen is open.
    var motion by remember { mutableStateOf<MotionReading?>(null) }
    DisposableEffect(Unit) {
        val monitor = MotionMonitor(context) { motion = it }
        monitor.start()
        onDispose { monitor.stop() }
    }

    val s = r.sensors
    val inp = r.inputs
    Page(title = "Sensors and inputs", onBack = onBack) {
        item {
            StatusChip(r.sensorsAndInputsStatus, r.sensorsRunning)
            BigButton("Read again", enabled = !r.sensorsRunning && !r.rateTestRunning) { r.runSensors(context) }
            LiveMotion(motion)
        }
        item {
            SectionTitle("Live input test")
            PlainText("Touch the box with as many fingers as you can. Press any button: volume, power, steering-wheel keys, a remote.", muted = true)
            TouchTestBox(onPoints = r::onTouchPoints)
            KeyValue("Most fingers at once", if (r.maxTouchPoints == 0) "not tested yet" else r.maxTouchPoints.toString())
            KeyValue("Buttons pressed", if (r.keysPressed.isEmpty()) "none yet" else r.keysPressed.joinToString("\n"))
        }
        if (inp != null) {
            item {
                SectionTitle("Input devices")
                KeyValue("Touch screen", Show.value(inp.touchscreen))
            }
            items(inp.devices) { InputCard(it) }
            item { Notes(inp.notes) }
        }
        if (s != null) {
            item {
                SectionTitle("Sensors (${s.list.size})")
                // The sensor rate test is a field-test tool (D41).
                if (BuildConfig.FIELD_TEST) {
                    PlainText(
                        "The rate test runs every continuous sensor at full speed for 5 seconds and counts the readings.",
                        muted = true,
                    )
                    BigButton(
                        if (r.rateTestRunning) "Measuring…" else "Measure sensor rates (5 s)",
                        enabled = !r.rateTestRunning && !r.sensorsRunning,
                    ) { r.runRateTest(context) }
                }
            }
            items(s.list) { SensorCard(it) }
            item { Notes(s.notes) }
        }
    }
}

private fun deg(v: Float?) = if (v == null) Show.NOT_AVAILABLE else String.format(Locale.ROOT, "%.1f°", v)
private fun num(v: Float?, unit: String) = if (v == null) Show.NOT_AVAILABLE else String.format(Locale.ROOT, "%.2f %s", v, unit)

@Composable
private fun LiveMotion(m: MotionReading?) {
    SectionTitle("Live motion")
    if (m == null) {
        PlainText("Waiting for sensor readings…", muted = true)
        return
    }
    KeyValue("Tilt forward/back", "${deg(m.pitchDeg)}  (0° flat, 90° upright)")
    KeyValue("Tilt sideways", "${deg(m.rollDeg)}  (+ right edge lower)")
    KeyValue("Turning", if (m.turnRateDegPerSec == null) "not available (no gyroscope)" else String.format(Locale.ROOT, "%.1f °/s  (+ left)", m.turnRateDegPerSec))
    KeyValue("Heading (compass)", if (m.headingDeg == null) Show.NOT_AVAILABLE else "${deg(m.headingDeg)}  (unreliable inside a car)")
    KeyValue("Acceleration without gravity", num(m.linearAccel, "m/s²"))
    KeyValue("Gravity", num(m.gravity, "m/s²") + if (m.gravityEstimated) " (estimated, no gravity sensor)" else "")
    KeyValue(
        "Accelerometer x, y, z",
        if (m.accelX == null) Show.NOT_AVAILABLE else String.format(Locale.ROOT, "%.2f, %.2f, %.2f", m.accelX, m.accelY, m.accelZ),
    )
    KeyValue("Gyroscope", if (m.gyroDegPerSec == null) Show.NOT_AVAILABLE else String.format(Locale.ROOT, "%.1f °/s", m.gyroDegPerSec))
}

@Composable
private fun TouchTestBox(onPoints: (Int) -> Unit) {
    var now by remember { mutableIntStateOf(0) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp)
            .padding(vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val down = event.changes.count { it.pressed }
                        now = down
                        onPoints(down)
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        Text(if (now == 0) "Touch here" else "$now fingers", fontSize = 24.sp)
    }
}

@Composable
private fun InputCard(d: InputDeviceInfo) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(d.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("Type: ${Show.value(d.sources)}", fontSize = 16.sp)
            Text(
                String.format(Locale.ROOT, "USB id %04x:%04x · keyboard %s", d.vendorId, d.productId, d.keyboardType),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val where = when {
                d.virtual -> "virtual (software)"
                d.external == true -> "external (plugged in or paired)"
                d.external == false -> "built in"
                else -> "built in or external: unknown"
            }
            Text(where, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SensorCard(s: SensorInfo) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(s.type + if (s.wakeUp == true) " (wake-up)" else "", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text("${s.name} · ${s.vendor} · v${s.version}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Range ${s.range}, resolution ${s.resolution}, power ${s.powerMa} mA", fontSize = 16.sp)
            val claimed = if (s.minDelayUs > 0) String.format(Locale.ROOT, "%.0f Hz", 1_000_000f / s.minDelayUs) else "on change"
            Text("Fastest it claims: $claimed · mode ${Show.value(s.reportingMode)}", fontSize = 16.sp)
            if (s.achievedHz != null) {
                Text(
                    String.format(Locale.ROOT, "Measured: %.1f Hz", s.achievedHz),
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
