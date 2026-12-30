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
