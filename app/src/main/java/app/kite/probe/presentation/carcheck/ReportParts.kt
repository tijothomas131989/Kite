package app.kite.probe.presentation.carcheck

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.export.Exporter
import app.kite.probe.report.ReportOptions
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.KeyValue
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.SectionTitle
import app.kite.probe.ui.launchSafely
import app.kite.probe.ui.safeShare
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The report: build it again after the steps by hand, then share or save it. */
@Composable
fun ReportShare(choices: ReportChoices, running: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val latest = Exporter.latest
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val r = Exporter.latest
        if (uri != null && r != null) {
            scope.launch { message = withContext(Dispatchers.IO) { Exporter.saveTo(context, r.zip, uri) } }
        }
    }
    SectionTitle("Report")
    OutlinedButton(
        onClick = {
            busy = true
            message = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { Exporter.export(context, ReportOptions(choices.reduceLocation, choices.omitVin, choices.omitMedia, choices.allRuns)) }
                } catch (e: Exception) {
                    message = "Export failed: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
                } finally {
                    busy = false
                }
            }
        },
        enabled = !busy && !running,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) { Text(if (busy) "Building…" else if (latest == null) "Build the report only" else "Build the report again", fontSize = 16.sp) }
    message?.let { PlainText(it) }
    latest?.let { r ->
        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text(r.zip.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(String.format(Locale.ROOT, "%d files, %.1f MB", r.files, r.bytes / 1e6), fontSize = 16.sp)
                Text("Copy kept: ${r.documentsCopy}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BigButton("Share the report zip…") { share(context, r.zip, "application/zip") }
                OutlinedButton(onClick = { saver.launchSafely(context, r.zip.name, "saving files") }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Save to… (pendrive or folder)", fontSize = 16.sp)
                }
                OutlinedButton(onClick = { share(context, r.tabletHtml, "text/html") }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Share the tablet report (one HTML file)", fontSize = 16.sp)
                }
            }
        }
    }
}

/** What the logs take, and deleting the earlier ones. */
@Composable
fun Stored() {
    val context = LocalContext.current
    var stored by remember { mutableStateOf(Exporter.storedBytes(context)) }
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    SectionTitle("Stored on this device")
    KeyValue("Logs and media", String.format(Locale.ROOT, "%.1f MB", stored / 1e6))
    OutlinedButton(
        onClick = {
            if (!confirm) {
                confirm = true
            } else {
                val n = Exporter.deleteOldRuns(context)
                confirm = false
                stored = Exporter.storedBytes(context)
                message = "Deleted $n earlier runs."
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(if (confirm) "Tap again to delete earlier runs (build a report first!)" else "Delete earlier runs (keeps this one)")
    }
    message?.let { PlainText(it) }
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
