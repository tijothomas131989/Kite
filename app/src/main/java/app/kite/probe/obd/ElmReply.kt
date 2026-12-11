package app.kite.probe.obd

/** What an ELM327 reply means, after the prompt, echo and status lines are removed. */
sealed class ElmReply {
    /** Text lines with data or an AT answer ("OK", "ELM327 v2.3", "410C1AF8"). */
    data class Lines(val lines: List<String>) : ElmReply()

    /** The car did not answer this request. For a PID this usually means "not supported". */
    object NoData : ElmReply()

    /** The adapter reported a problem, in its own words. */
    data class Error(val message: String) : ElmReply()

    companion object {
        private val ERRORS = listOf(
            "UNABLE TO CONNECT", "BUS INIT", "CAN ERROR", "BUS ERROR", "BUS BUSY", "DATA ERROR",
            "FB ERROR", "BUFFER FULL", "STOPPED", "LV RESET", "ACT ALERT", "ERROR",
        )

        /** Splits a raw reply (everything up to and including '>') into a meaning. */
        fun parse(command: String, raw: String): ElmReply {
            val echo = ObdGuard.normalise(command)
            val lines = raw.replace('>', '\n')
                .split('\r', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .filterNot { ObdGuard.normalise(it) == echo }
                .filterNot { it.startsWith("SEARCHING") || it == "BUS INIT: ...OK" || it == "BUS INIT:...OK" }
            if (lines.isEmpty()) return Error("empty reply")
            if (lines.any { it == "NO DATA" }) return NoData
            if (lines.any { it == "?" }) return Error("? (adapter did not understand)")
            lines.firstOrNull { line -> ERRORS.any { line.startsWith(it) } }?.let { return Error(it) }
            return Lines(lines)
        }
    }
}
