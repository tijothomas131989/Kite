package app.kite.probe.domain.model

/**
 * What the app is doing right now. The recorder keeps it on disk and updates it
 * all the time, so the next start can tell how the last run ended.
 */
data class RunState(
    /** Counts up with every start. Orders runs even when the clock is wrong (a car unit has no battery). */
    val run: Long = 0,
    /** The device's start count: a change means it was switched off or restarted. */
    val boot: Int = 0,
    val version: Long = 0,
    val pid: Int = 0,
    val foreground: Boolean = false,
    val recording: Boolean = false,
    val screen: String = "",
    val view: String = "",
    /** Risky things in progress, such as "view:BOWL". Empty when there are none. */
    val steps: Set<String> = emptySet(),
    /** The crash catcher wrote its record before the app died. */
    val crashed: Boolean = false,
    val beatMs: Long = 0,
    val memory: String = "",
    val heat: String = "",
)

/** How the run before this one ended. */
enum class RunEnd {
    /** There was no earlier run. */
    NONE,
    CRASH,
    /** Kite disappeared while it was in use. */
    UNEXPECTED,
    /** The device was switched off or restarted: normal in a car. */
    POWER_OFF,
    /** Android closed Kite while it was not on screen: normal. */
    BACKGROUND,
    /** A new version was installed. */
    UPDATED,
}

enum class ProblemKind { CRASH, FREEZE, CLOSED, SYSTEM }

/** One thing that went wrong, kept until the user deletes it (the newest 50). */
data class Problem(
    /** Counts up: newer problems have larger numbers. */
    val id: Long,
    val kind: ProblemKind,
    val atMs: Long,
    val title: String,
    val details: String,
)

/** Free and used memory at one moment, from the journal. */
data class MemorySample(val atMs: Long, val freeMb: Int, val appMb: Int, val low: Boolean)

/** One day's problems; [byKind] in the order of [ProblemKind]. */
data class DayProblems(val epochDay: Long, val byKind: List<Int>) {
    val total: Int get() = byKind.sum()
}

/** The numbers the Diagnostics page shows (DiagnosticsStats). */
data class DiagnosticsSummary(
    val total: Int,
    /** Problems in the last week. */
    val recent: Int,
    /** In the order of [ProblemKind]. */
    val byKind: List<Int>,
    val runs: Int,
    val runSeconds: Long,
    /** How the runs before ended. */
    val ends: Map<RunEnd, Int>,
    val memory: List<MemorySample>,
    val lowestFreeMb: Int?,
    val peakAppMb: Int?,
    val lowMemoryMoments: Int,
    val maxHeat: Int?,
    /** Error lines Android logged for the app. */
    val errorLines: Int,
    /** The last [app.kite.probe.domain.usecase.DiagnosticsStats.DAYS] days, oldest first. */
    val days: List<DayProblems>,
    val storedBytes: Long,
    /** First and last moment in the journal read; 0 when it is empty. */
    val fromMs: Long,
    val toMs: Long,
)
