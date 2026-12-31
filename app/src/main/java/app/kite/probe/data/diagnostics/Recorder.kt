package app.kite.probe.data.diagnostics

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import app.kite.probe.BuildConfig
import app.kite.probe.BuildInfo
import app.kite.probe.core.CrashScan
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.model.RunState
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.domain.usecase.DiagnosticsRules
import app.kite.probe.domain.usecase.FreezeDetector
import app.kite.probe.domain.usecase.Scrub
import java.io.File
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's flight recorder (docs/DIAGNOSTICS-PLAN.md). [start] runs before
 * anything else in the app. It keeps a journal of what happens, writes what the
 * app is doing to disk every few seconds, notices a frozen screen and a crash,
 * and at the next start turns a bad ending into a problem record.
 *
 * A car unit loses all power when the car is off, so everything is forced onto
 * the storage within two seconds, and switching off is not counted as a crash.
 */
class Recorder(
    private val app: Application,
    /** True while the app records video in the background. */
    private val isRecording: () -> Boolean,
) : DiagnosticsRepository {
    private val store = DiagnosticsStore(File(app.filesDir, "diagnostics"))
    private val started = SystemClock.elapsedRealtime()
    private val worker = HandlerThread("kite-recorder")
    private lateinit var handler: Handler

    private val lock = Any()
    private var state = RunState()

    override var previousEnd = RunEnd.NONE
        private set
    override var previousSteps: Set<String> = emptySet()
        private set

    /** Call once, first thing in Application.onCreate. */
    fun start() {
        val previous = store.readState()
        val boot = runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0) }.getOrDefault(0)
        val version = BuildConfig.VERSION_CODE.toLong()
        previousEnd = DiagnosticsRules.ending(previous, boot, version)
        previousSteps = previous?.steps.orEmpty()
        // Read what the last run wrote before adding anything to it.
        val last = if (previousEnd == RunEnd.UNEXPECTED || previousEnd == RunEnd.CRASH) store.tail(JOURNAL_LINES) else emptyList()
        state = RunState(run = (previous?.run ?: 0) + 1, boot = boot, version = version, pid = Process.myPid(), beatMs = System.currentTimeMillis())
        store.writeState(state)
        note("run", "Run ${state.run} started: ${versionLabel()} on ${device()}. Earlier run: ${previousEnd.name}")
        catchCrashes()
        worker.start()
        handler = Handler(worker.looper)
        handler.postDelayed(beat, BEAT_MS)
        handler.postDelayed(sync, SYNC_MS)
        watchScreen()
        watchLifecycle()
        thread("kite-logcat") { followLogcat() }
        thread("kite-look-back") { lookBack(previous, last) }
    }

    // ---- the journal ----

    override fun note(tag: String, message: String) {
        val now = SystemClock.elapsedRealtime() - started
        val clean = Scrub.line(message).replace('\r', ' ').replace('\n', ' ')
        store.append("${STAMP.format(Instant.now())} r${state.run} +${"%.1f".format(Locale.ROOT, now / 1000.0)}s $tag: $clean")
    }

    override fun screen(name: String) {
        if (state.screen == name) return
        note("page", name)
        change { it.copy(screen = name) }
    }

    override fun view(name: String) {
        if (state.view == name) return
        note("view", name)
        change { it.copy(view = name) }
    }

    override fun stepStarted(step: String) {
        note("step", "$step started")
        val s = synchronized(lock) { state.copy(steps = state.steps + step).also { state = it } }
        // On disk before the step runs: the step may be what closes the app.
        store.writeState(s)
        store.sync()
    }

    override fun stepDone(step: String) {
        if (step !in state.steps) return
        note("step", "$step done")
        change { it.copy(steps = it.steps - step) }
    }

    private fun change(f: (RunState) -> RunState) {
        synchronized(lock) { state = f(state) }
        if (!::handler.isInitialized) return
        handler.removeCallbacks(save)
        handler.post(save)
    }

    private val save = Runnable { store.writeState(synchronized(lock) { state }) }

    // ---- the heartbeat ----

    private var beats = 0
    private var lastHeat = ""

    private val beat = object : Runnable {
        override fun run() {
            runCatching {
                val memory = memory()
                val heat = heat()
                val s = synchronized(lock) {
                    state.copy(beatMs = System.currentTimeMillis(), memory = memory, heat = heat, recording = isRecording()).also { state = it }
                }
                store.writeState(s)
                // A line in the journal now and then, and at once when something changes.
                if (++beats % BEATS_PER_LINE == 0 || heat != lastHeat) {
                    note("beat", "${s.screen} ${s.view} ${if (s.foreground) "on screen" else "off screen"}; $memory; $heat")
                    lastHeat = heat
                }
            }
            handler.postDelayed(this, BEAT_MS)
        }
    }

    private val sync = object : Runnable {
        override fun run() {
            store.sync()
            handler.postDelayed(this, SYNC_MS)
        }
    }

    private fun memory(): String {
        val am = app.getSystemService(ActivityManager::class.java) ?: return ""
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory() + Debug.getNativeHeapAllocatedSize()) / 1_048_576
        return "memory free ${mi.availMem / 1_048_576} MB${if (mi.lowMemory) " (LOW)" else ""}, app $used MB"
    }

    private fun heat(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ""
        val level = app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: return ""
        return "heat $level"
    }

    // ---- crashes and freezes ----

    private fun catchCrashes() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                note("crash", "${error.javaClass.name}: ${error.message} on thread ${thread.name}")
                val s = synchronized(lock) { state.copy(crashed = true).also { state = it } }
                store.addProblem(
                    ProblemKind.CRASH, System.currentTimeMillis(),
                    "Crash: ${error.javaClass.simpleName}, ${place(s)}",
                    describe(s) + "\nThread: ${thread.name}\n$trace\nLast journal lines:\n" + store.tail(JOURNAL_LINES).joinToString("\n"),
                )
                store.writeState(s)
                store.sync()
            }
            before?.uncaughtException(thread, error)
        }
    }

    /** Asks the main thread to answer once a second; a silence of 3 seconds is a frozen screen. */
    private fun watchScreen() = thread("kite-watchdog") {
        val main = Handler(Looper.getMainLooper())
        val answered = AtomicBoolean(true)
        var asking = false
        var problem = 0L
        var where = ""
        val detector = FreezeDetector()
        var last = SystemClock.uptimeMillis()
        while (true) {
            if (!asking) {
                asking = true
                answered.set(false)
                main.post { answered.set(true) }
            }
            Thread.sleep(1_000)
            val now = SystemClock.uptimeMillis()
            val slice = now - last
            last = now
            val ok = answered.get()
            if (ok) asking = false
            if (Debug.isDebuggerConnected()) continue
            when (val e = detector.tick(ok, slice)) {
                is FreezeDetector.Event.Started -> {
                    val s = synchronized(lock) { state }
                    val stack = mainStack()
                    where = place(s)
                    note("freeze", "Screen not answering for ${e.blockedMs / 1000} s at ${stack.lineSequence().firstOrNull()?.trim()}")
                    // Written now: the unit may be switched off while it is still stuck.
                    problem = store.addProblem(
                        ProblemKind.FREEZE, System.currentTimeMillis(), "Screen frozen, $where",
                        describe(s) + "\nThe main thread was here:\n$stack\nLast journal lines:\n" + store.tail(JOURNAL_LINES).joinToString("\n"),
                    )
                    store.sync()
                }
                is FreezeDetector.Event.Ongoing -> {
                    store.updateProblem(problem, "Screen frozen ${e.blockedMs / 1000} s, $where", "After ${e.blockedMs / 1000} s it was here:\n${mainStack()}")
                    store.sync()
                }
                is FreezeDetector.Event.Ended -> {
                    store.updateProblem(problem, "Screen frozen ${e.blockedMs / 1000} s, $where")
                    note("freeze", "Screen answers again after ${e.blockedMs / 1000} s")
                }
                null -> Unit
            }
        }
    }

    private fun mainStack(): String = Looper.getMainLooper().thread.stackTrace.take(40).joinToString("\n") { "    at $it" }

    // ---- the app's life ----

    private fun watchLifecycle() {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var shown = 0

            override fun onActivityStarted(activity: Activity) {
                shown++
                change { it.copy(foreground = true) }
            }

            override fun onActivityStopped(activity: Activity) {
                shown--
                if (shown <= 0) change { it.copy(foreground = false) }
            }

            override fun onActivityCreated(activity: Activity, saved: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, out: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = note("memory", "Android asks to free memory (level $level); ${memory()}")
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = note("memory", "Android is low on memory; ${memory()}")
        })
    }

    /**
     * Copies the app's own warnings and errors from Android's log into the
     * journal, as they happen: camera and graphics drivers write there, and a
     * small unit throws old lines away within minutes.
     */
    private fun followLogcat() {
        val p = ProcessBuilder("logcat", "-v", "brief", "--pid=${Process.myPid()}", "-T", "1", "*:W", "Choreographer:I")
            .redirectErrorStream(true).start()
        var second = 0L
        var count = 0
        var previous = ""
        p.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                // Kite's own lines are in the journal already.
                if ("/Kite/" in line || line.startsWith("-----") || line == previous || NOISE.any { it in line }) continue
                previous = line
                val now = SystemClock.elapsedRealtime() / 1000
                if (now != second) {
                    second = now
                    count = 0
                }
                if (++count <= LOGCAT_LINES_PER_SECOND) note("log", line)
            }
        }
    }

    // ---- looking back at the run before ----

    private fun lookBack(previous: RunState?, last: List<String>) {
        var closed = 0L
        if (previousEnd == RunEnd.UNEXPECTED && previous != null) {
            closed = store.addProblem(
                ProblemKind.CLOSED, previous.beatMs, "Closed by itself, ${place(previous)}",
                describe(previous) + "\nLast journal lines:\n" + last.joinToString("\n"),
            )
            note("problem", "The earlier run closed by itself, ${place(previous)}")
        }
        runCatching { exitReasons(closed) }.onFailure { note("run", "Exit reasons not read: ${it.message}") }
        if (previous != null && previousEnd != RunEnd.POWER_OFF) {
            runCatching { earlierLog(previous.pid, closed) }.onFailure { note("run", "Earlier log not read: ${it.message}") }
        }
        store.sync()
    }

    /** Android 11 and newer keeps why each process ended. */
    private fun exitReasons(closed: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = app.getSystemService(ActivityManager::class.java) ?: return
        val prefs = app.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val seen = prefs.getLong("exit", 0L)
        val exits = am.getHistoricalProcessExitReasons(app.packageName, 0, 5)
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("exit", it).apply() }
        for (e in exits.filter { it.timestamp > seen }) {
            val name = CrashScan.exitReasonName(e.reason)
            val text = "Android says: $name at ${Instant.ofEpochMilli(e.timestamp)}, ${e.description.orEmpty()}, pss ${e.pss / 1024} MB"
            note("exit", text)
            if (closed > 0) {
                store.updateProblem(closed, more = text)
                return
            }
            // A native crash or "not responding" is a problem even when off screen.
            if (e.reason == 5 || e.reason == 6) store.addProblem(ProblemKind.SYSTEM, e.timestamp, "Android: $name", text)
        }
    }

    /** What the earlier process wrote to Android's log, when Android still has it. */
    private fun earlierLog(pid: Int, closed: Long) {
        if (pid <= 0) return
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "6000").redirectErrorStream(true).start()
        val lines = ArrayList<String>(6000)
        val reader = thread("kite-logcat-back") {
            p.inputStream.bufferedReader().useLines { seq -> seq.forEach { synchronized(lines) { lines += it } } }
        }
        if (!p.waitFor(8, TimeUnit.SECONDS)) p.destroy()
        reader.join(2_000)
        val all = synchronized(lines) { lines.toList() }
        val theirs = all.filter { PID.find(it)?.groupValues?.get(1)?.toIntOrNull() == pid }
        if (theirs.isEmpty()) return
        val signs = CrashScan.scanLogcat(theirs, Process.myPid()).signs
        val text = "Android's log from that run:\n" + theirs.takeLast(LOGCAT_BACK_LINES).joinToString("\n") { Scrub.line(it) }
        when {
            closed > 0 -> store.updateProblem(closed, more = text)
            previousEnd != RunEnd.CRASH && signs.any { "Fatal signal" in it || "SIGSEGV" in it || "SIGABRT" in it } ->
                store.addProblem(ProblemKind.SYSTEM, System.currentTimeMillis(), "Native crash in the earlier run", text)
        }
    }

    // ---- reading it back ----

    override fun problems(): List<Problem> = store.problems()

    override fun storedBytes(): Long = store.storedBytes()

    override fun exportFiles(): List<Pair<String, File>> {
        store.sync()
        return store.exportFiles()
    }

    override fun journal(lines: Int): List<String> = store.tail(lines)

    override fun about(): String = "${versionLabel()} on ${device()}"

    override fun writeReport(out: OutputStream, summary: String) {
        store.sync()
        store.writeZip(out, summary)
    }

    override fun deleteAll() {
        store.deleteAll()
        note("run", "Problem records and journal deleted by the user")
    }

    // ---- words ----

    private fun versionLabel() = BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT)

    private fun device() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"

    private fun place(s: RunState) = DiagnosticsRules.place(s.screen, s.view, s.steps)

    private fun describe(s: RunState) = buildString {
        append("Run ${s.run}, ${versionLabel()}, ${device()}\n")
        append("Page: ${s.screen}; Home view: ${s.view}; on screen: ${if (s.foreground) "yes" else "no"}; recording: ${if (s.recording) "yes" else "no"}\n")
        if (s.steps.isNotEmpty()) append("In progress: ${s.steps.joinToString()}\n")
        if (s.memory.isNotEmpty()) append("${s.memory}; ${s.heat}\n")
        if (s.beatMs > 0) append("Last sign of life: ${Instant.ofEpochMilli(s.beatMs)}\n")
    }

    private fun thread(name: String, body: () -> Unit): Thread =
        Thread({ runCatching(body) }, name).apply {
            isDaemon = true
            start()
        }

    private companion object {
        const val BEAT_MS = 5_000L
        const val SYNC_MS = 2_000L
        const val BEATS_PER_LINE = 6
        const val JOURNAL_LINES = 200
        const val LOGCAT_BACK_LINES = 150
        const val LOGCAT_LINES_PER_SECOND = 20
        /** Android's own remarks about every app: they explain nothing and crowd the journal. */
        val NOISE = listOf("Accessing hidden ", "type=1400 audit(")
        val PID = Regex("""^\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+(\d+)\s""")
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS'Z'").withZone(ZoneId.of("UTC"))
    }
}
