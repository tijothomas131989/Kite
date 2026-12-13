package app.kite.probe.trip

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.core.Expense
import app.kite.probe.log.AppLog
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Car expenses in files/expenses.json, on the device only (D38). Newest first. */
object ExpensesStore {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val ser = ListSerializer(Expense.serializer())

    var all: List<Expense> by mutableStateOf(emptyList())
        private set

    /** Text shared into Kite from another app (an SMS), waiting for the Expenses screen. */
    var sharedText: String? by mutableStateOf(null)

    private fun file(context: Context) = File(context.applicationContext.filesDir, "expenses.json")

    fun load(context: Context) {
        all = runCatching { json.decodeFromString(ser, file(context).readText()) }.getOrDefault(emptyList())
            .sortedWith(compareByDescending<Expense> { it.date }.thenByDescending { it.id })
    }

    fun add(context: Context, e: Expense) {
        save(context, (listOf(e) + all).sortedWith(compareByDescending<Expense> { it.date }.thenByDescending { it.id }))
        AppLog.i("expenses", "Added ${e.kind.label} Rs ${e.amountRs}")
    }

    fun delete(context: Context, id: Long) {
        save(context, all.filterNot { it.id == id })
        AppLog.i("expenses", "Deleted one")
    }

    private fun save(context: Context, list: List<Expense>) {
        all = list
        val f = file(context)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(json.encodeToString(ser, list))
        tmp.renameTo(f)
    }

    /** CSV for the report export: amounts and dates only, never SMS text. */
    fun csv(): String = buildString {
        append("date,kind,amount_rs,litres,odometer_km,full_tank,place\n")
        for (e in all.sortedBy { it.date }) {
            append(e.date).append(',').append(e.kind.name).append(',').append(e.amountRs).append(',')
                .append(e.litres ?: "").append(',').append(e.odometerKm ?: "").append(',').append(e.fullTank).append(',')
                .append(e.place?.replace(",", " ") ?: "").append('\n')
        }
    }
}
