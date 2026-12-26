package app.kite.probe.stress

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.camera.RecordTarget
import app.kite.probe.camera.RecordingCamera
import app.kite.probe.log.AppLog
import app.kite.probe.log.SessionLog
import app.kite.probe.report.Status
import app.kite.probe.report.StressCamera
import app.kite.probe.report.StressSection
import app.kite.probe.report.WriteSpeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The stress test: records every camera at once (1080p or less, H.264, no
 * sound) for the chosen time, and once a second logs heat, CPU, memory,
 * frame rates and write speed to thermal.csv. Stops early when the tablet
 * gets too hot or storage runs low. Recordings are deleted afterwards: only
 * the measurements are kept. Samples live in preallocated arrays.
 */
object StressRunner {
    const val MAX_SECONDS = 1800
    const val MAX_CAMERAS = 8
    private val scope = MainScope() + app.kite.probe.log.LogErrors

    var running by mutableStateOf(false)
        private set
    var progress by mutableStateOf("")
        private set
    var result by mutableStateOf<StressSection?>(null)
        private set

    /** Bumped once a second so charts redraw. */
    var tick by mutableIntStateOf(0)
        private set
    @Volatile private var stopRequested = false

    // Per-second samples. [count] is how many are valid.
    var count = 0
        private set
    val cpu = FloatArray(MAX_SECONDS + 1)
    val pssMb = FloatArray(MAX_SECONDS + 1)
    val writeMbps = FloatArray(MAX_SECONDS + 1)
    val batteryC = FloatArray(MAX_SECONDS + 1)
    val thermal = FloatArray(MAX_SECONDS + 1)
    val fps = Array(MAX_CAMERAS) { FloatArray(MAX_SECONDS + 1) }
    private val bytes = LongArray(MAX_SECONDS + 1)
    var cameraLabels: List<String> = emptyList()
        private set

    fun stop() {
        stopRequested = true
    }

    /** [usbTree] is a folder picked with "Save to" (for example a USB drive); null means the tablet's storage. */
    fun start(context: Context, seconds: Int, usbTree: Uri?) {
        if (running) return
        val app = context.applicationContext
        running = true
        stopRequested = false
        count = 0
        result = null
        scope.launch {
            try {
                result = run(app, seconds.coerceIn(10, MAX_SECONDS), usbTree)
                AppLog.i("stress", "Finished: ${result?.status} ${result?.stoppedEarlyReason ?: ""}")
            } catch (e: Exception) {
                AppLog.i("stress", "Crashed: ${e.javaClass.simpleName} ${e.message}")
                progress = "Stopped by an error: ${e.message}"
            } finally {
                running = false
            }
        }
    }

    /** For a report built while the test runs: says so, with what is known so far. */
    fun liveSection(): StressSection? {
        if (!running) return result
        return StressSection(
            status = Status.NOT_RUN,
            notes = "The stress test was still running when this report was built ($count s so far). Build the report again after it finishes.",
            durationSec = count, stoppedEarlyReason = null, camerasRecorded = cameraLabels.size, droppedFrames = 0,
            avgFps = emptyList(), writeMBps = WriteSpeed(null, null), peakThermalStatus = null, memoryPeakMb = null,
            file = "thermal.csv", plannedSec = plannedSec,
        )
    }

    private var plannedSec: Int? = null

    private suspend fun run(app: Context, seconds: Int, usbTree: Uri?): StressSection {
        val notes = ArrayList<String>()
        plannedSec = seconds
        val cm = app.getSystemService(CameraManager::class.java)
        val ids = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList()).take(MAX_CAMERAS)
        val dir = File(SessionLog.dir(app), "stress").also { it.mkdirs() }
        if (usbTree == null) {
            val need = StressMath.bytesNeeded(ids.size, seconds)
            val free = dir.usableSpace
            if (free < need) {
                progress = "Not enough free space: ${need / 1_000_000} MB needed, ${free / 1_000_000} MB free. Choose a shorter time or a USB drive."
                AppLog.i("stress", progress)
                return StressSection(
                    status = Status.FAILED, notes = progress, durationSec = 0, stoppedEarlyReason = "not enough free space",
                    camerasRecorded = 0, droppedFrames = 0, avgFps = emptyList(), writeMBps = WriteSpeed(null, null), peakThermalStatus = null,
                    memoryPeakMb = null, file = "thermal.csv", plannedSec = seconds, target = "internal",
                )
            }
        }
        val csv = SessionLog.csv(app, "thermal.csv", "thermal_status,thermal_headroom,battery_c,cpu_percent,pss_mb,avail_mb,free_mb,write_mbps,fps_per_camera")
        AppLog.i("stress", "Start: ${ids.size} cameras, $seconds s, to ${if (usbTree == null) "tablet storage" else "picked folder"}")

