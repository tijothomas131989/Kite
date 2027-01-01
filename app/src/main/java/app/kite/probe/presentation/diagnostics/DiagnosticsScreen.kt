package app.kite.probe.presentation.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.domain.model.DiagnosticsSummary
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.usecase.DiagnosticsStats
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.Page
import app.kite.probe.ui.c
import app.kite.probe.ui.launchSafely
import app.kite.probe.ui.safeShare
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/** The page's widest: wider only spreads the cards apart. */
private val WIDTH = 900.dp

/**
 * Settings → Diagnostics: is Kite healthy, the numbers behind it, what went wrong, and the report
 * to copy, share or save.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, onCarCheck: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: DiagnosticsViewModel = viewModel { DiagnosticsViewModel(container.diagnostics) }
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.load() }
    var open by remember { mutableStateOf<Long?>(null) }
    var asking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val ok = vm.writeReport { context.contentResolver.openOutputStream(uri) }
            message = if (ok) "Report saved." else "The report could not be saved."
        }
    }

    fun share() = scope.launch {
        // The same folder and provider as the other reports (res/xml/file_paths.xml).
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, reportName())
        if (!vm.writeReport { file.outputStream() }) {
            message = "The report could not be written."
            return@launch
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Kite diagnostics")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        safeShare(context, send, "Share the diagnostics report")
    }

    Page(title = "Diagnostics", onBack = onBack, maxWidth = WIDTH, center = true) {
        val summary = state.summary
        if (summary == null) {
            item { Middle("Reading the records…", 15, LocalPalette.current.muted.c(), Modifier.padding(vertical = 12.dp)) }
            return@Page
        }
        item { HealthBanner(summary) }
        item { Tiles(summary) }
        item {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                if (maxWidth >= 600.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChartCard("Problems in the last ${DiagnosticsStats.DAYS} days", Modifier.weight(1f)) { ProblemDaysChart(summary.days) }
                            ChartCard("Memory while running", Modifier.weight(1f)) { MemoryChart(summary.memory) }
                        }
                        ChartCard("How runs ended") { RunEndsChart(summary.ends) }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChartCard("Problems in the last ${DiagnosticsStats.DAYS} days") { ProblemDaysChart(summary.days) }
                        ChartCard("Memory while running") { MemoryChart(summary.memory) }
                        ChartCard("How runs ended") { RunEndsChart(summary.ends) }
                    }
                }
            }
        }
        item {
            ChartCard("Report", Modifier.padding(vertical = 3.dp)) {
                Middle(
                    "Numbers, problem records and journal. Vehicle numbers, VINs and map positions are struck out. " +
                        "Nothing leaves the device unless you send it.",
                    12, LocalPalette.current.muted.c(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    val button = Modifier.weight(1f).heightIn(min = 44.dp)
                    val inside = PaddingValues(horizontal = 6.dp)
                    Button(onClick = { share() }, modifier = button, contentPadding = inside) { Text("Share report", maxLines = 1) }
                    OutlinedButton(onClick = { save.launchSafely(context, reportName(), "saving a file") }, modifier = button, contentPadding = inside) { Text("Save file", maxLines = 1) }
                    OutlinedButton(
                        onClick = { message = if (copy(context, vm.summaryText())) "Summary copied." else "This device could not copy it." },
                        modifier = button,
                        contentPadding = inside,
                    ) { Text("Copy", maxLines = 1) }
                }
                message?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
        item {
            Middle("Problems", 15, LocalPalette.current.text.c(), Modifier.padding(top = 8.dp), FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                FilterChip(selected = state.filter == null, onClick = { vm.filter(null) }, label = { Text("All · ${summary.total}") })
                ProblemKind.entries.filter { summary.byKind[it.ordinal] > 0 }.forEach { k ->
                    FilterChip(
                        selected = state.filter == k,
                        onClick = { vm.filter(k) },
                        label = { Text("${DiagnosticsStats.kindName(k)} · ${summary.byKind[k.ordinal]}") },
                    )
                }
            }
            if (state.listed.isEmpty()) Middle("No problems recorded.", 13, LocalPalette.current.muted.c(), Modifier.padding(vertical = 6.dp))
        }
        items(state.listed, key = { it.id }) { p ->
            ProblemCard(
                p, expanded = open == p.id,
                onToggle = { open = if (open == p.id) null else p.id },
                onCopy = { message = if (copy(context, vm.problemText(p.id))) "Problem copied." else "This device could not copy it." },
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(IntrinsicSize.Min)) {
                val button = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                Button(onClick = onCarCheck, modifier = button) { Text("Car check: run all tests", textAlign = TextAlign.Center) }
                OutlinedButton(onClick = { asking = true }, modifier = button) { Text("Delete records", textAlign = TextAlign.Center) }
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Delete the records?") },
            text = { Text("The problem records and the journal are removed. Share or save a report first if you want to keep them.") },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    open = null
                    message = null
                    vm.deleteAll()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}

private fun reportName() = "kite-diagnostics-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT))}.zip"

private fun copy(context: Context, text: String): Boolean = runCatching {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Kite diagnostics", text))
    true
}.getOrDefault(false)

/** A line or a few in the middle of the page. */
@Composable
private fun Middle(text: String, size: Int, color: Color, modifier: Modifier = Modifier, weight: FontWeight? = null) {
    Text(text, fontSize = size.sp, lineHeight = (size + 5).sp, color = color, fontWeight = weight, textAlign = TextAlign.Center, modifier = modifier.fillMaxWidth())
}

