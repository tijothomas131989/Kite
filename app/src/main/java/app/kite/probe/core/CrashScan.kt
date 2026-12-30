package app.kite.probe.core

/**
 * Finding crash clues after the fact (field report 1: the app died with no
 * crash file, and a crash file from an older run was left out of the zip).
 * Pure: tested in CrashScanTest.
 */
object CrashScan {
    /** Files that explain a crash or an unexpected stop. */
    fun isCrashFile(name: String): Boolean =
        (name.startsWith("crash-") && name.endsWith(".txt")) || name == STABILITY_FILE || name == PREVIOUS_LOGCAT_FILE

    const val STABILITY_FILE = "stability.txt"
    const val PREVIOUS_LOGCAT_FILE = "previous-logcat.txt"

    /**
     * Crash files of runs that are NOT in the export, so they still reach the
     * zip, under logs/crashes/<run>-<file>. [runs] maps run folder name to its file names.
     */
    fun extraForExport(runs: Map<String, List<String>>, included: Set<String>): List<Pair<String, String>> =
        runs.filterKeys { it !in included }.toSortedMap()
            .flatMap { (run, files) -> files.filter(::isCrashFile).sorted().map { run to it } }

    fun zipPath(run: String, file: String) = "logs/crashes/$run-$file"

    /**
     * Lines Android logs when an app dies. Only the app's own log lines are
     * readable (same user id), which includes earlier runs of the app.
     */
    private val SIGNS = listOf(
        "FATAL EXCEPTION", "Fatal signal", "Abort message", "OutOfMemoryError", "ANR in",
        "CameraAccessException", "Camera service died", "camera service has died", "binder died",
        "DeadObjectException", "SIGSEGV", "SIGABRT", "native crash",
    )

    /** threadtime format: "12-16 22:08:01.123  1234  1250 E Tag: message". */
    private val LINE = Regex("""^\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+(\d+)\s+\d+\s+([VDIWEF])\s+(.*)$""")

    data class LogcatFindings(
        /** Lines from earlier processes of the app (not this run), oldest first, at most [keep]. */
        val earlierLines: List<String>,
        /** Crash signs among them, at most 40. */
        val signs: List<String>,
        /** Process ids of earlier runs seen in the log. */
        val earlierPids: Set<Int>,
    )

    fun scanLogcat(lines: List<String>, myPid: Int, keep: Int = 3000): LogcatFindings {
        val earlier = ArrayList<String>()
        val pids = LinkedHashSet<Int>()
        for (line in lines) {
            val m = LINE.find(line) ?: continue
            val pid = m.groupValues[1].toIntOrNull() ?: continue
            if (pid == myPid) continue
            earlier += line
            pids += pid
        }
        val kept = if (earlier.size > keep) earlier.subList(earlier.size - keep, earlier.size).toList() else earlier
        val signs = kept.filter { l ->
            val level = LINE.find(l)?.groupValues?.get(2)
            (level == "E" || level == "F" || level == "W") && SIGNS.any { it in l }
        }.takeLast(40)
        return LogcatFindings(kept, signs, pids)
    }

    /** Android 11+ exit reasons that mean "it did not end normally". Names follow ApplicationExitInfo.REASON_*. */
    fun isBadExit(reason: Int): Boolean = reason in setOf(
        4, // REASON_CRASH
        5, // REASON_CRASH_NATIVE
        6, // REASON_ANR
        7, // REASON_INITIALIZATION_FAILURE
        3, // REASON_LOW_MEMORY
        9, // REASON_EXCESSIVE_RESOURCE_USAGE
        2, // REASON_SIGNALED
    )

    fun exitReasonName(reason: Int): String = when (reason) {
        1 -> "exit self"
        2 -> "killed by a signal"
        3 -> "low memory"
        4 -> "crash (Java)"
        5 -> "crash (native)"
        6 -> "not responding (ANR)"
        7 -> "start-up failed"
        8 -> "permission change"
        9 -> "too much CPU or memory"
        10 -> "closed by the user"
        11 -> "closed by the user (task removed)"
        12 -> "other"
        13 -> "frozen"
        14 -> "dependency died"
        else -> "unknown ($reason)"
    }
}
