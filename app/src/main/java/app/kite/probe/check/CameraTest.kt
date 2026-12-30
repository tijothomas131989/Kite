package app.kite.probe.check

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaRecorder
import android.util.Size
import app.kite.probe.camera.CameraRunner
import app.kite.probe.camera.PreviewCamera
import app.kite.probe.camera.QuadCheck
import app.kite.probe.camera.RecordTarget
import app.kite.probe.camera.RecordingCamera
import app.kite.probe.core.QuadLayout
import app.kite.probe.drive.CameraHub
import app.kite.probe.drive.DriveSettings
import kotlinx.coroutines.delay
import java.io.File

/**
 * Question 4, and finding the 4-view camera: a still from every camera, the
 * sizes it can record, a short clip of the 4-view one at several sizes (so we
 * can see which size holds the whole picture), and recording all together.
 */
object CameraTest {
    private const val CLIP_MS = 5_000L

    suspend fun run(context: Context, progress: (String) -> Unit) = CameraHub.borrow { test(context, progress) }

    private suspend fun test(context: Context, progress: (String) -> Unit) {
        DriveSettings.load(context)
        val cm = context.getSystemService(CameraManager::class.java)
        val ids = cm.cameraIdList.toList()
        val lines = ArrayList<String>()
        if (ids.isEmpty()) lines += "Android lists no camera."
        var quad: String? = null
        for (id in ids) {
            progress("Camera $id: taking a picture…")
            val file = CameraRunner.stillFile(context, "check$id")
            val cam = PreviewCamera(context, id)
            val problem = try {
                cam.startHeadless()
                delay(1_500)
                cam.takeStill(file)
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            } finally {
                cam.close()
            }
            val layout = if (problem == null) runCatching { QuadCheck.check(file) }.getOrNull() else null
            if (layout?.layout == QuadLayout.Layout.QUAD && quad == null) quad = id
            lines += "Camera $id (${facing(cm, id)}): ${problem ?: "picture taken, ${layout?.layout?.plain ?: "layout not read"}"}"
            lines += "  records: ${recordSizes(cm, id).joinToString { "${it.width}x${it.height}" }.ifEmpty { "no video sizes" }}"
        }
        // The quad still may be too dark or too alike to read: keep an earlier find, else the plan's camera 2.
        val kept = DriveSettings.cameraId?.takeIf { it in ids }
        val chosen = quad ?: kept ?: "2".takeIf { it in ids } ?: ids.firstOrNull()
        if (chosen != null) {
            DriveSettings.updateCamera(chosen, quad != null || (chosen == kept && DriveSettings.cameraIsQuad))
            lines += "4-view camera: $chosen" + if (quad == null) " (not recognised from the picture: check the stills)" else ""
            for (s in recordSizes(cm, chosen).take(4)) {
                progress("Camera $chosen: 5 s at ${s.width}x${s.height}…")
                lines += "  clip ${s.width}x${s.height}: " + together(context, listOf(chosen), s, "clip-${s.width}x${s.height}", keep = true).joinToString()
            }
        }
        if (ids.size > 1 && chosen != null) {
            val others = ids.filter { it != chosen }
            for (other in others) {
                progress("Cameras $chosen and $other together…")
                lines += "Together $chosen + $other: " + together(context, listOf(chosen, other), null, "pair$other", keep = false).joinToString()
            }
            if (others.size > 1) {
                progress("All cameras together…")
                lines += "All together: " + together(context, listOf(chosen) + others, null, "all", keep = false).joinToString()
            }
        }
        CarCheck.answer(context, "cameras", lines.joinToString("\n"))
    }

    private fun facing(cm: CameraManager, id: String): String =
        when (runCatching { cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull()) {
            CameraCharacteristics.LENS_FACING_FRONT -> "front"
            CameraCharacteristics.LENS_FACING_BACK -> "back"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "external"
            else -> "unknown side"
        }

    /** Video sizes a camera offers, largest first, up to 1920 wide or tall. */
    fun recordSizes(cm: CameraManager, id: String): List<Size> = runCatching {
        cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(MediaRecorder::class.java).orEmpty()
            .filter { maxOf(it.width, it.height) <= 1920 && minOf(it.width, it.height) >= 480 }
            .sortedByDescending { it.width.toLong() * it.height }
    }.getOrDefault(emptyList())

    /** Records [ids] at once for a few seconds; one short result per camera. */
    private suspend fun together(context: Context, ids: List<String>, size: Size?, tag: String, keep: Boolean): List<String> {
        val cameras = ArrayList<Pair<String, RecordingCamera>>()
        val files = ArrayList<File>()
        val out = ArrayList<String>()
        val refused = HashSet<String>()
        try {
            for (id in ids) {
                val file = File(CameraRunner.mediaDir(context), "$tag-cam$id.mp4")
                val rec = RecordingCamera(context, id, RecordTarget(file.name, null, file), size?.width ?: 1280, size?.height ?: 720)
                cameras += id to rec
                files += file
                try {
                    rec.start()
                } catch (e: Exception) {
                    refused += id
                    out += "camera $id refused (${e.message})"
                }
            }
            delay(CLIP_MS)
        } finally {
            for ((id, rec) in cameras) {
                if (id in refused) {
                    rec.stop()
                    continue
                }
                val problem = rec.stop()
                out += "camera $id ${rec.size?.width}x${rec.size?.height}: ${rec.frames} frames in ${CLIP_MS / 1000} s" + (problem?.let { " ($it)" } ?: "")
            }
            if (!keep) files.forEach { it.delete() }
        }
        return out
    }
}
