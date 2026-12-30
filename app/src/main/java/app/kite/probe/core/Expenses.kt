package app.kite.probe.core

import kotlinx.serialization.Serializable
import java.time.LocalDate

enum class ExpenseKind(val label: String) {
    FUEL("Fuel"), TOLL("Toll / FASTag"), SERVICE("Service and repair"), WASH("Wash"),
    PARKING("Parking"), INSURANCE("Insurance"), PUC("PUC"), FINE("Fine / challan"), OTHER("Other"),
}

/** One expense, kept on the device. [date] is ISO yyyy-MM-dd. */
@Serializable
data class Expense(
    val id: Long,
    val date: String,
    val kind: ExpenseKind,
    val amountRs: Double,
    val litres: Double? = null,
    val odometerKm: Double? = null,
    /** Tank filled to the top: needed for an honest km/L. */
    val fullTank: Boolean = false,
    val place: String? = null,
    val note: String? = null,
)

data class Mileage(val kmPerL: Double, val km: Double, val litres: Double, val from: String, val to: String)

object ExpenseMath {
    /**
     * km/L between full-tank fills: distance between two full fills divided
     * by all litres added after the first, up to and including the second.
     * Fills without an odometer reading are skipped. Newest first.
     */
    fun mileages(all: List<Expense>): List<Mileage> {
        val fuel = all.filter { it.kind == ExpenseKind.FUEL && it.litres != null && it.litres > 0 }
            .sortedWith(compareBy({ it.date }, { it.odometerKm ?: Double.MAX_VALUE }, { it.id }))
        val out = ArrayList<Mileage>()
        var lastFull: Expense? = null
        var litres = 0.0
        for (e in fuel) {
            val prev = lastFull
            if (prev != null) litres += e.litres!!
            if (e.fullTank && e.odometerKm != null) {
                if (prev != null && prev.odometerKm != null) {
                    val km = e.odometerKm - prev.odometerKm
                    if (km > 0 && litres > 0) out += Mileage(km / litres, km, litres, prev.date, e.date)
                }
                lastFull = e
                litres = 0.0
            }
        }
        return out.reversed()
    }

    /** Total per kind for one month (yyyy-MM), biggest first. */
    fun monthTotals(all: List<Expense>, month: String): List<Pair<ExpenseKind, Double>> =
        all.filter { it.date.startsWith(month) }.groupBy { it.kind }
            .map { (k, v) -> k to v.sumOf { it.amountRs } }.sortedByDescending { it.second }

    /** Running cost in Rs per km over all expenses that fall within the odometer span, or null. */
    fun costPerKm(all: List<Expense>): Double? {
        val odo = all.mapNotNull { it.odometerKm }
        if (odo.size < 2) return null
        val km = odo.max() - odo.min()
        if (km < 50) return null
        // Spend after the first odometer reading (the first fill only sets the start).
        val first = all.filter { it.odometerKm != null }.minBy { it.odometerKm!! }
        val spend = all.filter { it.date >= first.date && it.id != first.id }.sumOf { it.amountRs }
        return spend / km
    }

    fun month(date: LocalDate): String = date.toString().substring(0, 7)

    /** Rs per litre at the newest fuel fill that has litres, or null. */
    fun lastFuelPrice(all: List<Expense>): Double? =
        all.filter { it.kind == ExpenseKind.FUEL && (it.litres ?: 0.0) > 0 && it.amountRs > 0 }
            .maxWithOrNull(compareBy({ it.date }, { it.id }))
            ?.let { it.amountRs / it.litres!! }

    /** Fuel cost in Rs per km at a given economy, or null. */
    fun fuelCostPerKm(pricePerLitre: Double?, kmPerLitre: Double?): Double? =
        if (pricePerLitre == null || kmPerLitre == null || kmPerLitre <= 0) null else pricePerLitre / kmPerLitre
}

/** What a pasted bank or FASTag SMS says. Fields the message lacks are null. */
data class SmsExpense(
    val kind: ExpenseKind?,
    val amountRs: Double?,
    val balanceRs: Double?,
    val place: String?,
    val vehicle: String?,
)

/**
 * Reads FASTag toll and fuel payment SMS that the user pastes or shares into
 * Kite. No SMS permission: the app never reads the inbox (D38). Bank formats
 * vary, so this looks for the common words, and the user checks the form
 * before saving.
 */
object SmsParser {
    private val money = Regex("""(?i)(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val vehicleRe = Regex("""\b([A-Z]{2})[ -]?(\d{1,2})[ -]?([A-Z]{0,3})[ -]?(\d{4})\b""")
    private val plaza = Regex("""(?i)\bat\s+([A-Za-z0-9 .&'()-]{3,48}?)\s*(?:toll\s*plaza|plaza|toll)\b""")
    private val merchant = Regex("""(?i)\b(?:at|to|towards)\s+([A-Za-z0-9 .&'-]{3,40}?)(?=\s+on\s|\s+ref|\s+via|[.,]|\s*$)""")
    private val fuelWords = listOf(
        "petrol", "diesel", "fuel", "filling station", "fuels", "hpcl", "bpcl", "iocl", "indian oil", "indianoil",
        "bharat petroleum", "hindustan petroleum", "nayara", "shell", "jio-bp", "jio bp", "reliance petroleum", "cng",
    )
    private val tollWords = listOf("fastag", "toll", "netc", "plaza")
    private val debitWords = listOf("debited", "deducted", "paid", "spent", "debit", "charged", "sent", "purchase", "txn")

    fun parse(text: String): SmsExpense? {
        val t = text.replace('\n', ' ')
        val lower = t.lowercase()
        val debit = debitWords.any { Regex("""\b$it\b""").containsMatchIn(lower) }
        if (!debit && tollWords.none { it in lower }) return null
        // Money coming in (a recharge or refund) is not an expense.
        if (listOf("credited", "recharge", "recharged", "loaded", "refund").any { it in lower } && !debit) return null
        val kind = when {
            tollWords.any { it in lower } -> ExpenseKind.TOLL
            fuelWords.any { it in lower } -> ExpenseKind.FUEL
            else -> null
        }
        var amount: Double? = null
        var balance: Double? = null
        for (m in money.findAll(t)) {
            val v = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: continue
            val before = lower.substring(maxOf(0, m.range.first - 28), m.range.first)
            if ("bal" in before || "available" in before || "avl" in before) {
                if (balance == null) balance = v
            } else if (amount == null) {
                amount = v
            }
        }
        if (amount == null) return null
        val vehicle = vehicleRe.find(t.uppercase())?.let { m -> m.groupValues.drop(1).joinToString("") }
        val place = (if (kind == ExpenseKind.TOLL) plaza.find(t) else null)?.groupValues?.get(1)?.trim()
            ?: merchant.find(t)?.groupValues?.get(1)?.trim()?.takeIf { p -> p.none { it.isDigit() } || p.length > 6 }
        return SmsExpense(kind, amount, balance, place?.trimEnd('.', ',')?.ifEmpty { null }, vehicle)
    }
}