        // 1. Start every camera. One that will not start is a finding, not a stop.
        val recorders = ArrayList<RecordingCamera>()
        val problems = LinkedHashMap<String, String>()
        val docs = ArrayList<Uri>()
        for (id in ids) {
            progress = "Starting camera $id…"
            val target = try {
                makeTarget(app, id, dir, usbTree, docs)
            } catch (e: Exception) {
                problems[id] = "could not create the file: ${e.message}"
                continue
            }
            val rec = RecordingCamera(app, id, target, 1920, 1080)
            try {
                rec.start()
                recorders += rec
            } catch (e: Exception) {
                problems[id] = e.message ?: e.javaClass.simpleName
                runCatching { rec.stop() }
            }
        }
        cameraLabels = recorders.map { "cam ${it.id}" }
        if (ids.isEmpty()) notes += "Android lists no cameras."
        problems.forEach { (id, why) -> notes += "Camera $id did not record: $why" }

        // 2. Sample once a second.
        val pm = app.getSystemService(PowerManager::class.java)
        val am = app.getSystemService(ActivityManager::class.java)
        val cores = Runtime.getRuntime().availableProcessors()
        val lastFrames = LongArray(recorders.size)
        var lastCpu = Process.getElapsedCpuTime()
        var lastWall = SystemClock.elapsedRealtime()
        var stopReason: String? = null
        var peakThermal = -1
        var peakHeadroom: Float? = null
        var peakCpu = 0f
        var peakPss = 0f
        var peakBattery: Float? = null
        val memInfo = ActivityManager.MemoryInfo()
        val fpsText = StringBuilder()
        val startWall = SystemClock.elapsedRealtime()

        while (recorders.isNotEmpty() && count < seconds && !stopRequested) {
            delay(1_000)
            val nowWall = SystemClock.elapsedRealtime()
            val nowCpu = Process.getElapsedCpuTime()
            val cpuPct = StressMath.cpuPercent(nowCpu - lastCpu, nowWall - lastWall, cores)
            lastCpu = nowCpu
            lastWall = nowWall

            val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm.currentThermalStatus else null
            val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) pm.getThermalHeadroom(10) else null
            val batt = batteryTemp(app)
            val pss = Debug.getPss() / 1024f
            am.getMemoryInfo(memInfo)
            val free = runCatching { StatFs(dir.path).availableBytes / 1_000_000 }.getOrNull()
            var total = 0L
            for (r in recorders) total += r.bytesWritten()

            val i = count
            bytes[i] = total
            writeMbps[i] = if (i == 0) 0f else ((total - bytes[i - 1]) / 1e6).toFloat()
            cpu[i] = cpuPct
            pssMb[i] = pss
            batteryC[i] = batt ?: Float.NaN
            thermal[i] = status?.toFloat() ?: Float.NaN
            fpsText.setLength(0)
            for ((k, r) in recorders.withIndex()) {
                val f = r.frames
                fps[k][i] = (f - lastFrames[k]).toFloat()
                lastFrames[k] = f
                if (k > 0) fpsText.append(';')
                fpsText.append(fps[k][i].toInt())
            }
            count = i + 1
            tick++

            csv.row(status, headroom, batt, cpuPct, pss, memInfo.availMem / 1_000_000, free, writeMbps[i], fpsText.toString())
            if (status != null && status > peakThermal) peakThermal = status
            if (headroom != null && !headroom.isNaN() && (peakHeadroom == null || headroom > peakHeadroom)) peakHeadroom = headroom
            if (cpuPct > peakCpu) peakCpu = cpuPct
            if (pss > peakPss) peakPss = pss
            if (batt != null && (peakBattery == null || batt > peakBattery)) peakBattery = batt

