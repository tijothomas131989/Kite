package app.kite.probe.core

// Pure rules that keep logs small. Measured on a Samsung SM-A546B
// (field report 2026-12-10): sensors asked for 20 Hz arrived at about 122 Hz,
// 19 MB in 5.5 minutes. Tested in StorageTest.

/**
 * Lets an event through at most once per [periodNs], judged by the event's
 * own timestamp. Android treats a sensor period as a hint, so this is what
 * really sets the log rate. Not thread-safe: one per sensor thread.
 */
class RateGate(private val periodNs: Long) {
    private var last = Long.MIN_VALUE

    fun accept(timestampNs: Long): Boolean {
        if (last != Long.MIN_VALUE && timestampNs - last < periodNs && timestampNs >= last) return false
        last = timestampNs
        return true
    }
}

object Retention {
    /** All logs and media together are kept under this. The current run is never deleted. */
    const val BUDGET_BYTES = 500L * 1024 * 1024

    /** Below this much free storage, logging pauses. */
    const val MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024

    /**
     * Which runs to delete, oldest first, so the total fits [budget].
     * [runs] are (name, bytes); names sort by time (yyyyMMdd-HHmmss).
     */
    fun runsToDelete(runs: List<Pair<String, Long>>, current: String, budget: Long = BUDGET_BYTES): List<String> {
        var total = runs.sumOf { it.second }
        val out = ArrayList<String>()
        for ((name, bytes) in runs.sortedBy { it.first }) {
            if (total <= budget) break
            if (name == current) continue
            out += name
            total -= bytes
        }
        return out
    }

    /** The newest [keep] of [names] (time-sortable), for the export. */
    fun newest(names: List<String>, keep: Int): List<String> = names.sorted().takeLast(keep)
}

object GpsSpeed {
    /**
     * GPS speed to trust, in km/h. A parked phone showed up to 9 km/h of
     * noise, which added 0.1 km to the odometer in 5 minutes. Speeds under
     * 3 km/h, or under twice the reported speed uncertainty, count as 0.
     */
    fun trusted(speedKmh: Float?, accuracyKmh: Float?): Float? {
        if (speedKmh == null) return null
        if (speedKmh < 3f) return 0f
        if (accuracyKmh != null && accuracyKmh > 0f && speedKmh < 2f * accuracyKmh) return 0f
        return speedKmh
    }
}

/**
 * How much of the OBD conversation goes to obd_raw.log: everything for the
 * first 2 minutes of a connection (start-up and first polls), then every
 * reply that is not a plain answer, and 1 in 20 of the plain answers.
 */
object ObdLogPolicy {
    const val FULL_MS = 120_000L
    const val SAMPLE_EVERY = 20

    fun logRaw(msSinceConnect: Long, plainAnswer: Boolean, counter: Long): Boolean =
        msSinceConnect < FULL_MS || !plainAnswer || counter % SAMPLE_EVERY == 0L

    /** obd.csv: at most 2 rows a second per PID. */
    const val DECODED_PERIOD_NS = 500_000_000L
}
