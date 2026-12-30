package app.kite.probe.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.RadioButton
import app.kite.probe.BuildConfig
import app.kite.probe.camera.AccessProbe
import app.kite.probe.camera.ScreenCapture
import app.kite.probe.core.AccessRoad
import app.kite.probe.core.CameraAccess
import app.kite.probe.log.AppLog
import app.kite.probe.report.CameraAccessInfo
import app.kite.probe.trip.Drive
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
        s.access?.let { a -> item { AccessCard(a) } }
        item {
            SectionTitle("Summary")
            KeyValue("Cameras Android lists", "${s.list.count { !it.physical }} (+${s.list.count { it.physical }} physical lenses)")
            KeyValue("How the cameras connect (guess)", s.connectionGuess)
            KeyValue("Can run at the same time", if (s.concurrentCameraSets.isEmpty()) "not reported" else s.concurrentCameraSets.joinToString("; ") { it.joinToString("+") })
            KeyValue("External camera support", when (s.externalCameraFeature) { true -> "yes"; false -> "no"; null -> "—" })
            Notes(s.notes)
            PermissionGate(Perms.CAMERA, "${AppBrand.name} needs the camera permission to show a preview and save one still per camera. Pictures stay on this tablet.") {
                BigButton("Take a still from every camera", enabled = r.clipProgress == null) {
                    previewId = null
                    r.stillsFromAll(context)
                }
            }
            r.clipProgress?.let { PlainText(it) }
        }
        // No key: one physical camera can sit under two logical ones, so ids repeat (D72).
        items(s.list) { cam ->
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
                cam.stillFile?.let { StillThumb(File(SessionLog.dir(context), it), cam.id) }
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
private fun StillThumb(file: File, cameraId: String) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var split by remember { mutableStateOf(true) }
    LaunchedEffect(file.path, file.lastModified()) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull()
        }
    }
    val bmp = bitmap ?: return
    val layout = CameraRunner.layouts[cameraId]
    val tiles = layout?.let { app.kite.probe.core.QuadLayout.tiles(it) }.orEmpty()
    if (layout != null && tiles.size > 1) {
        PlainText("This camera shows ${layout.layout.plain}. Tap a view's name to say which camera it is.", muted = true)
        OutlinedButton(onClick = { split = !split }) { Text(if (split) "Show as one picture" else "Split into ${tiles.size} views") }
    }
    if (layout == null || tiles.size <= 1 || !split) {
        Image(bmp.asImageBitmap(), contentDescription = "Still from this camera", modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 360.dp).padding(top = 8.dp))
        return
    }
    // One crop per view, made once per still.
    val crops = remember(bmp, layout) {
        tiles.map { t ->
            val x = (t.left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val y = (t.top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
            val cw = ((t.right - t.left) * bmp.width).toInt().coerceIn(1, bmp.width - x)
            val ch = ((t.bottom - t.top) * bmp.height).toInt().coerceIn(1, bmp.height - y)
            android.graphics.Bitmap.createBitmap(bmp, x, y, cw, ch).asImageBitmap()
        }
    }
    val names = remember(cameraId, tiles.size) { androidx.compose.runtime.mutableStateListOf(*Array(tiles.size) { app.kite.probe.camera.QuadCheck.tileName(context, cameraId, it) }) }
    crops.chunked(2).forEachIndexed { row, pair ->
        Row(Modifier.padding(top = 6.dp)) {
            pair.forEachIndexed { col, img ->
                val i = row * 2 + col
                Column(Modifier.weight(1f).padding(horizontal = 3.dp)) {
                    Image(img, contentDescription = "View ${i + 1}: ${names[i]}", modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp))
                    OutlinedButton(onClick = {
                        names[i] = app.kite.probe.camera.QuadCheck.nextTileName(context, cameraId, i)
                        CameraRunner.setLayoutNote(cameraId, "Views: " + names.mapIndexed { n, v -> "${n + 1} ${v}" }.joinToString(", "))
                        AppLog.i("camera", "$cameraId view ${i + 1} named ${names[i]}")
                    }, modifier = Modifier.fillMaxWidth()) { Text("View ${i + 1}: ${names[i]}") }
                }
            }
            if (pair.size == 1) Column(Modifier.weight(1f)) {}
        }
    }
}

