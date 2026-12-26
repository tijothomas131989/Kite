package app.kite.probe.camera

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.log.SessionLog
import app.kite.probe.core.CameraAccess
import app.kite.probe.report.CamerasSection
import app.kite.probe.report.ScreenCaptureResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Holds the camera results for the screens and the report. Stills and clips go to <session>/media/. */
object CameraRunner {
    private val scope = MainScope() + app.kite.probe.log.LogErrors

    var section by mutableStateOf<CamerasSection?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var clipProgress by mutableStateOf<String?>(null)
        private set

    fun refresh(context: Context) {
        if (running) return
        running = true
        val app = context.applicationContext
        scope.launch {
            try {
                val stills = section?.list?.associate { it.id to (it.stillFile to it.clipFile) }.orEmpty()
                val s = withContext(Dispatchers.Default) {
                    val usb = runCatching { UsbProbe(app).collect() }.getOrDefault(emptyList())
                    CameraProbe(app).collect(usb)
                }
                // Keep stills, clips and the screen capture result already taken this run.
                val kept = s.copy(list = s.list.map { c -> stills[c.id]?.let { (st, cl) -> c.copy(stillFile = st, clipFile = cl) } ?: c })
                section = withRoad(kept, section?.access?.screenCapture ?: ScreenCapture.result)
            } finally {
                running = false
            }
        }
    }

    /** The screen capture test finished: keep the result and decide the road again. */
    fun onScreenCapture(r: ScreenCaptureResult) {
        section = section?.let { withRoad(it, r) }
    }

    private fun withRoad(s: CamerasSection, capture: ScreenCaptureResult?): CamerasSection {
        val a = s.access ?: return s
        val listed = s.list.count { !it.physical && it.id !in a.hiddenIds }
        val usbVideo = s.usbDevices.any { d -> d.classes.any { it.startsWith("video") } }
        val road = CameraAccess.road(listed, a.hiddenIds.size, usbVideo, capture?.fps, capture?.meanLuma)
        return s.copy(access = a.copy(road = road.id, advice = CameraAccess.advice(road, listed, a.cameraApps.size), screenCapture = capture))
    }

    fun mediaDir(context: Context): File = File(SessionLog.dir(context), "media").also { it.mkdirs() }

    fun stillFile(context: Context, id: String) = File(mediaDir(context), "cam$id.jpg")

    /** Picture layout per camera id, from its newest still (field report 1: the 360° 2×2 picture). */
    val layouts = androidx.compose.runtime.mutableStateMapOf<String, app.kite.probe.core.QuadLayout.Result>()

    fun onStill(id: String, file: File) {
        update(id) { it.copy(stillFile = "media/${file.name}") }
        scope.launch {
            val r = withContext(Dispatchers.Default) { QuadCheck.check(file) } ?: return@launch
            layouts[id] = r
            app.kite.probe.log.AppLog.i("camera", "$id still layout: ${r.layout.plain} (${r.reason})")
            setLayoutNote(id, "Picture layout: ${r.layout.plain} (${r.reason}).")
        }
    }

    /** Replaces the "Picture layout" or "Views" line in the camera's notes, for the report. */
    fun setLayoutNote(id: String, line: String) {
        val prefix = line.substringBefore(':') + ":"
        update(id) { c -> c.copy(notes = (c.notes.lines().filterNot { it.startsWith(prefix) } + line).filter { it.isNotBlank() }.joinToString("\n")) }
    }

    /** Opens each camera in turn without a preview, lets exposure settle, saves one still. */
    fun stillsFromAll(context: Context) {
        if (clipProgress != null) return
        val app = context.applicationContext
        val ids = section?.list?.filter { !it.physical }?.map { it.id }.orEmpty()
        scope.launch {
            for (id in ids) {
                clipProgress = "Still from camera $id…"
                val cam = PreviewCamera(app, id)
                try {
                    cam.startHeadless()
                    delay(1_500)
                    val file = stillFile(app, id)
                    val problem = cam.takeStill(file)
                    if (problem == null) onStill(id, file) else update(id) { it.copy(notes = (it.notes + "\nStill: $problem").trim()) }
                } catch (e: Exception) {
                    update(id) { it.copy(notes = (it.notes + "\nStill failed: ${e.message}").trim()) }
                } finally {
                    withContext(Dispatchers.IO) { cam.close() }
                }
            }
            clipProgress = null
        }
    }

    /** Records a 10-second 720p test clip (no sound). The preview must be closed first. */
    fun recordClip(context: Context, id: String) {
        if (clipProgress != null) return
        val app = context.applicationContext
        scope.launch {
            val file = File(mediaDir(app), "cam$id.mp4")
            val rec = RecordingCamera(app, id, RecordTarget(file.name, null, file), 1280, 720)
            try {
                clipProgress = "Camera $id: starting…"
                rec.start()
                for (s in 10 downTo 1) {
                    clipProgress = "Camera $id: recording, $s s left"
                    delay(1_000)
                }
                val problem = withContext(Dispatchers.IO) { rec.stop() }
                update(id) {
                    it.copy(
                        clipFile = if (problem == null) "media/${file.name}" else null,
                        notes = (it.notes + "\nClip: ${rec.frames} frames in ${"%.1f".format(java.util.Locale.ROOT, rec.elapsedSec())} s at ${rec.size}" + (problem?.let { p -> ", $p" } ?: "")).trim(),
                    )
                }
                clipProgress = null
            } catch (e: Exception) {
                runCatching { rec.stop() }
                CameraEvents.log(app, id, "clip_failed", e.message.orEmpty())
                clipProgress = null
                update(id) { it.copy(notes = (it.notes + "\nClip failed: ${e.message}").trim()) }
            }
        }
    }

    private fun update(id: String, change: (app.kite.probe.report.CameraInfo) -> app.kite.probe.report.CameraInfo) {
        val s = section ?: return
        section = s.copy(list = s.list.map { if (it.id == id) change(it) else it })
    }
}
