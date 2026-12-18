package app.kite.probe.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.kite.probe.export.ExportResult
import app.kite.probe.export.Exporter
import app.kite.probe.report.ReportAnswers
import app.kite.probe.report.ReportOptions
import app.kite.probe.stress.StressRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun ReportScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Privacy: both on by default (CLAUDE.md rule 5).
    var reduceLocation by rememberSaveable { mutableStateOf(true) }
    var omitVin by rememberSaveable { mutableStateOf(true) }
    var omitMedia by rememberSaveable { mutableStateOf(false) }
    var allRuns by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ExportResult?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var stored by remember { mutableStateOf(Exporter.storedBytes(context)) }
    var confirmDelete by remember { mutableStateOf(false) }
    val options = ReportOptions(reduceLocation, omitVin, omitMedia, allRuns)
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val r = result
        if (uri != null && r != null) {
            scope.launch { message = withContext(Dispatchers.IO) { Exporter.saveTo(context, r.zip, uri) } }
        }
    }

    Page(title = "Report and logs", onBack = onBack) {
        item {
            PlainText("Everything the Probe found, in one zip: a readable report (report.html), the data (report.json), a one-page summary, and every log, organised by app run. Plus a separate one-file tablet report.")
            SectionTitle("Right now")
            val a = remember(reduceLocation, omitVin, omitMedia, result) { Exporter.buildReport(context, options).answers }
            val names = listOf("Tablet", "Cameras", "OBD-II", "GPS and sensors", "Stress test")
            listOf(a.q1Tablet, a.q2Cameras, a.q3Obd, a.q4GpsSensors, a.q5Stress).forEachIndexed { i, light ->
                if (light == app.kite.probe.report.ReportAnswers.NONE) return@forEachIndexed
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text(
                        light, color = contentOn(lightColor(light)), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(lightColor(light), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(names[i], fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(a.why.getOrNull(i) ?: "", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            SectionTitle("Privacy")
            Toggle("Reduce location precision (about 110 m)", reduceLocation) { reduceLocation = it }
            Toggle("Leave out the VIN", omitVin) { omitVin = it }
            Toggle("Leave out photos and clips", omitMedia) { omitMedia = it }
            SectionTitle("Logs")
            Toggle("Include every app run (default: newest ${Exporter.NEWEST_RUNS})", allRuns) { allRuns = it }
            if (StressRunner.running) {
                PlainText("The stress test is still running. Wait for it to finish, or the report will mark it as not finished.")
            }
            BigButton(if (busy) "Building…" else "Build the report", enabled = !busy) {
                busy = true
                message = null
                scope.launch {
                    try {
                        result = withContext(Dispatchers.IO) { Exporter.export(context, options) }
                    } catch (e: Exception) {
                        message = "Export failed: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
                    } finally {
                        busy = false
                        stored = Exporter.storedBytes(context)
                    }
                }
            }
            message?.let { PlainText(it) }
        }
        result?.let { r ->
            item {
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(r.zip.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(String.format(Locale.ROOT, "%d files, %.1f MB", r.files, r.bytes / 1e6), fontSize = 16.sp)
                        Text("Copy kept: ${r.documentsCopy}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        BigButton("Share the report zip…") { share(context, r.zip, "application/zip") }
                        OutlinedButton(onClick = { saver.launchSafely(context, r.zip.name, "saving files") }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text("Save to… (USB drive or folder)", fontSize = 16.sp)
                        }
                        OutlinedButton(onClick = { share(context, r.tabletHtml, "text/html") }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text("Share the tablet report (one HTML file)", fontSize = 16.sp)
                        }
                    }
                }
            }
        }
        item {
            SectionTitle("Stored on this tablet")
            KeyValue("Logs and media", String.format(Locale.ROOT, "%.1f MB", stored / 1e6))
            OutlinedButton(
                onClick = {
                    if (!confirmDelete) {
                        confirmDelete = true
                    } else {
                        val n = Exporter.deleteOldRuns(context)
                        confirmDelete = false
                        stored = Exporter.storedBytes(context)
                        message = "Deleted $n earlier runs."
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (confirmDelete) "Tap again to delete earlier runs (export first!)" else "Delete earlier runs (keeps this one)")
            }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun lightColor(light: String) = when (light) {
    ReportAnswers.GREEN -> DashColors.ok
    ReportAnswers.AMBER -> DashColors.warn
    else -> DashColors.bad
}

private fun share(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    safeShare(context, send, "Send ${file.name}")
}