/** "Can the app reach the car cameras?" with the road found and the screen capture test (D40). */
@Composable
private fun AccessCard(a: CameraAccessInfo) {
    val context = LocalContext.current
    var chosen by remember(a.cameraApps) { mutableStateOf(a.cameraApps.firstOrNull()?.packageName) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            ScreenCapture.start(context, res.resultCode, data, chosen)
            chosen?.let { AccessProbe(context).launch(it) }
        } else {
            AppLog.i("capture", "Screen capture refused by the user")
        }
    }
    val road = AccessRoad.entries.firstOrNull { it.id == a.road }
    val color = when (road) {
        AccessRoad.DIRECT, AccessRoad.HIDDEN, AccessRoad.USB -> DashColors.ok
        AccessRoad.SCREEN, AccessRoad.TRY_SCREEN -> DashColors.warn
        else -> DashColors.bad
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Can ${AppBrand.name} reach the car cameras?", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                Chip(road?.title ?: a.road, color)
            }
            Text(a.advice, fontSize = 15.sp)
            KeyValue("Cameras Android hides", a.hiddenIds.joinToString().ifEmpty { "none" })
            KeyValue(
                "Video devices",
                a.videoNodes.joinToString("\n") { n -> "${n.path} ${n.name ?: ""} " + if (n.readable) "(open)" else "(closed to apps)" }.ifEmpty { "none visible" },
            )
            KeyValue("Camera properties", if (a.systemProps.isEmpty()) "none readable" else "${a.systemProps.size} found (in the report)")

            // Field-test build only (D41): the Play build has no screen capture service.
            if (BuildConfig.FIELD_TEST) {
                SectionTitle("Screen capture test")
                PlainText(
                    "For a car unit whose cameras only the maker's 360 app can see. ${AppBrand.name} records the screen for ${ScreenCapture.SECONDS} s while that app shows the cameras, then keeps one frame. Parked car only. Android asks first.",
                    muted = true,
                )
                if (a.cameraApps.isEmpty()) {
                    PlainText("No camera app found in the app list. After you tap Start, open the 360 view with its own button.", muted = true)
                } else {
                    Text("App to open:", fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    a.cameraApps.forEach { app ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = chosen == app.packageName, onClick = { chosen = app.packageName })
                            Text("${app.label} · ${app.packageName}", fontSize = 14.sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen == null, onClick = { chosen = null })
                        Text("None: I will open it myself", fontSize = 14.sp)
                    }
                }
                BigButton(if (ScreenCapture.running) "Testing…" else "Start the screen capture test", enabled = !ScreenCapture.running && !Drive.isMoving()) {
                    launcher.launchSafely(context, ScreenCapture.intent(context), "screen capture")
                }
                ScreenCapture.status?.let { PlainText(it) }
                a.screenCapture?.let { r ->
                    KeyValue("Captured", "${r.width} × ${r.height}, ${r.frames} frames in ${CameraAccess.fmt(r.seconds)} s")
                    KeyValue("Frames a second", CameraAccess.fmt(r.fps))
                    KeyValue("Picture brightness", CameraAccess.fmt(r.meanLuma) + " of 255")
                    r.problem?.let { KeyValue("Problem", it) }
                    r.stillFile?.let { name ->
                        val file = File(SessionLog.dir(context), name)
                        var bmp by remember(name) { mutableStateOf<ImageBitmap?>(null) }
                        LaunchedEffect(name) {
                            bmp = withContext(Dispatchers.IO) {
                                runCatching { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap() }.getOrNull()
                            }
                        }
                        bmp?.let { Image(it, contentDescription = "Captured frame", modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) }
                    }
                }
            }
        }
    }
}
