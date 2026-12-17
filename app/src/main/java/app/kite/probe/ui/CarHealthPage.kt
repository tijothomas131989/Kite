package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.CarPapers
import app.kite.probe.core.ExpenseKind
import app.kite.probe.core.ExpenseMath
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import app.kite.probe.trip.PapersStore
import app.kite.probe.trip.ServiceState
import java.time.LocalDate

/**
 * Car health on the swipe pages (plan 1.4, 3.6): a row of key numbers on top,
 * then fault codes, self-tests, Papers with the official sites, and the
 * service history. For a parked car (the pager locks it while moving).
 * [toPapers] scrolls straight to Papers (the Papers lamp on Home).
 */
@Composable
fun CarHealthPage(toPapers: Boolean, onObd: () -> Unit) {
    val context = LocalContext.current
    val h = Health.now()
    val papers = rememberPapersUi()
    val list = rememberLazyListState()
    // Item order below: page header, key numbers, health intro, codes, self-tests, then Papers.
    val papersIndex = 1 + 1 + 1 + h.codes.size + 1
    LaunchedEffect(toPapers) { if (toPapers) list.scrollToItem(papersIndex) }
    Page(title = "Car health", onBack = null, state = list) {
        item { KpiRow(h) }
        healthItems(h, context, onObd, verdictCard = false)
        papersItems(papers, title = "Papers")
        item { ServiceHistory() }
    }
}

@Composable
private fun KpiRow(h: Health.Now) {
    val d = Drive.dash
    val papersDue = CarPapers.dueWithin(CarPapers.overview(PapersStore.dates, LocalDate.now()), CarPapers.UPCOMING_DAYS)
    val oil = d?.oil
    val service = when {
        oil == null || oil.state == ServiceState.UNKNOWN -> "not set"
        else -> listOfNotNull(
            oil.dueInKm?.let { if (it >= 0) "${f0(it)} km" else "${f0(-it)} km over" },
            oil.dueInDays?.let { if (it >= 0) "$it days" else "${-it} days over" },
        ).joinToString(" · ")
    }
    val fills = ExpenseMath.mileages(ExpensesStore.all).firstOrNull()?.kmPerL
    val economy = fills ?: d?.tripAvgKmPerL
    val kpis = listOf(
        Kpi("Health", h.verdict.title, verdictColor(h.verdict)),
        Kpi(
            "Fault codes", d?.storedCodes?.toString() ?: (if (h.codes.isEmpty()) "—" else "${h.codes.size}"),
            if ((d?.storedCodes ?: h.codes.size) > 0) DashColors.warn else null,
        ),
        Kpi("Battery", d?.voltage?.let { "${f1(it)} V" } ?: "—", null),
        Kpi(
            "Next service", service,
            when (oil?.state) {
                ServiceState.OVERDUE -> DashColors.bad
                ServiceState.SOON -> DashColors.warn
                else -> null
            },
        ),
        Kpi("Papers in 30 days", "$papersDue", if (papersDue > 0) DashColors.warn else null),
        Kpi("Economy", economy?.let { "${f1(it)} km/L" } ?: "—", null, if (fills != null) "fill to fill" else "this trip"),
    )
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val perRow = if (maxWidth >= 700.dp) 6 else 3
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            kpis.chunked(perRow).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { KpiCard(it, Modifier.weight(1f)) }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private data class Kpi(val label: String, val value: String, val color: Color?, val note: String? = null)

@Composable
private fun KpiCard(k: Kpi, modifier: Modifier) {
    val p = LocalPalette.current
    Card(
        modifier.height(84.dp),
        shape = RoundedCornerShape(minOf(p.corner, 14).dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = BorderStroke(if (k.color != null) 2.dp else 1.dp, k.color ?: p.lampOff.c()),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(k.label, fontSize = 13.sp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                k.value, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = k.color ?: p.text.c(),
            )
            k.note?.let { Text(it, fontSize = 12.sp, color = p.muted.c(), maxLines = 1) }
        }
    }
}

@Composable
private fun ServiceHistory() {
    val visits = ExpensesStore.all.filter { it.kind == ExpenseKind.SERVICE }.sortedByDescending { it.date }.take(6)
    SectionTitle("Service history")
    if (visits.isEmpty()) {
        PlainText("No service visits yet. Add one under Expenses as \"Service and repair\".", muted = true)
    } else {
        visits.forEach { e ->
            KeyValue(e.date, "₹${f0(e.amountRs)}" + listOfNotNull(e.odometerKm?.let { "${f0(it)} km" }, e.place).joinToString("") { " · $it" })
        }
    }
}
