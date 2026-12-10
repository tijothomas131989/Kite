package app.kite.probe.ui

import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.kite.probe.camera.CameraRunner
import app.kite.probe.camera.PreviewCamera
import app.kite.probe.camera.UsbProbe
import app.kite.probe.log.SessionLog
import app.kite.probe.report.CameraInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun CamerasScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = CameraRunner
    LaunchedEffect(Unit) { if (r.section == null) r.refresh(context) }
    val s = r.section
    var previewId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Page(title = "Cameras", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) { StatusChip(s?.status, r.running) }
            BigButton("Read again (also USB)", enabled = !r.running) { r.refresh(context) }
        }
        if (s == null) return@Page
        item {
            SectionTitle("Summary")
            KeyValue("Cameras Android lists", "${s.list.count { !it.physical }} (+${s.list.count { it.physical }} physical lenses)")
            KeyValue("How the cameras connect (guess)", s.connectionGuess)
            KeyValue("Can run at the same time", if (s.concurrentCameraSets.isEmpty()) "not reported" else s.concurrentCameraSets.joinToString("; ") { it.joinToString("+") })
            KeyValue("External camera support", when (s.externalCameraFeature) { true -> "yes"; false -> "no"; null -> "—" })
            Notes(s.notes)
            PermissionGate(Perms.CAMERA, "Kite needs the camera permission to show a preview and save one still per camera. Pictures stay on this tablet.") {
                BigButton("Take a still from every camera", enabled = r.clipProgress == null) {
                    previewId = null
                    r.stillsFromAll(context)
                }
            }
            r.clipProgress?.let { PlainText(it) }
        }
        items(s.list, key = { it.id + if (it.physical) "p" else "" }) { cam ->
            CameraCard(
                cam = cam,
                previewing = previewId == cam.id,
                onPreview = { previewId = if (previewId == cam.id) null else cam.id },
                onClip = {
                    previewId = null
                    scope.launch {
                        delay(600) // let the preview close the camera first
                        r.recordClip(context, cam.id)
                    }
                },
            )
        }
        item {
            SectionTitle("USB devices (${s.usbDevices.size})")
            if (s.usbDevices.isEmpty()) PlainText("Nothing plugged into USB.", muted = true)
            s.usbDevices.forEach { d ->
                KeyValue(
                    String.format(Locale.ROOT, "%04x:%04x", d.vendorId, d.productId),
                    listOfNotNull(d.manufacturer, d.product).joinToString(" ").ifEmpty { d.name } +
                        "\n" + d.classes.joinToString(", ") +
                        (if (d.videoFormats.isNotEmpty()) "\n" + d.videoFormats.take(12).joinToString("\n") else "") +
                        (if (d.descriptorHex == null) "\n(descriptors: tap below)" else ""),
                )
            }
            if (s.usbDevices.any { it.descriptorHex == null }) {
                OutlinedButton(onClick = { UsbProbe(context).requestAccess() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Allow reading USB details (then tap Read again)")
                }
            }
        }
    }
}

