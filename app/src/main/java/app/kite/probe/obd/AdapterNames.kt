package app.kite.probe.obd

/**
 * Which paired Bluetooth device Kite may connect to by itself. Pure: tested in AdapterNamesTest.
 *
 * Field report 1: Kite saved the owner's phone as "the adapter used last time"
 * and kept trying it at every start. Auto-connect now only picks names that
 * look like OBD adapters; any other device must be picked by hand each time.
 */
object AdapterNames {
    private val HINTS = listOf("obd", "elm", "vlink", "v-link", "vgate", "v-gate", "icar", "veepeak", "konnwei", "kiwi", "carista", "obdlink")

    fun looksLikeObd(name: String): Boolean {
        val n = name.lowercase()
        return HINTS.any { it in n }
    }

    /** What auto-connect should do with these paired devices (name, address). */
    sealed interface AutoTarget {
        data class Connect(val name: String, val address: String, val why: String) : AutoTarget
        data class Skip(val why: String) : AutoTarget
    }

    fun autoTarget(paired: List<Pair<String, String>>, lastAddress: String?): AutoTarget {
        val saved = paired.firstOrNull { it.second == lastAddress }
        if (saved != null && looksLikeObd(saved.first)) return AutoTarget.Connect(saved.first, saved.second, "the adapter used last time")
        val adapters = paired.filter { looksLikeObd(it.first) }
        val skipped = saved?.let { " Skipped ${it.first}: not an OBD adapter name (pick it by hand to use it)." }.orEmpty()
        return when {
            adapters.size == 1 -> AutoTarget.Connect(adapters[0].first, adapters[0].second, "the only paired OBD adapter.$skipped")
            adapters.isEmpty() -> AutoTarget.Skip("No OBD adapter paired.$skipped")
            else -> AutoTarget.Skip("Several adapters paired: pick one.$skipped")
        }
    }

    /** Tries without ever reaching the adapter before Kite stops and waits for the user. */
    const val MAX_FAILED_TRIES = 6
}
