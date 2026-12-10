package app.kite.probe.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.stress.StressRunner
import java.util.Locale

@Composable
fun StressScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val r = StressRunner
    var minutes by rememberSaveable { mutableIntStateOf(5) }
    var tree by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            tree = uri
        }
    }

    Page(title = "Stress test", onBack = onBack) {
        item {
            PlainText("Records every camera at once and watches heat, memory and storage speed. Run it with the car parked. The tablet may get warm; the test stops by itself if it gets too hot.")
            PermissionGate(Perms.CAMERA, "The stress test records the cameras, so it needs the camera permission. Recordings are deleted afterwards.") {
                if (!r.running) {
                    SectionTitle("How long")
                    Row {
                        listOf(1, 5, 10, 30).forEach { m ->
                            OutlinedButton(onClick = { minutes = m }, modifier = Modifier.padding(end = 6.dp)) { Text(if (m == minutes) "● $m min" else "$m min") }
                        }
                    }
                    SectionTitle("Write to")
                    Row {
                        OutlinedButton(onClick = { tree = null }, modifier = Modifier.padding(end = 6.dp)) { Text(if (tree == null) "● Tablet storage" else "Tablet storage") }
                        OutlinedButton(onClick = { picker.launch(null) }) { Text(if (tree != null) "● USB / chosen folder" else "Choose a USB drive…") }
                    }
                    tree?.let { PlainText("Folder: ${it.lastPathSegment}", muted = true) }
                    BigButton("Start the stress test ($minutes min)") { r.start(context, minutes * 60, tree) }
                } else {
                    BigButton("Stop now") { r.stop() }
                }
            }
            if (r.progress.isNotEmpty()) PlainText(r.progress)
        }
        item { Charts() }
        r.result?.let { s ->
            item {
                SectionTitle("Result")
                Row { StatusChip(s.status) }
                KeyValue("Ran for", "${s.durationSec / 60} min ${s.durationSec % 60} s of ${(s.plannedSec ?: 0) / 60} min")
                KeyValue("Stopped early", s.stoppedEarlyReason ?: "no")
                KeyValue("Cameras recorded", "${s.camerasRecorded} of ${s.cameras.size}")
                s.cameras.forEach { c ->
                    KeyValue(
                        "Camera ${c.id}",
                        if (c.size == null) "did not record: ${c.problem}" else String.format(
                            Locale.ROOT, "%s, %.1f fps (target %d), %d failed frames, %.0f MB", c.size, c.avgFps ?: 0.0, c.targetFps ?: 0, c.failedFrames, c.bytes / 1e6,
                        ) + (c.problem?.let { "\n$it" } ?: ""),
                    )
                }
                KeyValue("Dropped frames (all)", s.droppedFrames.toString())
                KeyValue("Write speed", s.writeMBps.avg?.let { String.format(Locale.ROOT, "%.1f MB/s average, %.1f slowest second", it, s.writeMBps.min ?: 0.0) } ?: "—")
                KeyValue("Hottest", listOfNotNull(s.peakThermalStatus?.let { "thermal $it" }, s.batteryTempPeakC?.let { String.format(Locale.ROOT, "battery %.1f °C", it) }, s.thermalHeadroomPeak?.let { String.format(Locale.ROOT, "headroom %.2f", it) }).joinToString(", ").ifEmpty { "—" })
                KeyValue("App memory, peak", s.memoryPeakMb?.let { "$it MB" } ?: "—")
                KeyValue("App CPU, peak", s.cpuPeakPercent?.let { String.format(Locale.ROOT, "%.0f %%", it) } ?: "—")
                Notes(s.notes)
            }
        }
    }
}

@Composable
private fun Charts() {
    val r = StressRunner
    @Suppress("UNUSED_VARIABLE")
    val redraw = r.tick // read so the charts redraw every second
    if (r.count == 0) return
    Column {
        SectionTitle("Live charts")
        LineChart("Write speed", "MB/s", listOf(r.writeMbps), r.count, listOf(DashColors.ok))
        LineChart("Frames per second", "fps", r.fps.take(r.cameraLabels.size), r.count, listOf(DashColors.cold, DashColors.ok, DashColors.warn, DashColors.needle, Color.Magenta, Color.Cyan, Color.Yellow, Color.White), r.cameraLabels)
        LineChart("Battery temperature", "°C", listOf(r.batteryC), r.count, listOf(DashColors.bad))
        LineChart("Thermal status (0 none … 3 severe)", "", listOf(r.thermal), r.count, listOf(DashColors.warn), fixedMax = 6f)
        LineChart("App CPU", "%", listOf(r.cpu), r.count, listOf(DashColors.cold), fixedMax = 100f)
        LineChart("App memory", "MB", listOf(r.pssMb), r.count, listOf(DashColors.needle))
    }
}

/** A plain line chart of the first [count] values of each series. NaN values are skipped. */
@Composable
fun LineChart(title: String, unit: String, series: List<FloatArray>, count: Int, colors: List<Color>, labels: List<String> = emptyList(), fixedMax: Float? = null) {
    var max = fixedMax ?: 0f
    var last = Float.NaN
    if (fixedMax == null) for (s in series) for (i in 0 until count) if (!s[i].isNaN() && s[i] > max) max = s[i]
    if (max <= 0f) max = 1f
    series.firstOrNull()?.let { if (count > 0) last = it[count - 1] }
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(
            title + (if (!last.isNaN()) String.format(Locale.ROOT, " · now %.1f %s", last, unit) else "") + String.format(Locale.ROOT, " · top %.1f", max),
            fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (labels.isNotEmpty()) {
            Row {
                labels.forEachIndexed { i, l -> Text("■ $l  ", fontSize = 13.sp, color = colors[i % colors.size]) }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val w = size.width
            val h = size.height
            drawLine(grid, Offset(0f, h), Offset(w, h))
            drawLine(grid, Offset(0f, 0f), Offset(w, 0f))
            if (count < 2) return@Canvas
            val dx = w / (count - 1)
            series.forEachIndexed { k, s ->
                val path = Path()
                var started = false
                for (i in 0 until count) {
                    val v = s[i]
                    if (v.isNaN()) continue
                    val x = i * dx
                    val y = h - (v / max).coerceIn(0f, 1f) * h
                    if (!started) {
                        path.moveTo(x, y)
                        started = true
                    } else {
                        path.lineTo(x, y)
                    }
                }
                drawPath(path, colors[k % colors.size], style = Stroke(width = 3f))
            }
        }
    }
}
