package app.kite.probe.ui

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.Expense
import app.kite.probe.core.ExpenseKind
import app.kite.probe.core.ExpenseMath
import app.kite.probe.core.SmsParser
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import java.time.LocalDate
import java.util.Locale

private fun rs(v: Double) = "₹" + String.format(Locale.ROOT, "%,.0f", v)

/** Settings → Expenses: fuel, tolls, service and more, with km/L and a paste-an-SMS shortcut. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExpensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var kind by rememberSaveable { mutableStateOf(ExpenseKind.FUEL) }
    var amount by rememberSaveable { mutableStateOf("") }
    var litres by rememberSaveable { mutableStateOf("") }
    var odo by rememberSaveable { mutableStateOf(Drive.dash?.odometerKm?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "") }
    var full by rememberSaveable { mutableStateOf(true) }
    var place by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    fun fillFrom(text: String) {
        val s = SmsParser.parse(text)
        if (s == null) {
            message = "That does not look like a payment SMS. Enter it by hand."
            return
        }
        s.kind?.let { kind = it }
        s.amountRs?.let { amount = String.format(Locale.ROOT, "%.2f", it).removeSuffix(".00") }
        place = s.place ?: ""
        message = listOfNotNull(
            "Filled in from the SMS. Check it, then Save.",
            s.balanceRs?.let { "Balance left: ${rs(it)}." },
            if (s.kind == null) "Pick the type." else null,
        ).joinToString(" ")
    }
    LaunchedEffect(ExpensesStore.sharedText) {
        ExpensesStore.sharedText?.let { fillFrom(it); ExpensesStore.sharedText = null }
    }

    val all = ExpensesStore.all
    val month = ExpenseMath.month(LocalDate.now())
    val totals = ExpenseMath.monthTotals(all, month)
    val mileage = ExpenseMath.mileages(all).firstOrNull()
    val perKm = ExpenseMath.costPerKm(all)
    val wide = LocalUiProfile.current.profile != UiProfile.PHONE

    Page(title = "Expenses", onBack = onBack) {
        item {
            SectionTitle("This month")
            val mileageText = mileage?.let { String.format(Locale.ROOT, "%.1f km/L", it.kmPerL) } ?: "2 full fills"
            val perKmText = perKm?.let { String.format(Locale.ROOT, "₹%.1f", it) } ?: "—"
            if (wide) {
                // Swipe pages (plan 3.8): key numbers in one row.
                val byKind = totals.toMap()
                val lastFill = all.filter { it.kind == ExpenseKind.FUEL }.maxWithOrNull(compareBy({ it.date }, { it.id }))
                KpiGrid(
                    listOf(
                        Kpi("This month", rs(totals.sumOf { it.second })),
                        Kpi("Fuel", rs(byKind[ExpenseKind.FUEL] ?: 0.0), note = "this month"),
                        Kpi("Toll / FASTag", rs(byKind[ExpenseKind.TOLL] ?: 0.0), note = "this month"),
                        Kpi("Cost per km", perKmText, note = "all costs"),
                        Kpi("Mileage", mileageText, note = "fill to fill"),
                        Kpi("Last fill", lastFill?.let { rs(it.amountRs) } ?: "—", note = lastFill?.date),
                    ),
                )
            } else {
                Row {
                    Tile("Spent", rs(totals.sumOf { it.second }), Modifier.weight(1f))
                    Tile("Mileage", mileageText, Modifier.weight(1f))
                    Tile("Cost per km", perKmText, Modifier.weight(1f))
                }
            }
            totals.forEach { (k, v) -> KeyValue(k.label, rs(v)) }

            SectionTitle("Add")
            OutlinedButton(onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                if (text.isNullOrBlank()) message = "Copy a FASTag or fuel SMS first, then tap here." else fillFrom(text)
            }, modifier = Modifier.fillMaxWidth()) { Text("Paste a FASTag or fuel SMS", fontSize = 16.sp) }
            PlainText("Or share an SMS to ${AppBrand.name} from your messages app. ${AppBrand.name} cannot read your messages by itself.", muted = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExpenseKind.entries.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
            }
            NumberField("Amount (₹)", amount) { amount = it }
            if (kind == ExpenseKind.FUEL) {
                NumberField("Litres", litres) { litres = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Filled to the top", fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = full, onCheckedChange = { full = it })
                }
            }
            NumberField("Odometer (km)", odo) { odo = it }
            OutlinedTextField(value = place, onValueChange = { place = it }, label = { Text("Place (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            BigButton("Save", enabled = amount.toDoubleOrNull() != null) {
                ExpensesStore.add(
                    context,
                    Expense(
                        id = System.currentTimeMillis(), date = LocalDate.now().toString(), kind = kind,
                        amountRs = amount.toDouble(),
                        litres = if (kind == ExpenseKind.FUEL) litres.toDoubleOrNull() else null,
                        odometerKm = odo.toDoubleOrNull(),
                        fullTank = kind == ExpenseKind.FUEL && full,
                        place = place.trim().ifEmpty { null },
                    ),
                )
                amount = ""
                litres = ""
                place = ""
                message = "Saved."
            }
            message?.let { PlainText(it) }
            SectionTitle("Recent")
            if (all.isEmpty()) PlainText("Nothing yet.", muted = true)
        }
        all.take(50).forEach { e ->
            item {
                Card(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("${e.kind.label} · ${rs(e.amountRs)}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(e.date, e.litres?.let { "$it L" }, e.odometerKm?.let { "${it.toLong()} km" }, if (e.fullTank) "full" else null, e.place).joinToString(" · "),
                                fontSize = 13.sp,
                            )
                        }
                        TextButton(onClick = { ExpensesStore.delete(context, e.id) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { v -> onChange(v.filter { it.isDigit() || it == '.' }) },
        label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}
