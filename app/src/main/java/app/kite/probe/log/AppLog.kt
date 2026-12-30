package app.kite.probe.log

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * app.log: what the app did, in plain words, one line per event (columns
 * tag, message). Keeps the last 200 lines in memory for the crash file.
 * Generous on purpose: a failed field test must still explain itself.
 */
object AppLog {
    private var csv: CsvWriter? = null
    private val recent = ArrayDeque<String>()

    fun init(context: Context) {
        if (csv == null) csv = SessionLog.csv(context, "app.log", "tag,message")
    }

    @Synchronized
    fun i(tag: String, message: String) {
        Log.i("Kite/$tag", message)
        csv?.row(tag, message)
        // Every line reaches the disk at once (field report 1): a run killed by
        // Android or a driver crash must not lose its last lines. app.log is small.
        csv?.flush()
        recent.addLast("${Instant.now()} $tag: $message")
        while (recent.size > 200) recent.removeFirst()
    }

    @Synchronized
    fun recentLines(): List<String> = recent.toList()

    @Synchronized
    fun flush() {
        csv?.flush()
    }
}

/**
 * Writes crash-<time>.txt (stack trace and the last 200 app.log lines) into
 * the session folder, then lets Android handle the crash as usual. The next
 * start lists it on the Settings screen and the report includes it.
 */
object CrashLog {
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val name = "crash-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt"
                File(SessionLog.dir(app), name).writeText(
                    buildString {
                        append("Kite Probe crashed on thread ").append(thread.name).append(" at ").append(Instant.now()).append("\n\n")
                        append(trace).append("\n\nLast app.log lines:\n")
                        AppLog.recentLines().forEach { append(it).append('\n') }
                    },
                )
                AppLog.flush()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Crash files from earlier runs, newest first. */
    fun earlierCrashes(context: Context): List<File> {
        val current = SessionLog.dir(context)
        return SessionLog.allSessions(context)
            .filter { it != current }
            .flatMap { s -> s.listFiles { f -> f.name.startsWith("crash-") }.orEmpty().toList() }
            .sortedByDescending { it.name }
    }
}
