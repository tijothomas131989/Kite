package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.model.RunState

/** The recorder's decisions, kept pure so they are tested without a device. */
object DiagnosticsRules {
    /** How many problem records are kept. */
    const val KEEP_PROBLEMS = 50

    /** The journal is split in parts of this size; the newest [KEEP_SEGMENTS] are kept (about 50 MB). */
    const val SEGMENT_BYTES = 2L * 1024 * 1024
    const val KEEP_SEGMENTS = 25

    /** How the run that left [previous] behind ended, seen from a start on [boot] with [version]. */
    fun ending(previous: RunState?, boot: Int, version: Long): RunEnd = when {
        previous == null -> RunEnd.NONE
        previous.crashed -> RunEnd.CRASH
        // A car unit loses all power when the car is off: that is not a crash.
        previous.boot != boot -> RunEnd.POWER_OFF
        previous.version != version -> RunEnd.UPDATED
        previous.foreground || previous.recording || previous.steps.isNotEmpty() -> RunEnd.UNEXPECTED
        else -> RunEnd.BACKGROUND
    }

    /** The ids to delete so that only the newest [keep] stay. */
    fun expired(ids: List<Long>, keep: Int): List<Long> = ids.sorted().dropLast(keep)

    /** Where the app was, in words: "showing the Bowl view", "on the Settings page". */
    fun place(screen: String, view: String, steps: Set<String>): String {
        fun words(s: String) = s.split('_').joinToString(" ") { it.lowercase().replaceFirstChar(Char::uppercase) }
        val starting = steps.firstOrNull { it.startsWith("view:") }?.removePrefix("view:")
        return when {
            starting != null -> "opening the ${words(starting)} view"
            screen == "DASHBOARD" && view.isNotEmpty() -> "showing the ${words(view)} view"
            screen.isNotEmpty() -> "on the ${words(screen)} page"
            else -> "while starting"
        }
    }

    data class Guard(val fallBack: Boolean, val strikes: Int)

    /**
     * Whether Home should open "My car" instead of the view the last run was
     * starting when it ended. A crash is enough. Losing power once may just be
     * the car switched off right after it started, so that takes two in a row.
     */
    fun viewGuard(viewWasStarting: Boolean, end: RunEnd, strikes: Int): Guard = when {
        !viewWasStarting || end == RunEnd.UPDATED || end == RunEnd.NONE -> Guard(false, 0)
        end == RunEnd.POWER_OFF -> if (strikes + 1 >= 2) Guard(true, 0) else Guard(false, strikes + 1)
        else -> Guard(true, 0)
    }
}

/**
 * Spots a frozen screen. A watcher asks the main thread to answer, sleeps a
 * short slice and reports here. Time the whole app was paused by Android is not
 * counted: each slice counts for at most [maxSliceMs].
 */
class FreezeDetector(
    private val limitMs: Long = 3_000,
    private val repeatMs: Long = 5_000,
    private val maxSliceMs: Long = 1_500,
) {
    sealed interface Event {
        val blockedMs: Long

        data class Started(override val blockedMs: Long) : Event
        data class Ongoing(override val blockedMs: Long) : Event
        data class Ended(override val blockedMs: Long) : Event
    }

    private var blocked = 0L
    private var next = 0L

    fun tick(answered: Boolean, sliceMs: Long): Event? {
        if (answered) {
            val was = blocked
            val reported = next > 0
            blocked = 0
            next = 0
            return if (reported) Event.Ended(was) else null
        }
        blocked += sliceMs.coerceIn(0, maxSliceMs)
        if (blocked < limitMs) return null
        if (next == 0L) {
            next = blocked + repeatMs
            return Event.Started(blocked)
        }
        if (blocked >= next) {
            next = blocked + repeatMs
            return Event.Ongoing(blocked)
        }
        return null
    }
}

/**
 * Keeps private things out of the journal, whatever a log line said: VINs,
 * number plates, map positions, e-mail addresses, phone numbers and most of a
 * Bluetooth address.
 */
object Scrub {
    private val VIN = Regex("""\b(?=[A-HJ-NPR-Z0-9]*[A-HJ-NPR-Z])(?=[A-HJ-NPR-Z0-9]*\d)[A-HJ-NPR-Z0-9]{17}\b""")
    private val PLATE = Regex("""\b[A-Z]{2}[ -]?\d{1,2}[ -]?[A-Z]{1,3}[ -]?\d{4}\b""")
    private val PLACE = Regex("""-?\d{1,3}\.\d{4,}\s*[,; ]\s*-?\d{1,3}\.\d{4,}""")
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val PHONE = Regex("""\+\d[\d -]{8,}\d""")
    private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}:){4}([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2})\b""")

    fun line(text: String): String = text
        .replace(EMAIL, "<email>")
        .replace(VIN, "<vin>")
        .replace(PLATE, "<plate>")
        .replace(PLACE, "<place>")
        .replace(PHONE, "<phone>")
        .replace(MAC) { "xx:xx:xx:xx:" + it.groupValues[1] }
}