            val left = seconds - count
            progress = String.format(Locale.ROOT, "Recording %d cameras · %d:%02d left · %.1f MB/s", recorders.size, left / 60, left % 60, writeMbps[i])
            stopReason = StressMath.stopReason(status, headroom, batt, free)
            if (stopReason != null) break
        }
        if (stopRequested && stopReason == null) stopReason = "stopped by hand"
        csv.close()
        val elapsed = (SystemClock.elapsedRealtime() - startWall) / 1000.0

        // 3. Stop, measure, delete the recordings.
        progress = "Stopping…"
        val cams = ArrayList<StressCamera>()
        withContext(Dispatchers.IO) {
            for (r in recorders) {
                val problem = r.stop()
                val secs = r.elapsedSec()
                cams += StressCamera(
                    id = r.id,
                    size = r.size?.let { "${it.width}x${it.height}" },
                    targetFps = r.fps,
                    frames = r.frames,
                    failedFrames = r.failedFrames,
                    avgFps = if (secs > 0) r.frames / secs else null,
                    bytes = r.bytesWritten(),
                    problem = problem,
                )
            }
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
            for (d in docs) runCatching { DocumentsContract.deleteDocument(app.contentResolver, d) }
        }
        problems.forEach { (id, why) -> cams += StressCamera(id, null, null, 0, 0, null, 0, why) }
        val lost = cams.filter { it.size != null && it.problem?.startsWith("camera lost") == true }
        lost.forEach { notes += "Camera ${it.id}: ${it.problem}. Its frame rate and dropped frames count the time after that too." }
        notes += "Recordings were deleted after measuring, to save space."
        notes += "CPU is this app only: the camera and video encoder work in system processes and is not counted."
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) notes += "Thermal status needs Android 10 or newer."

        val recorded = cams.filter { it.size != null }
        val speed = StressMath.writeSpeed(bytes, count)
        progress = "Done."
        return StressSection(
            status = StressMath.status(ids.size, recorders.size, (stopReason != null && stopReason != "stopped by hand") || lost.isNotEmpty()),
            notes = notes.joinToString("\n"),
            durationSec = elapsed.toInt(),
            stoppedEarlyReason = stopReason ?: lost.firstOrNull()?.let { "camera ${it.id}: ${it.problem}" },
            camerasRecorded = recorders.size,
            droppedFrames = recorded.sumOf { StressMath.droppedFrames(it.targetFps ?: 30, elapsed, it.frames, it.failedFrames) },
            avgFps = recorded.mapNotNull { it.avgFps },
            writeMBps = WriteSpeed(speed?.first, speed?.second),
            peakThermalStatus = if (peakThermal >= 0) StressMath.thermalName(peakThermal) else null,
            memoryPeakMb = if (peakPss > 0) peakPss.toInt() else null,
            file = "thermal.csv",
            plannedSec = seconds,
            target = if (usbTree == null) "internal" else "usb",
            cameras = cams,
            cpuPeakPercent = peakCpu,
            batteryTempPeakC = peakBattery,
            thermalHeadroomPeak = peakHeadroom,
        )
    }

    private fun makeTarget(app: Context, id: String, dir: File, tree: Uri?, docs: MutableList<Uri>): RecordTarget {
        if (tree == null) {
            val f = File(dir, "stress-cam$id.mp4")
            return RecordTarget(f.name, null, f)
        }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(app.contentResolver, parent, "video/mp4", "kite-stress-cam$id.mp4")
            ?: throw IllegalStateException("the folder refused a new file")
        docs += doc
        val pfd = app.contentResolver.openFileDescriptor(doc, "rw") ?: throw IllegalStateException("could not open the new file")
        return RecordTarget("USB kite-stress-cam$id.mp4", pfd.fileDescriptor, null, pfd)
    }

    private fun batteryTemp(context: Context): Float? {
        val i: Intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10f
    }
}
