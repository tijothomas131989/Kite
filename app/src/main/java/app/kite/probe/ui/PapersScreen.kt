package app.kite.probe.ui

import android.Manifest
import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.CarPapers
import app.kite.probe.core.OfficialLinks
import app.kite.probe.core.PaperDue
import app.kite.probe.core.Urgency
import app.kite.probe.log.AppLog
import app.kite.probe.trip.PapersStore
import app.kite.probe.trip.Reminders
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy")

fun urgencyColor(u: Urgency): Color = when (u) {
    Urgency.OVERDUE -> DashColors.bad
    Urgency.SOON -> DashColors.warn
    Urgency.UPCOMING -> DashColors.cold
    Urgency.OK -> DashColors.ok
    Urgency.NOT_SET -> DashColors.off
}

/** Settings → Car papers: due dates, reminders, and the official sites. For a parked car. */
@Composable
fun PapersScreen(onBack: () -> Unit) {
    val ui = rememberPapersUi()
    Page(title = "Car papers and reminders", onBack = onBack) {
        papersItems(ui, title = null)
    }
}

/** What the papers list needs from Compose: the context and a save that asks for notifications once. */
internal class PapersUi(val context: Context, val save: (PaperDue, LocalDate?) -> Unit)

@Composable
internal fun rememberPapersUi(): PapersUi {
    val context = LocalContext.current
    val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        AppLog.i("perm", "Notifications ${if (ok) "allowed" else "refused"}")
    }
    return PapersUi(context) { due, date ->
        PapersStore.set(context, due.kind, date)
        if (date != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Reminders.canNotify(context)) {
            notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Due dates, reminders and the official sites, as list items (phone Papers tab, tablet Car health page). */
internal fun LazyListScope.papersItems(ui: PapersUi, title: String?) {
    val context = ui.context
    val today = LocalDate.now()
    val list = CarPapers.overview(PapersStore.dates, today)
    item(key = PAPERS_KEY) {
        if (title != null) SectionTitle(title)
        PlainText("Enter when each one is due. ${AppBrand.name} reminds you 30, 15, 7, 3 and 1 days before, on the day, and weekly once it is overdue. Everything stays on this device.")
        if (!Reminders.canNotify(context)) PlainText("Notifications are off for Kite, so reminders show only here and on the dashboard.", muted = true)
        SectionTitle("Due dates")
    }
    list.forEach { due ->
        item { PaperRow(due, onPick = { pickDate(context, due.due ?: today) { ui.save(due, it) } }, onRenew = { m -> ui.save(due, CarPapers.renewed(today, m)) }, onClear = { ui.save(due, null) }) }
    }
    item {
        SectionTitle("Official sites")
        PlainText("These open in your browser. ${AppBrand.name} itself never goes online and is not affiliated with any government body.", muted = true)
    }
    OfficialLinks.all.forEach { l ->
        item {
            OutlinedButton(onClick = { if (l.label == "e-Challan") copyPlate(context); openLink(context, l.url) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 3.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    Text(l.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(l.detail, fontSize = 13.sp)
                }
            }
        }
    }
}

/** List key of the Papers section, so the Papers lamp can scroll straight to it. */
internal const val PAPERS_KEY = "papers"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaperRow(due: PaperDue, onPick: () -> Unit, onRenew: (Int) -> Unit, onClear: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(due.kind.label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(due.due?.format(DATE) ?: due.kind.hint, fontSize = 14.sp)
                }
                Chip(CarPapers.text(due.daysLeft), urgencyColor(due.urgency))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onPick) { Text("Pick date") }
                due.kind.renewMonths.forEach { m ->
                    OutlinedButton(onClick = { onRenew(m) }) { Text("Renewed today: ${if (m % 12 == 0) "${m / 12} yr" else "$m mo"}") }
                }
                if (due.due != null) TextButton(onClick = onClear) { Text("Clear") }
            }
        }
    }
}

@Composable
fun Chip(text: String, color: Color) {
    Text(
        text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = contentOn(color), maxLines = 1,
        modifier = Modifier.background(color, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

private fun pickDate(context: Context, start: LocalDate, onDate: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, y, m, d -> onDate(LocalDate.of(y, m + 1, d)) }, start.year, start.monthValue - 1, start.dayOfMonth).show()
}

fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        AppLog.i("link", "Opened $url")
    } catch (e: ActivityNotFoundException) {
        AppLog.i("link", "No browser for $url")
    }
}

/** "Every check button works the same way" (plan 4.6): the car number is copied first, ready to paste on the site. */
private fun copyPlate(context: Context) {
    val plate = app.kite.probe.trip.Drive.profile.plate ?: return
    val cm = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Car number", plate.replace(" ", "")))
    android.widget.Toast.makeText(context, "Car number copied: $plate", android.widget.Toast.LENGTH_SHORT).show()
}
