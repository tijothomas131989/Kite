package app.kite.probe.log

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import app.kite.probe.core.CrashScan
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Runs once at every start, off the main thread (field report 1, plan step 0.2).
 * Kite's crash catcher only sees Java crashes. A crash inside a camera or
 * graphics driver, or Android killing the app for memory, leaves nothing.
 * So at the next start Kite looks back:
 *  - Android 11+: the system's list of why the app's earlier runs ended.
 *  - Every version: the app's own earlier log lines that Android still keeps
 *    (only the app's own lines are readable), saved to previous-logcat.txt.
 * Findings go to stability.txt in this run's folder, app.log and the report.
 */
object StartupCheck {
    /** Plain lines for the report: earlier runs that ended badly. Empty when all is well. */
    @Volatile var findings: List<String> = emptyList()
        private set

    fun run(context: Context) {
        val app = context.applicationContext
        val dir = SessionLog.dir(app)
        val out = StringBuilder()
        val found = ArrayList<String>()
        out.append("Kite start-up check at ").append(Instant.now()).append('\n')
        out.append(MemoryInfo.line(app)).append("\n\n")
        AppLog.i("memory", MemoryInfo.line(app))

        runCatching { exitReasons(app, out, found) }.onFailure { out.append("Exit reasons: failed (${it.javaClass.simpleName}: ${it.message})\n") }
        runCatching { previousLogcat(dir, out, found) }.onFailure { out.append("Earlier log lines: failed (${it.javaClass.simpleName}: ${it.message})\n") }

        findings = found
        File(dir, CrashScan.STABILITY_FILE).writeText(out.toString())
        if (found.isEmpty()) AppLog.i("stability", "Earlier runs: no sign of a crash")
        else found.forEach { AppLog.i("stability", it) }
    }

    private fun exitReasons(context: Context, out: StringBuilder, found: MutableList<String>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            out.append("Exit reasons: Android ${Build.VERSION.RELEASE} does not keep them (needs Android 11).\n")
            return
        }
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences("stability", Context.MODE_PRIVATE)
        val lastSeen = prefs.getLong("last_exit_ms", 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 10)
        out.append("Exit reasons (newest first):\n")
        for (e in exits) {
            val name = CrashScan.exitReasonName(e.reason)
            out.append("  ${Instant.ofEpochMilli(e.timestamp)} pid ${e.pid}: $name, ${e.description.orEmpty()}, importance ${e.importance}, pss ${e.pss / 1024} MB, rss ${e.rss / 1024} MB\n")
            if (e.timestamp > lastSeen && CrashScan.isBadExit(e.reason)) {
                found += "An earlier run ended: $name at ${Instant.ofEpochMilli(e.timestamp)}" + (e.description?.let { " ($it)" } ?: "")
            }
        }
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("last_exit_ms", it).apply() }
    }

    private fun previousLogcat(dir: File, out: StringBuilder, found: MutableList<String>) {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "6000").redirectErrorStream(true).start()
        val lines = ArrayList<String>(6000)
        val reader = Thread {
            runCatching { p.inputStream.bufferedReader().useLines { seq -> seq.forEach { synchronized(lines) { lines += it } } } }
        }.also { it.start() }
        if (!p.waitFor(8, TimeUnit.SECONDS)) p.destroy()
        reader.join(2_000)
        val f = synchronized(lines) { CrashScan.scanLogcat(lines.toList(), Process.myPid()) }
        val total = synchronized(lines) { lines.size }
        out.append("\nEarlier log lines: ${f.earlierLines.size} from ${f.earlierPids.size} earlier run(s) (of $total lines Android kept)\n")
        if (f.earlierLines.isNotEmpty()) File(dir, CrashScan.PREVIOUS_LOGCAT_FILE).writeText(f.earlierLines.joinToString("\n", postfix = "\n"))
        if (f.signs.isNotEmpty()) {
            out.append("Crash signs:\n")
            f.signs.forEach { out.append("  ").append(it).append('\n') }
            found += "Crash signs in the earlier log (${f.signs.size}): " + f.signs.last().take(200)
        }
    }
}

/** One line about memory, for app.log at start and before each camera opens. */
object MemoryInfo {
    fun line(context: Context): String {
        val am = context.getSystemService(ActivityManager::class.java) ?: return "Memory: unknown"
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
        return "Memory: ${mi.availMem / 1_048_576} MB free of ${mi.totalMem / 1_048_576} MB" +
            (if (mi.lowMemory) " (LOW)" else "") +
            ", low mark ${mi.threshold / 1_048_576} MB; app uses $used of ${rt.maxMemory() / 1_048_576} MB (class ${am.memoryClass} MB)"
    }
}
