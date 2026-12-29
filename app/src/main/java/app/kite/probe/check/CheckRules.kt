package app.kite.probe.check

import java.util.Locale

/**
 * The plain rules of the car check (docs/DRIVE-PLAN.md, Stage 0): no Android
 * here, so they are unit tested. The recorder of Stage 2 uses the same folder
 * and file names.
 */
object RecordingNames {
    const val ROOT = "Kite"
    const val RECORDINGS = "Recordings"

    /** Folders under the pendrive's top: Kite / Recordings / 2026-12-29. */
    fun folders(date: String): List<String> = listOf(ROOT, RECORDINGS, date)

    /** 140512-360.mp4: the start time of the piece, then which camera. */
    fun video(time: String, camera: String): String = "$time-$camera.mp4"
}

/** Frame timing while recording, from the camera's own timestamps. Nothing is allocated per frame. */
class FrameGaps(private val gapNs: Long = 200_000_000L) {
    var frames = 0L
        private set

    /** Pauses longer than [gapNs] between two frames. */
    var gaps = 0
        private set
    var longestNs = 0L
        private set
    private var last = 0L

    @Synchronized
    fun add(timestampNs: Long) {
        if (last != 0L) {
            val d = timestampNs - last
            if (d > longestNs) longestNs = d
            if (d > gapNs) gaps++
        }
        last = timestampNs
        frames++
    }

    /** The camera was taken away: the time without it is counted as lost, not as a gap between frames. */
    @Synchronized
    fun breakHere() {
        last = 0L
    }
}

/** What happened to the unit between "I am switching the car off" and now. */
object PowerCheck {
    /** [sleptMs] is time spent asleep since the unit last started (elapsed real time minus up time). */
    data class Mark(val bootCount: Int, val sleptMs: Long, val wallMs: Long)

    fun verdict(before: Mark, now: Mark): String {
        val away = ((now.wallMs - before.wallMs) / 1000).coerceAtLeast(0)
        return when {
            now.bootCount != before.bootCount -> "The unit restarted (away $away s)"
            now.sleptMs - before.sleptMs > 5_000 -> "The unit slept ${(now.sleptMs - before.sleptMs) / 1000} s and woke (away $away s)"
            else -> "The unit stayed awake (away $away s)"
        }
    }
}

/** The result of one long recording, as one line for a person. */
data class RecordResult(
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
        val fps = if (seconds > lostSeconds) frames.toDouble() / (seconds - lostSeconds) else 0.0
        val mbPerMin = if (seconds > lostSeconds) bytes / 1_048_576.0 / ((seconds - lostSeconds) / 60.0) else 0.0
        return String.format(
            Locale.ROOT,
            "%s, %d s on %s: %.1f frames a second, %d gaps (longest %d ms), %d files, %.0f MB a minute, camera taken %d times (%d s), heat level %d. %s",
            size, seconds, where, fps, gaps, longestGapMs, pieces, mbPerMin, lost, lostSeconds, hottest, ended,
        )
    }
}

/** car_check.txt: the nine questions of the plan, each with what was found. */
object CheckSummary {
    /** Key in the saved answers, then the question. */
    val QUESTIONS = listOf(
        "record" to "1. Can Kite record the 4-view camera without gaps?",
        "taken" to "2. What happens when the car's 360 app or reverse takes the camera?",
        "maker" to "3. Does the car's own app record by itself?",
        "cameras" to "4. What are the cameras, and can they record together?",
        "pendrive" to "5. Can Kite write a Kite folder on the pendrive?",
        "home" to "6. Can Kite be the home screen, also after a restart?",
        "power" to "7. Ignition off and on: restart or sleep?",
        "voice" to "8. Is there an offline speaking voice?",
        "long" to "9. 30 minutes of recording with the map open: heat, gaps, memory?",
    )

    fun text(answers: Map<String, String>, header: String): String = buildString {
        append("Kite car check\n").append(header).append("\n\n")
        for ((key, question) in QUESTIONS) {
            append(question).append('\n')
            append(answers[key]?.takeIf { it.isNotBlank() }?.trim()?.lines()?.joinToString("\n") { "   $it" } ?: "   not done").append("\n\n")
        }
    }
}
