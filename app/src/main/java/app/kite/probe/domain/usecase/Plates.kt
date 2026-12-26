package app.kite.probe.domain.usecase

/** A number plate read by [Plates.check]. */
sealed class PlateCheck {
    /** A state-series plate such as KL 05 AB 1234. */
    data class State(val text: String, val state: String, val rto: Int, val series: String, val number: Int, val oldCode: Boolean) : PlateCheck()

    /** A Bharat-series plate such as 22 BH 1234 AA (registered in year 20YY). */
    data class Bharat(val text: String, val year: Int, val number: Int, val series: String) : PlateCheck()

    data class Problem(val reason: String) : PlateCheck()
}

/**
 * Indian registration plate format check (plan 4.4). Offline and gentle: it
 * says whether the plate has the usual shape, never whether it is registered.
 */
object Plates {
    /** Letter codes in use on plates today, and the CLDR state they belong to. */
    private val CODES = mapOf(
        "AN" to "AN", "AP" to "AP", "AR" to "AR", "AS" to "AS", "BR" to "BR", "CG" to "CG", "CH" to "CH",
        "DD" to "DH", "DL" to "DL", "GA" to "GA", "GJ" to "GJ", "HP" to "HP", "HR" to "HR", "JH" to "JH",
        "JK" to "JK", "KA" to "KA", "KL" to "KL", "LA" to "LA", "LD" to "LD", "MH" to "MH", "ML" to "ML",
        "MN" to "MN", "MP" to "MP", "MZ" to "MZ", "NL" to "NL", "OD" to "OD", "PB" to "PB", "PY" to "PY",
        "RJ" to "RJ", "SK" to "SK", "TN" to "TN", "TR" to "TR", "TG" to "TS", "TS" to "TS", "UK" to "UK",
        "UP" to "UP", "WB" to "WB",
    )

    /** Codes from before a state was renamed or merged; such plates stay valid. */
    private val OLD = mapOf("OR" to "OD", "UA" to "UK", "DN" to "DH", "CT" to "CG")

    private val STATE = Regex("^([A-Z]{2})([0-9]{1,2})([A-Z]{0,3})([0-9]{1,4})$")
    private val BHARAT = Regex("^([0-9]{2})BH([0-9]{4})([A-Z]{1,2})$")

    /** "kl-05 ab.1234" -> "KL05AB1234". */
    fun clean(text: String): String = text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    /** The CLDR state code for a plate's letters, for example "KL" -> "KL", "TG" -> "TS". */
    fun stateOf(code: String): String? = CODES[code] ?: OLD[code]

    fun check(text: String): PlateCheck {
        val t = clean(text)
        if (t.isEmpty()) return PlateCheck.Problem("Type the number as on the plate, for example KL 05 AB 1234.")
        BHARAT.matchEntire(t)?.let { m ->
            val (yy, num, series) = m.destructured
            if (series.any { it == 'I' || it == 'O' }) return PlateCheck.Problem("Bharat-series letters never use I or O.")
            if (num.toInt() == 0) return PlateCheck.Problem("The number cannot be 0000.")
            return PlateCheck.Bharat("$yy BH $num $series", 2000 + yy.toInt(), num.toInt(), series)
        }
        if (t.length >= 4 && t.substring(2, 4) == "BH") return PlateCheck.Problem("A Bharat-series plate looks like 22 BH 1234 AA.")
        val m = STATE.matchEntire(t) ?: return PlateCheck.Problem("A plate looks like KL 05 AB 1234: state letters, RTO number, up to 3 letters, up to 4 digits.")
        val (code, rto, series, num) = m.destructured
        val old = code !in CODES && code in OLD
        if (code !in CODES && !old) return PlateCheck.Problem("$code is not a state code used on plates.")
        if (rto.toInt() == 0) return PlateCheck.Problem("The RTO number cannot be 00.")
        if (num.toInt() == 0) return PlateCheck.Problem("The number cannot be 0000.")
        if (series.any { it == 'I' || it == 'O' } && code != "DL") return PlateCheck.Problem("Series letters do not use I or O; check for 1 or 0.")
        val text2 = listOf(code, rto.padStart(2, '0'), series, num.padStart(4, '0')).filter { it.isNotEmpty() }.joinToString(" ")
        return PlateCheck.State(text2, CODES[code] ?: OLD.getValue(code), rto.toInt(), series, num.toInt(), old)
    }
}
