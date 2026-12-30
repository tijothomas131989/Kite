package app.kite.probe.drive

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/*
 * The plain rules of recording (docs/DRIVE-PLAN.md): file names, gaps, when to
 * start, and what to delete when the pendrive is full. No Android here, so CI
 * tests all of it.
 */

/** Kite / Recordings / date / time-camera.mp4 on the pendrive. */
object RecordingNames {
    const val ROOT = "Kite"
    const val RECORDINGS = "Recordings"
    private val TIME = DateTimeFormatter.ofPattern("HHmmss", Locale.ENGLISH)

    fun folders(date: LocalDate): List<String> = listOf(ROOT, RECORDINGS, date.toString())

    fun time(t: LocalTime): String = t.format(TIME)

    fun video(time: LocalTime, camera: String): String = "${time(time)}-$camera.mp4"

    /** The data files of one drive, named after its start: 140512-gps.csv. */
    fun data(start: LocalTime, kind: String): String = "${time(start)}-$kind"
}

/** Counts pauses between camera frames longer than [gapNs]: what "without gaps" means. */
class FrameGaps(private val gapNs: Long = 200_000_000L) {
    private var last = Long.MIN_VALUE

    var frames = 0L
        private set
    var gaps = 0
        private set
    var longestNs = 0L
        private set

    @Synchronized
    fun add(ns: Long) {
        frames++
        if (last != Long.MIN_VALUE) {
            val d = ns - last
            if (d > longestNs) longestNs = d
            if (d > gapNs) gaps++
        }
        last = ns
    }

    /** A break that is already known (the camera was taken): the pause after it is not counted twice. */
    @Synchronized
    fun breakHere() {
        last = Long.MIN_VALUE
    }
}

/** When recording starts by itself. */
object RecordingPolicy {
    fun autoStart(carMode: Boolean, cameraAllowed: Boolean, stoppedByUser: Boolean, recording: Boolean): Boolean =
        carMode && cameraAllowed && !stoppedByUser && !recording

    /** How long the screen may be off before recording ends: a short blank is not "car off". */
    const val SCREEN_OFF_GRACE_MS = 20_000L
}

/** One file under Kite/Recordings. */
data class StoredFile(val day: String, val name: String, val size: Long)

/** Which recordings go when space is short: the oldest first, never a file of the drive being recorded. */
object LoopRules {
    private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
    private val OURS = Regex("""\d{6}-[A-Za-z0-9]+\.(mp4|csv|json|txt)""")

    fun toDelete(files: List<StoredFile>, freeBytes: Long, wantedBytes: Long, today: String, driveStart: String): List<StoredFile> {
        if (freeBytes >= wantedBytes) return emptyList()
        var free = freeBytes
        val out = ArrayList<StoredFile>()
        val old = files
            // Only Kite's own names, and nothing from the drive that is being written.
            .filter { DAY.matches(it.day) && OURS.matches(it.name) && !(it.day == today && it.name.substringBefore('-') >= driveStart) }
            .sortedWith(compareBy<StoredFile> { it.day }.thenBy { it.name })
        for (f in old) {
            if (free >= wantedBytes) break
            out += f
            free += f.size
        }
        return out
    }
}

/** The rows of the data files. Times are the unit's clock, the same one that names the videos. */
object TripRows {
    const val GPS_HEADER = "time,lat,lon,speed_kmh,bearing_deg,accuracy_m,satellites"
    const val OBD_HEADER = "time,speed_kmh,rpm,coolant_c,fuel_pct,volts"

    private fun n(v: Double?, decimals: Int): String = if (v == null || v.isNaN()) "" else String.format(Locale.ENGLISH, "%.${decimals}f", v)

    fun gps(time: String, lat: Double?, lon: Double?, speedKmh: Double?, bearing: Double?, accuracy: Double?, satellites: Int?): String =
        "$time,${n(lat, 7)},${n(lon, 7)},${n(speedKmh, 1)},${n(bearing, 1)},${n(accuracy, 1)},${satellites ?: ""}"

    fun obd(time: String, speedKmh: Double?, rpm: Double?, coolant: Double?, fuel: Double?, volts: Double?): String =
        "$time,${n(speedKmh, 0)},${n(rpm, 0)},${n(coolant, 0)},${n(fuel, 0)},${n(volts, 2)}"
}

/** The numbers of one recording, as the helper's report shows them. */
data class RecordSummary(
    val size: String,
    val seconds: Long,
    val frames: Long,
    val gaps: Int,
    val longestGapMs: Long,
    val pieces: Int,
    val bytes: Long,
    val lost: Int,
    val lostSeconds: Long,
    val hottest: Int,
    val where: String,
    val ended: String,
) {
    fun line(): String {
        val fps = if (seconds > 0) frames.toDouble() / seconds else 0.0
        return "$size, ${seconds / 60} min ${seconds % 60} s, ${String.format(Locale.ENGLISH, "%.1f", fps)} frames/s, " +
            "$gaps gap(s), longest pause $longestGapMs ms, $pieces file(s), ${bytes / 1_000_000} MB on $where, " +
            "camera taken $lost time(s) for $lostSeconds s, heat level $hottest. $ended"
    }
}