@Composable
private fun CameraCard(cam: CameraInfo, previewing: Boolean, onPreview: () -> Unit, onClip: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "Camera ${cam.id} · ${cam.facing}" + (cam.hardwareLevel?.let { " · $it" } ?: "") + if (cam.physical) " · physical lens" else "",
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            )
            val l = cam.lens
            KeyValue("Sensor", cam.sensor.physicalMm?.let { String.format(Locale.ROOT, "%.2f × %.2f mm", it[0], it[1]) } ?: "—")
            KeyValue("Pixels", cam.sensor.activeArray?.let { "${it[0]} × ${it[1]} (${String.format(Locale.ROOT, "%.1f", it[0] * it[1] / 1e6)} MP)" } ?: "—")
            KeyValue("Focal length", if (l.focalLengthsMm.isEmpty()) "—" else l.focalLengthsMm.joinToString { String.format(Locale.ROOT, "%.2f mm", it) })
            KeyValue("Field of view", l.fovDegrees?.let { String.format(Locale.ROOT, "%.0f° wide, %.0f° tall, %.0f° diagonal", it, l.fovVerticalDegrees ?: 0.0, l.fovDiagonalDegrees ?: 0.0) } ?: "—")
            KeyValue("Aperture", if (l.apertures.isEmpty()) "—" else l.apertures.joinToString { "f/$it" })
            KeyValue("Focus", when (l.minFocusDistance) { null -> "—"; 0f -> "fixed focus"; else -> String.format(Locale.ROOT, "autofocus, nearest %.0f cm", 100 / (l.minFocusDistance ?: 1f)) })
            KeyValue("Factory calibration", listOf("lens" to (l.intrinsic != null), "distortion" to (l.distortion != null), "position" to (l.pose != null)).joinToString { "${it.first} ${if (it.second) "yes" else "no"}" })
            KeyValue("Sensor turned", cam.sensor.orientation?.let { "$it°" } ?: "—")
            val best = cam.streams.groupBy { it.format }.mapValues { (_, v) -> v.first() }
            KeyValue("Streams", "${cam.streams.size} in ${best.size} formats\n" + best.values.take(6).joinToString("\n") { "${it.format} up to ${it.width}×${it.height}" + (it.maxFps?.let { f -> String.format(Locale.ROOT, " @%.0f", f) } ?: "") })
            cam.streams.firstOrNull()?.fpsRanges?.takeIf { it.isNotEmpty() }?.let { KeyValue("Frame rates", it.joinToString()) }
            if (cam.capabilities.isNotEmpty()) KeyValue("Capabilities", cam.capabilities.joinToString(", ") { it.lowercase().replace('_', ' ') })
            Notes(cam.notes)
            if (!cam.physical && Perms.granted(context, Perms.CAMERA)) {
                Row {
                    OutlinedButton(onClick = onPreview, modifier = Modifier.weight(1f).padding(end = 4.dp)) { Text(if (previewing) "Hide preview" else "Preview") }
                    OutlinedButton(onClick = onClip, enabled = CameraRunner.clipProgress == null, modifier = Modifier.weight(1f).padding(start = 4.dp)) { Text("Record 10 s clip") }
                }
                if (previewing) LivePreview(cam.id)
                cam.clipFile?.let { PlainText("Clip saved: $it", muted = true) }
                cam.stillFile?.let { StillThumb(File(SessionLog.dir(context), it)) }
            }
        }
    }
}

/** A live Camera2 preview in a TextureView, turned to match the screen. */
@Composable
private fun LivePreview(id: String) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val cam = remember(id) { PreviewCamera(context.applicationContext, id) }
    val size = remember(id) { runCatching { cam.choosePreviewSize() }.getOrNull() }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    DisposableEffect(id) { onDispose { cam.close() } }
    if (size == null) {
        PlainText("This camera offers no preview size.")
        return
    }
    val rotation = view.display?.rotation ?: 0
    val rotDeg = rotation * 90
    val natural = if (cam.sensorOrientation % 180 != 0) size.height to size.width else size.width to size.height
    val shown = if (rotDeg % 180 != 0) natural.second to natural.first else natural
    val ratio = shown.first.toFloat() / shown.second

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            setTransform(transform(w.toFloat(), h.toFloat(), rotDeg))
                            scope.launch {
                                try {
                                    cam.start(st)
                                } catch (e: Exception) {
                                    error = e.message ?: e.javaClass.simpleName
                                }
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            setTransform(transform(w.toFloat(), h.toFloat(), rotDeg))
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().aspectRatio(ratio).padding(vertical = 8.dp),
        )
        error?.let { PlainText("Preview failed: $it") }
        PlainText("Preview ${size.width}×${size.height}. If it looks turned, the still is what counts.", muted = true)
        BigButton("Take still") {
            scope.launch {
                val file = CameraRunner.stillFile(context, id)
                val problem = cam.takeStill(file)
                if (problem == null) CameraRunner.onStill(id, file)
                message = problem?.let { "Still failed: $it" } ?: "Saved ${file.name}"
            }
        }
        message?.let { PlainText(it) }
    }
}

/**
 * The SurfaceTexture already turns the picture upright for the device's
 * natural orientation; this turns it for the current screen rotation and
 * keeps the proportions (the view's aspect ratio is chosen to match).
 */
private fun transform(w: Float, h: Float, rotDeg: Int): Matrix {
    val m = Matrix()
    val cx = w / 2
    val cy = h / 2
    when (rotDeg) {
        90, 270 -> {
            m.postScale(h / w, w / h, cx, cy)
            m.postRotate(-rotDeg.toFloat(), cx, cy)
        }
        180 -> m.postRotate(180f, cx, cy)
    }
    return m
}

@Composable
private fun StillThumb(file: File) {
    val bitmap by produceState<ImageBitmap?>(null, file.path, file.lastModified()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap()
            }.getOrNull()
        }
    }
    bitmap?.let {
        Image(it, contentDescription = "Still from this camera", modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 360.dp).padding(top = 8.dp))
    }
}
