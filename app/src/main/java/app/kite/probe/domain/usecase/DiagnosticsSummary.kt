package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.DayProblems
import app.kite.probe.domain.model.DiagnosticsSummary
import app.kite.probe.domain.model.MemorySample
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunEnd
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Turns the recorder's problem records and journal into the numbers the Diagnostics page shows.
 * The journal's lines are "2026-12-31 10:00:00.000Z r12 +3.4s tag: message" (Recorder).
 */
object DiagnosticsStats {
    /** The days the problem chart shows, ending today. */
    const val DAYS = 14
    /** The memory chart shows at most this many points. */
    const val MEMORY_POINTS = 120
    /** "Recent" for the verdict at the top. */
    const val RECENT_DAYS = 7

    private val LINE = Regex("""^(\S+) (\S+Z) r(\d+) \+([\d.]+)s (\w+): (.*)$""")
    private val MEMORY = Regex("""memory free (\d+) MB( \(LOW\))?, app (\d+) MB""")
    private val HEAT = Regex("""heat (\d+)""")
    private val EARLIER = Regex("""Earlier run: ([A-Z_]+)""")

    fun summarize(problems: List<Problem>, journal: List<String>, storedBytes: Long, nowMs: Long, zone: ZoneId): DiagnosticsSummary {
        val runs = LinkedHashMap<Long, Double>()
        val ends = java.util.EnumMap<RunEnd, Int>(RunEnd::class.java)
        val memory = ArrayList<MemorySample>()
        var maxHeat: Int? = null
        var errors = 0
        var first = 0L
        var last = 0L
        for (line in journal) {
            val m = LINE.matchEntire(line) ?: continue
            val (day, time, run, offset, tag, message) = m.destructured
            val at = runCatching { Instant.parse("${day}T$time").toEpochMilli() }.getOrNull() ?: continue
            if (first == 0L) first = at
            last = at
            val r = run.toLong()
            runs[r] = maxOf(runs[r] ?: 0.0, offset.toDoubleOrNull() ?: 0.0)
            when (tag) {
                "run" -> EARLIER.find(message)?.let { e ->
                    val end = RunEnd.entries.firstOrNull { it.name == e.groupValues[1] }
                    if (end != null && end != RunEnd.NONE) ends[end] = (ends[end] ?: 0) + 1
                }
                "beat", "memory" -> {
                    MEMORY.find(message)?.let {
                        memory += MemorySample(at, it.groupValues[1].toInt(), it.groupValues[3].toInt(), it.groupValues[2].isNotEmpty())
                    }
                    HEAT.find(message)?.let { maxHeat = maxOf(maxHeat ?: 0, it.groupValues[1].toInt()) }
                }
                "log" -> if (message.startsWith("E/")) errors++
            }
        }

        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val byDay = problems.groupBy { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() }
        val days = (DAYS - 1 downTo 0).map { back ->
            val d: LocalDate = today.minusDays(back.toLong())
            val on = byDay[d].orEmpty()
            DayProblems(d.toEpochDay(), ProblemKind.entries.map { k -> on.count { it.kind == k } })
        }
        val recentFrom = today.minusDays(RECENT_DAYS - 1L)
        val recent = problems.count { !Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate().isBefore(recentFrom) }

        return DiagnosticsSummary(
            total = problems.size,
            recent = recent,
            byKind = ProblemKind.entries.map { k -> problems.count { it.kind == k } },
            runs = runs.size,
            runSeconds = runs.values.sum().toLong(),
            ends = ends,
            memory = thin(memory, MEMORY_POINTS),
            lowestFreeMb = memory.minOfOrNull { it.freeMb },
            peakAppMb = memory.maxOfOrNull { it.appMb },
            lowMemoryMoments = memory.count { it.low },
            maxHeat = maxHeat,
            errorLines = errors,
            days = days,
            storedBytes = storedBytes,
            fromMs = first,
            toMs = last,
        )
    }

    /** At most [max] samples: of each stretch the least free memory and the most used, so no dip is lost. */
    fun thin(samples: List<MemorySample>, max: Int): List<MemorySample> {
        if (samples.size <= max) return samples
        return (0 until max).map { i ->
            val part = samples.subList(i * samples.size / max, (i + 1) * samples.size / max)
            MemorySample(part.first().atMs, part.minOf { it.freeMb }, part.maxOf { it.appMb }, part.any { it.low })
        }
    }

    fun kindName(kind: ProblemKind): String = when (kind) {
        ProblemKind.CRASH -> "Crashes"
        ProblemKind.FREEZE -> "Freezes"
        ProblemKind.CLOSED -> "Closed by itself"
        ProblemKind.SYSTEM -> "System"
    }

    fun endName(end: RunEnd): String = when (end) {
        RunEnd.NONE -> "First run"
        RunEnd.CRASH -> "Crashed"
        RunEnd.UNEXPECTED -> "Closed by itself"
        RunEnd.POWER_OFF -> "Switched off"
        RunEnd.BACKGROUND -> "Closed off screen"
        RunEnd.UPDATED -> "App updated"
    }

    fun duration(seconds: Long): String = when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min"
        else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
    }

    fun size(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes / 1e6)

    /** The page's numbers and the problems as plain text, for the clipboard and the report. */
    fun text(s: DiagnosticsSummary, problems: List<Problem>, about: String, zone: ZoneId): String = buildString {
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).withZone(zone)
        appendLine("Kite diagnostics")
        appendLine(about)
        if (s.toMs > 0) appendLine("Journal from ${time.format(Instant.ofEpochMilli(s.fromMs))} to ${time.format(Instant.ofEpochMilli(s.toMs))}")
        appendLine()
        appendLine("Problems: ${s.total} (${s.recent} in the last $RECENT_DAYS days)")
        ProblemKind.entries.forEach { appendLine("  ${kindName(it)}: ${s.byKind[it.ordinal]}") }
        appendLine("App runs: ${s.runs}, running ${duration(s.runSeconds)}")
        if (s.ends.isNotEmpty()) appendLine("Runs ended: " + s.ends.entries.joinToString { "${endName(it.key)} ${it.value}" })
        s.lowestFreeMb?.let { appendLine("Lowest free memory: $it MB; the app's most: ${s.peakAppMb} MB; low-memory moments: ${s.lowMemoryMoments}") }
        s.maxHeat?.let { appendLine("Highest heat level: $it") }
        appendLine("Error lines in Android's log: ${s.errorLines}")
        appendLine("Records on the device: ${size(s.storedBytes)}")
        if (problems.isNotEmpty()) {
            appendLine()
            appendLine("Newest problems:")
            problems.take(TEXT_PROBLEMS).forEach { appendLine("  ${time.format(Instant.ofEpochMilli(it.atMs))}  ${it.title}") }
        }
    }.let { text -> text.lineSequence().joinToString("\n") { Scrub.line(it) } }

    private const val TEXT_PROBLEMS = 20
}
