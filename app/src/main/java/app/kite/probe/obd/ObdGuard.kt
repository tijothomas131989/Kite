package app.kite.probe.obd

/**
 * The only gate between Kite and the car. Read only: AT adapter set-up from a
 * fixed list, Mode 01 (live data, up to 6 PIDs), Mode 03 (stored codes) and
 * Mode 09 PID 02 (VIN). Everything else is refused. Allow-list: docs/OBD-ADAPTER.md.
 */
object ObdGuard {
    private val AT_ALLOWED = setOf(
        "ATZ", "ATD", "ATE0", "ATL0", "ATS0", "ATH0", "ATH1", "ATAT1",
        "ATSP0", "ATI", "AT@1", "ATRV", "ATDP", "ATDPN",
    )
    private val MODE01 = Regex("01(?:[0-9A-F]{2}){1,6}")

    /** Upper case, no spaces: the exact text Kite sends (without the trailing CR). */
    fun normalise(command: String): String = command.filterNot { it.isWhitespace() }.uppercase()

    fun isAllowed(command: String): Boolean {
        val c = normalise(command)
        return c in AT_ALLOWED || MODE01.matches(c) || c == "03" || c == "0902"
    }
}
