package app.kite.probe.domain.usecase

/** A country or a state: a code and an English name (Unicode CLDR). */
data class Place(val code: String, val name: String)

/** What a PIN code tells: district and state code. */
data class PinPlace(val pin: String, val district: String, val state: String)

/**
 * Offline place lists (plan 4.3): countries and states from Unicode CLDR, and in
 * India districts and PIN codes from India Post's directory when the build has it.
 * Built from the small text files in assets/places (tools/data/build_places.py).
 */
class PlaceLists(
    val countries: List<Place>,
    private val states: Map<String, List<Place>>,
    private val districts: List<Pair<String, String>>,
    /** PIN codes as numbers, sorted, with the district line for each. */
    private val pins: IntArray,
    private val pinDistrict: IntArray,
    /** District names per state from the RTO list (D63), used when the PIN list lacks them. */
    private val moreDistricts: Map<String, List<String>> = emptyMap(),
) {
    fun country(code: String?): Place? = countries.firstOrNull { it.code == code }

    fun statesOf(country: String?): List<Place> = states[country].orEmpty()

    fun state(country: String?, code: String?): Place? = statesOf(country).firstOrNull { it.code == code }

    /** True when this build can fill district and state from a PIN code. */
    val hasPins: Boolean get() = pins.isNotEmpty()

    /**
     * District names of one Indian state, A to Z: India Post's names when the build
     * has the PIN list, plus the RTO list's names (D63). Same names in other spelling
     * (case, spaces, dots) appear once.
     */
    fun districtsOf(state: String?): List<String> {
        val all = districts.filter { it.first == state }.map { it.second } + moreDistricts[state].orEmpty()
        return all.distinctBy { key(it) }.sortedBy { it.lowercase() }
    }

    fun lookUp(pin: String): PinPlace? {
        val p = ProfileRules.cleanPin(pin) ?: return null
        val i = pins.binarySearch(p.toInt())
        if (i < 0) return null
        val (state, district) = districts.getOrNull(pinDistrict[i]) ?: return null
        return PinPlace(p, district, state)
    }

    companion object {
        val EMPTY = PlaceLists(emptyList(), emptyMap(), emptyList(), IntArray(0), IntArray(0))

        /**
         * Reads the asset texts. Bad lines are skipped, so a damaged file gives
         * shorter lists, never a crash.
         */
        fun parse(countries: String, states: String, districts: String?, pins: String?, moreDistricts: String? = null): PlaceLists {
            val c = lines(countries).mapNotNull { f -> if (f.size >= 2 && f[0].length == 2) Place(f[0], f[1]) else null }
            val s = lines(states).mapNotNull { f -> if (f.size >= 3) f[0] to Place(f[1], f[2]) else null }
                .groupBy({ it.first }, { it.second })
            val d = districts?.let { t -> lines(t).mapNotNull { f -> if (f.size >= 2) f[0] to f[1] else null } }.orEmpty()
            val keys = ArrayList<Int>()
            val values = ArrayList<Int>()
            pins?.let { t ->
                for (f in lines(t)) {
                    if (f.size < 2 || f[0].length != 6) continue
                    val pin = f[0].toIntOrNull() ?: continue
                    val di = f[1].toIntOrNull() ?: continue
                    if (di !in d.indices) continue
                    keys += pin
                    values += di
                }
            }
            // The file is sorted; sort again anyway so binary search stays right.
            val order = keys.indices.sortedBy { keys[it] }
            return PlaceLists(
                c,
                s,
                d,
                IntArray(order.size) { keys[order[it]] },
                IntArray(order.size) { values[order[it]] },
                moreDistricts?.let { t -> lines(t).mapNotNull { f -> if (f.size >= 2 && f[1].isNotEmpty()) f[0] to f[1] else null } }
                    .orEmpty().groupBy({ it.first }, { it.second }),
            )
        }

        private fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

        private fun lines(text: String): List<List<String>> =
            text.lineSequence().filter { it.isNotBlank() }.map { it.split('\t').map(String::trim) }.toList()
    }
}

/** Checks for the profile form (plan 4.3). Gentle: a problem is shown, saving is not blocked. */
object ProfileRules {
    /** "686 001" -> "686001"; null unless it is six digits not starting with 0. */
    fun cleanPin(text: String): String? {
        val d = text.filter { !it.isWhitespace() }
        return if (d.length == 6 && d.all(Char::isDigit) && d[0] != '0') d else null
    }

    /** Indian mobile numbers: 10 digits starting 6 to 9, with or without +91 or 0. */
    fun cleanIndianMobile(text: String): String? {
        var d = text.filter(Char::isDigit)
        if (d.length == 12 && d.startsWith("91")) d = d.substring(2)
        if (d.length == 11 && d.startsWith("0")) d = d.substring(1)
        return if (d.length == 10 && d[0] in '6'..'9') d else null
    }

    fun phoneProblem(text: String, country: String?): String? {
        if (text.isBlank()) return null
        val digits = text.count(Char::isDigit)
        return when {
            country == "IN" && cleanIndianMobile(text) == null -> "An Indian mobile number has 10 digits and starts with 6, 7, 8 or 9."
            digits < 6 || digits > 15 -> "A phone number has 6 to 15 digits."
            text.any { !it.isDigit() && it !in " +-()" } -> "Only digits, spaces, +, - and brackets."
            else -> null
        }
    }

    fun emailProblem(text: String): String? {
        if (text.isBlank()) return null
        val t = text.trim()
        val at = t.indexOf('@')
        val ok = at > 0 && at == t.lastIndexOf('@') && t.indexOf('.', at) > at + 1 && !t.endsWith('.') && t.none { it.isWhitespace() }
        return if (ok) null else "This does not look like an email address."
    }

    fun pinProblem(text: String, country: String?): String? {
        if (text.isBlank() || country != "IN") return null
        return if (cleanPin(text) == null) "A PIN code has 6 digits and does not start with 0." else null
    }
}