/** The one-line verdict: healthy, or how many problems this week. */
@Composable
private fun HealthBanner(s: DiagnosticsSummary) {
    val p = LocalPalette.current
    val healthy = s.recent == 0
    val color = if (healthy) p.ok.c() else if (s.byKind[ProblemKind.CRASH.ordinal] > 0) p.bad.c() else p.warn.c()
    Card(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(minOf(p.corner, 16).dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = BorderStroke(1.5.dp, color),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(22.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (healthy) "✓" else "!", fontSize = 13.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Text(
                    if (healthy) "Kite looks healthy" else "${s.recent} problem${if (s.recent == 1) "" else "s"} in ${DiagnosticsStats.RECENT_DAYS} days",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
            }
            Middle(
                if (healthy) "No crash or freeze in the last ${DiagnosticsStats.RECENT_DAYS} days." else "Open a problem below, or share the report.",
                12, p.muted.c(),
            )
        }
    }
}

private data class Tile(val label: String, val value: String, val note: String, val accent: Color)

/** Four to a row on every screen (owner, 31 Dec 2026), so the eight fit two rows. */
private const val PER_ROW = 4

private fun memory(mb: Int): String = if (mb >= 1000) String.format(Locale.ROOT, "%.1f GB", mb / 1024f) else "$mb MB"

@Composable
private fun Tiles(s: DiagnosticsSummary) {
    val p = LocalPalette.current
    fun count(kind: ProblemKind, label: String, bad: Color) = s.byKind[kind.ordinal].let { n ->
        Tile(label, n.toString(), if (n == 0) "none" else "on record", if (n == 0) p.ok.c() else bad)
    }
    val tiles = listOf(
        count(ProblemKind.CRASH, "Crashes", p.bad.c()),
        count(ProblemKind.FREEZE, "Freezes", p.warn.c()),
        count(ProblemKind.CLOSED, "Closed", p.warn.c()),
        Tile("App runs", s.runs.toString(), DiagnosticsStats.duration(s.runSeconds), p.accent.c()),
        Tile(
            "Free RAM", s.lowestFreeMb?.let(::memory) ?: "–",
            if (s.lowMemoryMoments > 0) "low ${s.lowMemoryMoments}×" else "lowest",
            if (s.lowMemoryMoments > 0) p.warn.c() else p.ok.c(),
        ),
        Tile("Kite RAM", s.peakAppMb?.let(::memory) ?: "–", "most used", p.accent.c()),
        // Android's scale: 0 none, 1 light, 2 moderate, 3 severe and up.
        Tile(
            "Heat", s.maxHeat?.let { listOf("Normal", "Warm", "Hot", "Very hot")[it.coerceIn(0, 3)] } ?: "–",
            if (s.maxHeat == null) "not reported" else "highest",
            if ((s.maxHeat ?: 0) >= 2) p.warn.c() else p.ok.c(),
        ),
        Tile("Records", DiagnosticsStats.size(s.storedBytes), "${s.errorLines} errors", p.accent.c()),
    )
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tiles.chunked(PER_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { TileCard(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

@Composable
private fun TileCard(t: Tile, modifier: Modifier) {
    val p = LocalPalette.current
    Card(
        modifier,
        shape = RoundedCornerShape(minOf(p.corner, 12).dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = BorderStroke(1.dp, p.lampOff.c()),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(20.dp).height(3.dp).background(t.accent, RoundedCornerShape(2.dp)))
            Text(t.label, fontSize = 11.sp, lineHeight = 14.sp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            Text(t.value, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.note, fontSize = 10.sp, lineHeight = 13.sp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ProblemCard(p: ProblemRow, expanded: Boolean, onToggle: () -> Unit, onCopy: () -> Unit) {
    val pal = LocalPalette.current
    val colors = seriesColors()
    Card(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = RoundedCornerShape(minOf(pal.corner, 14).dp),
        colors = CardDefaults.cardColors(containerColor = pal.card.c(), contentColor = pal.text.c()),
        border = BorderStroke(1.dp, pal.lampOff.c()),
    ) {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(colors[p.kind.ordinal], RoundedCornerShape(3.dp)))
                Text(p.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false))
                Text(if (expanded) "⌄" else "›", fontSize = 16.sp, color = pal.muted.c())
            }
            Middle("${DiagnosticsStats.kindName(p.kind)} · ${p.whenText}", 12, pal.muted.c())
            if (expanded) {
                OutlinedButton(onClick = onCopy, modifier = Modifier.padding(top = 6.dp)) { Text("Copy") }
                // A log reads from the left.
                Text(p.details, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
    }
}
