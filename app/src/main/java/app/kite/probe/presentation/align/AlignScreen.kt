package app.kite.probe.presentation.align

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.usecase.Bowl
import app.kite.probe.domain.usecase.DotState
import app.kite.probe.domain.usecase.OrbitView
import app.kite.probe.domain.usecase.Outlines
import app.kite.probe.domain.usecase.Point3
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.PinWarp
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.AlignRenderer
import app.kite.probe.ui.AlignShot
import app.kite.probe.ui.DashColors
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.alignFrame
import app.kite.probe.ui.c
import app.kite.probe.ui.launchSafely
import app.kite.probe.ui.safeShare
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

private val CAMERA_NAMES = listOf("Front", "Rear", "Left", "Right")
/** One colour for each camera's dots and outline: far apart from each other and from road grey. */
private val CAMERA_COLORS = listOf(Color(0xFFFFD740), Color(0xFFFF5252), Color(0xFF40C4FF), Color(0xFF69F0AE))
/** Handle names, the dots as seen from above with the front up. */
private val HANDLE_NAMES = listOf("far left dot", "far right dot", "near right dot", "near left dot", "far side", "right side", "near side", "left side")
/** Outline handle names, the corners and side middles of the camera's own picture. */
private val OUTLINE_NAMES = listOf("top left", "top", "top right", "right", "bottom right", "bottom", "bottom left", "left")
/** The top view is drawn at most this wide, and scaled up: kind to budget GPUs. */
private const val DRAW_MAX_W = 1100
/** The close-up's picture, pixels square. */
private const val CLOSE_PX = 360
/** How often a moment's frame is tried before the editor says it cannot be read. */
private const val FRAME_TRIES = 3
/** A finger this near a dot takes it. */
private val GRAB = 28.dp
/** Half metre pieces a join is drawn in from each corner of our car. */
private const val JOIN_PIECES = 16
/** The 3D view's road grid reaches this far round the car, metres. */
private const val GRID_M = 7
/** Pieces a side of a camera's picture is drawn in on the 3D bowl. */
private const val SIDE_PIECES = 8

/** Two bitmaps drawn into in turn, so the one on screen is not written over. */
internal class Pictures {
    private val maps = arrayOfNulls<Bitmap>(2)
    private var at = 0
    var shown: ImageBitmap? by mutableStateOf(null)
        private set

    fun next(w: Int, h: Int): Bitmap {
        at = 1 - at
        val b = maps[at]
        if (b != null && b.width == w && b.height == h) return b
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { maps[at] = it }
    }

    fun show(b: Bitmap) {
        shown = b.asImageBitmap()
    }
}

/** Which of the editor's two views is on the screen. */
private enum class Panes { BOTH, EDIT, RESULT }

/** A small chip lying on a picture: four fit across one of two views side by side. */
@Composable
internal fun PaneChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Text(
        label,
        fontSize = 12.sp,
        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else Color.White,
        modifier = Modifier.padding(vertical = 3.dp).clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Black.copy(alpha = 0.55f))
            .border(1.dp, Color.White.copy(alpha = 0.4f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/**
 * The manual camera alignment (docs/MANUAL-ALIGN.md, D168): one video moment on the road from
 * above or on the 3D bowl seen from any side (D171), with four dots on each camera's picture, and
 * any added inside it (D175), to drag or nudge until the pictures fit. Beside it the result
 * plays, with no dots (D185). Each dot can be saved by itself (D184).
 * [startMs] is where the video stood. While the car [moving], nothing plays. [onClose] with true
 * when something was saved.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlignScreen(uri: Uri, startMs: Long, durationMs: Long, carMask: ByteArray?, moving: Boolean, onClose: (Boolean) -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val vm: AlignViewModel = viewModel { AlignViewModel(container.alignment) }
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.open() }

    val renderer = remember { AlignRenderer() }
    DisposableEffect(renderer) { onDispose { renderer.close() } }
    var atMs by rememberSaveable { mutableLongStateOf(startMs) }
    var frames by remember { mutableIntStateOf(0) }
    var frameFailed by remember { mutableStateOf(false) }
    val mask = remember(carMask) { carMask ?: ByteArray(640 * 360).also { QuadRig.maskBody(it, 640, 360) } }
    // The moment's frame, once the slider rests.
    LaunchedEffect(atMs, mask) {
        delay(120)
        frameFailed = false
        // A device whose video decoders are all busy for a moment is asked again.
        var frame = alignFrame(context, uri, atMs)
        var tries = 1
        while (frame == null && tries < FRAME_TRIES) {
            delay(1000L * tries++)
            frame = alignFrame(context, uri, atMs)
        }
        frameFailed = frame == null
        if (frame != null) {
            renderer.setFrame(frame, mask)
            frames++
        }
    }

    var canvas by remember { mutableStateOf(IntSize.Zero) }
    // The top view fits the whole car at first, and keeps showing as much when its pane changes size.
    var fitted by remember { mutableIntStateOf(0) }
    LaunchedEffect(canvas, state.view == null) {
        val side = minOf(canvas.width, canvas.height)
        if (side <= 0) return@LaunchedEffect
        val v = vm.state.value.view
        if (v == null) vm.view(TopView.fitting(canvas.width.toFloat(), canvas.height.toFloat()))
        else if (fitted > 0 && fitted != side) vm.view(v.copy(mpp = (v.mpp * fitted / side).coerceIn(TopView.MIN_MPP, TopView.MAX_MPP)))
        fitted = side
    }
    var panes by rememberSaveable { mutableStateOf(Panes.BOTH) }
    val result = remember { ResultState(atMs) }
    // A paused result shows the moment being edited.
    LaunchedEffect(atMs) { if (!result.playing && result.positionMs != atMs) result.seek(atMs) }
    // Rule 4: nothing plays for a moving car.
    SideEffect { if (moving && result.playing) result.playing = false }
    val top = remember { Pictures() }
    val close = remember { Pictures() }
    var failure by remember { mutableStateOf<String?>(null) }
    val now by rememberUpdatedState(state)
    // Draw what changed; while one drawing runs, only the latest of the waiting ones is kept.
    LaunchedEffect(renderer) {
        snapshotFlow { listOf(now.draft, now.view, now.mode, now.orbit, now.cameraBits, now.camera, now.anchor, now.step, now.overlap, canvas, frames) }
            .conflate()
            .collect {
                val s = now
                val view = s.view ?: return@collect
                if (frames == 0 || canvas.width <= 0 || canvas.height <= 0) return@collect
                val rig = s.rig
                val scale = minOf(1f, DRAW_MAX_W.toFloat() / canvas.width)
                val w = (canvas.width * scale).toInt().coerceAtLeast(16)
                val h = (canvas.height * scale).toInt().coerceAtLeast(16)
                val big = top.next(w, h)
                val lens = if (s.mode == AlignMode.BOWL) s.orbit.pinhole(w.toFloat(), h.toFloat()) else null
                val shot = AlignShot(rig, s.cameraBits, s.camera, view = view.copy(mpp = view.mpp / scale), lens = lens, overlap = s.overlap)
                if (renderer.draw(shot, big)) top.show(big)
                // The close-up: this camera over the ones it shares that ground with.
                val pair = ManualAlign.NEIGHBOURS[s.camera].fold(1 shl s.camera) { bits, j -> bits or (1 shl j) }
                val small = close.next(CLOSE_PX, CLOSE_PX)
                val middle = Bowl.shown(s.camera, s.anchor)
                val zoom = TopView(middle.x, middle.y, s.step.closeSpan / CLOSE_PX)
                // In 3D the close-up is a narrow look from the same place at the dot.
                val near = lens?.closeUp(middle, s.step.closeSpan)
                if (renderer.draw(AlignShot(rig, pair, s.camera, view = zoom, lens = near, overlap = true), small)) close.show(small)
                failure = renderer.failure
            }
    }

    var asking by remember { mutableStateOf(false) }
    fun leave() {
        val wrote = vm.state.value.wrote
        vm.close()
        onClose(wrote)
    }
    val back = { if (now.unsaved) asking = true else leave() }
    BackHandler { back() }

    val screen = LocalConfiguration.current
    val landscape = screen.screenWidthDp > screen.screenHeightDp
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Adjust cameras", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    if (landscape) {
                        PictureChips(state, vm)
                        Box(Modifier.width(16.dp))
                    }
                    val all = !state.unsaved && state.saved.on
                    Button(onClick = vm::save, enabled = !all, modifier = Modifier.padding(end = 8.dp)) {
                        Text(if (all) "All saved ✓" else "Save all")
                    }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val wide = landscape
            val below = maxHeight * 0.48f
            val picture: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier) {
                    Box(
                        Modifier.fillMaxWidth().weight(1f).clipToBounds().background(Color(0xFF12141A)).onSizeChanged { canvas = it },
                    ) {
                        top.shown?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
                        Dots(state, vm, Modifier.fillMaxSize())
                        val note = when {
                            failure != null -> "This device cannot draw the editor: $failure"
                            frameFailed -> "This moment of the video could not be read. Move the slider."
                            frames == 0 -> "Reading the video…"
                            else -> null
                        }
                        note?.let { Text(it, color = Color.White, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center).padding(12.dp)) }
                        val hint = state.problem?.let { problemText(it, state) } ?: when {
                            state.adding -> "Tap the spot where the ${CAMERA_NAMES[state.camera].lowercase(Locale.ROOT)} camera looks wrong."
                            state.restored -> "Dots from last time, not saved yet, are back."
                            else -> paintedBy(state)
                        }
                        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 6.dp)) {
                            hint?.let {
                                Text(
                                    it,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                            PaneChip(if (state.adding) "Cancel" else "＋ Add dot", state.adding) { vm.adding(!state.adding) }
                        }
                        FlowRow(Modifier.align(Alignment.TopStart).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            PaneChip("Top view", state.mode == AlignMode.TOP) { vm.mode(AlignMode.TOP) }
                            PaneChip("3D bowl", state.mode == AlignMode.BOWL) { vm.mode(AlignMode.BOWL) }
                            PaneChip("Fit", false) {
                                if (state.mode == AlignMode.BOWL) vm.orbit(OrbitView())
                                else if (canvas.width > 0) vm.view(TopView.fitting(canvas.width.toFloat(), canvas.height.toFloat()))
                            }
                            PaneChip(if (panes == Panes.EDIT) "Both" else "Bigger", false) { panes = if (panes == Panes.EDIT) Panes.BOTH else Panes.EDIT }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                        Text("Edit ${clock(atMs)}", fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
                        Slider(
                            value = if (durationMs > 0) (atMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                            onValueChange = { atMs = (it * durationMs).toLong() },
                            enabled = durationMs > 0,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            val views: @Composable (Modifier) -> Unit = { modifier ->
                BoxWithConstraints(modifier) {
                    // Side by side where there is more width than height, else one over the other.
                    val beside = maxWidth >= maxHeight
                    val one: @Composable (Panes, Modifier) -> Unit = { pane, of ->
                        if (pane == Panes.EDIT) picture(of)
                        else ResultPane(
                            uri, mask, durationMs, state.draft, state.unsavedDots, result,
                            // The editor's own frame first: two decoders starting at once can fail.
                            ready = frames > 0 || frameFailed,
                            big = panes == Panes.RESULT,
                            onBig = { panes = if (panes == Panes.RESULT) Panes.BOTH else Panes.RESULT },
                            onEditHere = { atMs = it },
                            modifier = of,
                        )
                    }
                    val shown = if (panes == Panes.BOTH) listOf(Panes.EDIT, Panes.RESULT) else listOf(panes)
                    if (beside) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (pane in shown) key(pane) { one(pane, Modifier.weight(1f).fillMaxHeight()) }
                        }
                    } else {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (pane in shown) key(pane) { one(pane, Modifier.fillMaxWidth().weight(1f)) }
                        }
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    views(Modifier.weight(1f).fillMaxHeight())
                    Panel(state, vm, close.shown, pictureChips = false, Modifier.width(372.dp).verticalScroll(rememberScrollState()))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    views(Modifier.fillMaxWidth().weight(1f))
                    Panel(state, vm, close.shown, pictureChips = true, Modifier.fillMaxWidth().height(below).verticalScroll(rememberScrollState()))
                }
            }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Leave without saving?") },
            text = { Text("Dots you have not saved go back to what was saved last.") },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    leave()
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Stay") } },
        )
    }
    if (state.needsCamera) {
        val camera = CAMERA_NAMES[state.camera].lowercase(Locale.ROOT)
        AlertDialog(
            onDismissRequest = vm::keepCamera,
            title = { Text("Save the whole $camera camera?") },
            text = { Text("This dot does not fit with what is saved for the $camera camera. Save it together with that camera's other dots?") },
            confirmButton = { TextButton(onClick = vm::saveCamera) { Text("Save camera") } },
            dismissButton = { TextButton(onClick = vm::keepCamera) { Text("Not now") } },
        )
    }
}

private val AlignPin.place get() = Point3(x, y, z)

/** What keeps a move or a new dot from being taken, for the person. */
private fun problemText(problem: ManualAlign.DotProblem, state: AlignUiState): String {
    val camera = CAMERA_NAMES[state.camera].lowercase(Locale.ROOT)
    return when (problem) {
        ManualAlign.DotProblem.FOLD -> "That would fold the picture. Move the dots near it first."
        ManualAlign.DotProblem.UNSEEN ->
            if (state.draft.picture == AlignPicture.FISHEYE) "In Fisheye view a camera reaches only below its own height. Corrected view goes higher."
            else "The $camera camera cannot reach that spot."
        ManualAlign.DotProblem.CLOSE -> "Too near another dot of this camera."
        ManualAlign.DotProblem.FULL -> "A camera takes ${PinWarp.MAX_PINS} dots besides its road box."
    }
}

/**
 * Said when the 3D view paints the selected dot's spot with another camera than the selected one,
 * so moving this camera's dots would not change it there; else null.
 */
private fun paintedBy(state: AlignUiState): String? {
    val at = state.shown
    val other = Bowl.painter(at.x, at.y)
    if (other == state.camera || !ManualAlign.lookup(state.rig, other, at.x, at.y, at.z, FloatArray(2))) return null
    return "Here the 3D view shows the ${CAMERA_NAMES[other].lowercase(Locale.ROOT)} camera. Use its dots for this spot."
}

/** An outline dot: the camera's ring round white; filled with its colour once moved. */
private fun DrawScope.drawOutlineDot(at: Offset, color: Color, moved: Boolean) {
    drawCircle(Color.Black.copy(alpha = 0.6f), radius = 9.dp.toPx(), center = at)
    drawCircle(Color.White, radius = 7.5.dp.toPx(), center = at)
    drawCircle(color, radius = 6.dp.toPx(), center = at, style = if (moved) Fill else Stroke(3.dp.toPx()))
}

/** An added dot: the camera's ring round white with its number; another camera's is a small one. */
private fun DrawScope.drawPin(at: Offset, color: Color, number: Int?, text: TextMeasurer) {
    if (number == null) {
        drawCircle(Color.Black.copy(alpha = 0.5f), radius = 5.dp.toPx(), center = at)
        drawCircle(color.copy(alpha = 0.7f), radius = 3.5.dp.toPx(), center = at)
        return
    }
    drawCircle(Color.Black.copy(alpha = 0.6f), radius = 10.dp.toPx(), center = at)
    drawCircle(color, radius = 9.dp.toPx(), center = at)
    drawCircle(Color.White, radius = 6.5.dp.toPx(), center = at)
    val label = text.measure("$number", TextStyle(color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Bold))
    drawText(label, topLeft = Offset(at.x - label.size.width / 2f, at.y - label.size.height / 2f))
}

/** How the surface lies on the screen: seen from above, or from any side. */
private class Scene(state: AlignUiState, private val w: Float, private val h: Float) {
    private val view = state.view.takeIf { state.mode == AlignMode.TOP }
    private val lens = if (state.mode == AlignMode.BOWL) state.orbit.pinhole(w, h) else null

    /** Where [p] shows; null when it is not on the screen's side of the viewer. */
    fun at(p: Point3): Offset? =
        if (lens != null) lens.project(p, w, h)?.let { Offset(it.x, it.y) }
        else view?.let { Offset(it.screenX(p.x, w), it.screenY(p.y, h)) }

    /** The point of the surface under screen position [o]; null when there is none. */
    fun surface(o: Offset): Point3? =
        if (lens != null) Bowl.hit(lens.eye, lens.ray(o.x, o.y, w, h))
        else view?.let {
            val x = it.roadX(o.x, w)
            val y = it.roadY(o.y, h)
            Point3(x, y, Bowl.height(x, y))
        }
}

/** A dot or side under a finger, and from the finger to where it is drawn. */
private class Hit(val camera: Int, val handle: Int, val offset: Offset)

private fun hitTest(state: AlignUiState, scene: Scene, at: Offset, grab: Float): Hit? {
    val cameras = listOf(state.camera) + if (state.show == AlignShow.ALL) (0 until ManualAlign.CAMERAS).filter { it != state.camera } else emptyList()
    var best: Hit? = null
    var bestD = grab
    fun offer(camera: Int, handle: Int, place: Point3?, later: Float) {
        val p = place?.let(scene::at) ?: return
        val d = hypot(p.x - at.x, p.y - at.y) + later
        if (d < bestD) { bestD = d; best = Hit(camera, handle, Offset(p.x - at.x, p.y - at.y)) }
    }
    for (i in cameras) {
        val quad = state.draft.quads[i]
        val selected = i == state.camera
        // Other cameras' road box corners only; sides and other cameras' dots give way.
        for (k in 0 until if (selected) ManualAlign.HANDLES else ManualAlign.CORNERS) {
            offer(i, k, Bowl.shownAt(i, ManualAlign.handle(quad, k)), (if (k >= ManualAlign.CORNERS) grab * 0.2f else 0f) + (if (selected) 0f else grab * 0.1f))
        }
        // Outline and added dots are taken on their own camera only, so none moves by a slip.
        if (!selected) continue
        for (k in 0 until Outlines.HANDLES) offer(i, ManualAlign.OUTLINE + k, state.outlinePlace(i, k), grab * 0.05f)
        state.added.forEach { n -> offer(i, ManualAlign.HANDLES + n, Bowl.shown(i, state.pins[n].place), 0f) }
    }
    return best
}

/**
 * The outlines, road boxes, dots, joins and our car over the picture, the same seen from above or
 * from any side. A finger on a dot drags it along the surface; on the empty picture it moves the
 * view from above, or turns the 3D view round the car and up or down; two fingers zoom and move.
 */
@Composable
private fun Dots(state: AlignUiState, vm: AlignViewModel, modifier: Modifier) {
    val text = rememberTextMeasurer()
    // Each camera's outline where the draft's placing puts it.
    val edges = remember(state.draft) {
        (0 until ManualAlign.CAMERAS).map { i ->
            Outlines.of(i, state.draft.picture).edge.map { ManualAlign.placeOf(state.rig, i, it.u, it.v) }
        }
    }
    Canvas(
        modifier.semantics {
            contentDescription =
                if (state.mode == AlignMode.TOP) "Road from above. Drag a dot or a side square; drag the road to move; two fingers zoom."
                else "The 3D bowl. Drag a dot or a side square; drag elsewhere to turn the view; two fingers zoom."
        }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val start = vm.state.value
                // Waiting for a new dot, a tap puts it where the finger is, also over another dot.
                val adding = start.adding
                val hit = if (adding) null else hitTest(start, Scene(start, w, h), down.position, GRAB.toPx())
                if (hit != null) vm.select(hit.camera, hit.handle)
                var dragging = false
                var fingers = 1
                var total = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    // The latest state, not the last drawn one: the move below is measured from it.
                    val s = vm.state.value
                    val view = s.view ?: continue
                    if (pressed.size >= 2) {
                        fingers = 2
                        val pan = event.calculatePan()
                        if (s.mode == AlignMode.TOP) {
                            val centre = event.calculateCentroid()
                            vm.view(view.zoomed(event.calculateZoom(), centre.x, centre.y, w, h).panned(pan.x, pan.y))
                        } else {
                            vm.orbit(s.orbit.zoomed(event.calculateZoom()).panned(pan.x, pan.y, h))
                        }
                    } else if (fingers == 1) {
                        var by = pressed[0].positionChange()
                        total += by
                        // A tap selects without moving anything.
                        if (!dragging) {
                            if (total.getDistance() < viewConfiguration.touchSlop) continue
                            dragging = true
                            by = total
                        }
                        when {
                            // Where the dot is now on the screen is where the finger took it, moved along.
                            hit != null -> Scene(s, w, h).surface(pressed[0].position + hit.offset)?.let(vm::drag)
                            s.mode == AlignMode.TOP -> vm.view(view.panned(by.x, by.y))
                            else -> vm.orbit(s.orbit.turned(by.x, by.y, w, h))
                        }
                    }
                    event.changes.forEach { it.consume() }
                }
                if (dragging && hit != null) vm.settle()
                if (adding && !dragging && fingers == 1) {
                    Scene(vm.state.value, w, h).surface(down.position)?.let(vm::addPin)
                }
            }
        },
    ) {
        val scene = Scene(state, size.width, size.height)
        fun line(a: Point3?, b: Point3?, color: Color, width: Float, effect: PathEffect? = null) {
            val p = a?.let(scene::at) ?: return
            val q = b?.let(scene::at) ?: return
            drawLine(color, p, q, strokeWidth = width, pathEffect = effect)
        }
        // A metre grid on the flat road.
        val grid = Color.White.copy(alpha = 0.14f)
        for (i in -GRID_M..GRID_M) {
            for (j in -GRID_M until GRID_M) {
                val a = i.toFloat(); val b = j.toFloat()
                if (Bowl.height(a, b) <= 0f && Bowl.height(a, b + 1f) <= 0f) line(Point3(a, b, 0f), Point3(a, b + 1f, 0f), grid, 1f)
                if (Bowl.height(b, a) <= 0f && Bowl.height(b + 1f, a) <= 0f) line(Point3(b, a, 0f), Point3(b + 1f, a, 0f), grid, 1f)
            }
        }
        // The joins: each side of one the 3D view shows another camera.
        val join = Color.White.copy(alpha = 0.55f)
        val dashes = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
        for (sx in floatArrayOf(-1f, 1f)) {
            for (sy in floatArrayOf(-1f, 1f)) {
                fun at(t: Float): Point3 {
                    val x = sx * (QuadRig.BODY_X + sin(Bowl.SEAM) * t)
                    val y = sy * (QuadRig.BODY_Y + cos(Bowl.SEAM) * t)
                    return Point3(x, y, Bowl.height(x, y))
                }
                for (n in 0 until JOIN_PIECES) line(at(n * 0.5f), at((n + 1) * 0.5f), join, 1.5.dp.toPx(), dashes)
            }
        }
        // Our car, as a box with its front marked.
        val body = Color.White.copy(alpha = 0.85f)
        val xs = floatArrayOf(-QuadRig.BODY_X, QuadRig.BODY_X, QuadRig.BODY_X, -QuadRig.BODY_X)
        val ys = floatArrayOf(QuadRig.BODY_Y, QuadRig.BODY_Y, -QuadRig.BODY_Y, -QuadRig.BODY_Y)
        for (k in 0 until 4) {
            val n = (k + 1) % 4
            line(Point3(xs[k], ys[k], 0f), Point3(xs[n], ys[n], 0f), body, 2.dp.toPx())
            line(Point3(xs[k], ys[k], QuadRig.BODY_Z1), Point3(xs[n], ys[n], QuadRig.BODY_Z1), body, 1.dp.toPx())
            line(Point3(xs[k], ys[k], 0f), Point3(xs[k], ys[k], QuadRig.BODY_Z1), body, 1.dp.toPx())
        }
        line(Point3(0f, QuadRig.BODY_Y - 0.6f, QuadRig.BODY_Z1), Point3(0f, QuadRig.BODY_Y, QuadRig.BODY_Z1), body, 4.dp.toPx())
        val cameras = (0 until ManualAlign.CAMERAS).filter { it == state.camera || state.show == AlignShow.ALL }
        // The selected camera last, over the others.
        for (i in cameras.sortedBy { it == state.camera }) {
            val selected = i == state.camera
            val color = CAMERA_COLORS[i]
            val faded = color.copy(alpha = if (selected) 1f else 0.5f)
            // The camera's outline: the edge of its own picture.
            val edge = edges[i]
            for (k in edge.indices) line(edge[k], edge[(k + 1) % edge.size], faded, (if (selected) 2.5f else 1f).dp.toPx())
            // The road box, each side in pieces, so it lies on the wall where the bowl rises.
            val quad = state.draft.quads[i]
            for (k in 0 until ManualAlign.CORNERS) {
                val a = quad[k]; val b = quad[(k + 1) % ManualAlign.CORNERS]
                var before = Bowl.shownAt(i, a)
                for (n in 1..SIDE_PIECES) {
                    val f = n.toFloat() / SIDE_PIECES
                    val next = Bowl.shownAt(i, RoadPoint(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f))
                    line(before, next, faded, 1.dp.toPx())
                    before = next
                }
            }
            for (k in 0 until ManualAlign.CORNERS) {
                val o = scene.at(Bowl.shownAt(i, quad[k])) ?: continue
                drawCircle(Color.Black.copy(alpha = 0.6f), radius = 8.dp.toPx(), center = o)
                drawCircle(color, radius = 6.dp.toPx(), center = o)
            }
            if (selected) for (k in ManualAlign.CORNERS until ManualAlign.HANDLES) {
                val o = scene.at(Bowl.shownAt(i, ManualAlign.handle(quad, k))) ?: continue
                val half = 5.dp.toPx()
                drawRect(Color.Black.copy(alpha = 0.6f), Offset(o.x - half - 2f, o.y - half - 2f), Size(2 * half + 4f, 2 * half + 4f))
                drawRect(color, Offset(o.x - half, o.y - half), Size(2 * half, 2 * half))
            }
        }
        for (i in cameras) {
            val selected = i == state.camera
            val outline = Outlines.of(i, state.draft.picture)
            var number = 0
            for (pin in state.draft.pins[i]) {
                if (outline.handleOf(pin) >= 0) continue
                number++
                scene.at(Bowl.shown(i, pin.place))?.let { drawPin(it, CAMERA_COLORS[i], if (selected) number else null, text) }
            }
            if (selected) for (k in 0 until Outlines.HANDLES) {
                val o = state.outlinePlace(i, k)?.let(scene::at) ?: continue
                drawOutlineDot(o, CAMERA_COLORS[i], moved = outline.pinOf(state.draft.pins[i], k) >= 0)
            }
        }
        scene.at(state.shown)?.let { drawCircle(Color.White, radius = 14.dp.toPx(), center = it, style = Stroke(2.5.dp.toPx())) }
    }
}

/** Which picture the dots place: the lens curve taken out, or the raw fisheye. */
@Composable
private fun PictureChips(state: AlignUiState, vm: AlignViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = state.draft.picture == AlignPicture.CORRECTED, onClick = { vm.picture(AlignPicture.CORRECTED) }, label = { Text("Corrected view") })
        FilterChip(selected = state.draft.picture == AlignPicture.FISHEYE, onClick = { vm.picture(AlignPicture.FISHEYE) }, label = { Text("Fisheye view") })
    }
}

/** The choices, the selected dot close up with its arrows, and the resets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Panel(state: AlignUiState, vm: AlignViewModel, close: ImageBitmap?, pictureChips: Boolean, modifier: Modifier) {
    val pal = LocalPalette.current
    Column(modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (pictureChips) PictureChips(state, vm)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CAMERA_NAMES.forEachIndexed { i, name ->
                FilterChip(
                    selected = state.camera == i,
                    onClick = { vm.camera(i) },
                    label = { Text(name) },
                    leadingIcon = { Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(CAMERA_COLORS[i])) },
                )
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                val name = when {
                    state.outlineHandle >= 0 -> "outline ${OUTLINE_NAMES[state.outlineHandle]}"
                    state.handle >= ManualAlign.HANDLES -> "added dot ${state.added.indexOf(state.pinIndex) + 1}"
                    else -> HANDLE_NAMES[state.handle]
                }
                val stands = state.dot
                val p = state.selected
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${CAMERA_NAMES[state.camera]} camera, $name", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            when (stands) {
                                DotState.SAVED -> "Saved ✓"
                                DotState.UNSAVED -> "Not saved"
                                DotState.FREE -> "Not held: it moves with the picture"
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when (stands) {
                                DotState.SAVED -> DashColors.ok
                                DotState.UNSAVED -> DashColors.warn
                                DotState.FREE -> pal.muted.c()
                            },
                        )
                        Text(
                            "${metres(abs(p.x))} m ${if (p.x < 0) "left" else "right"} · ${metres(abs(p.y))} m ${if (p.y < 0) "behind" else "ahead"}" +
                                if (p.z > 0.001f) " · ${metres(p.z)} m up" else "",
                            fontSize = 13.sp,
                            color = pal.muted.c(),
                        )
                    }
                    val side = state.handle in ManualAlign.CORNERS until ManualAlign.HANDLES
                    Button(onClick = vm::saveDot, enabled = stands != DotState.SAVED) { Text(if (side) "Save side" else "Save dot") }
                }
                // The close-up and its arrows side by side, so both are on the car unit's screen.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Box(Modifier.size(156.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF12141A))) {
                        close?.let { Image(it, contentDescription = "Close-up round the selected dot", modifier = Modifier.fillMaxSize()) }
                        Canvas(Modifier.fillMaxSize()) {
                            // The window is still; the dot moves in it.
                            val middle = Bowl.shown(state.camera, state.anchor)
                            val dot = state.shown
                            val o = if (state.mode == AlignMode.BOWL) {
                                val near = state.orbit.pinhole(1f, 1f).closeUp(middle, state.step.closeSpan)
                                val p = near.project(dot, size.width, size.height) ?: return@Canvas
                                Offset(p.x, p.y)
                            } else {
                                val k = size.width / state.step.closeSpan
                                Offset(size.width / 2 + (dot.x - middle.x) * k, size.height / 2 - (dot.y - middle.y) * k)
                            }
                            val color = CAMERA_COLORS[state.camera]
                            drawLine(color, Offset(o.x, o.y - 26.dp.toPx()), Offset(o.x, o.y - 5.dp.toPx()), strokeWidth = 1.5.dp.toPx())
                            drawLine(color, Offset(o.x, o.y + 5.dp.toPx()), Offset(o.x, o.y + 26.dp.toPx()), strokeWidth = 1.5.dp.toPx())
                            drawLine(color, Offset(o.x - 26.dp.toPx(), o.y), Offset(o.x - 5.dp.toPx(), o.y), strokeWidth = 1.5.dp.toPx())
                            drawLine(color, Offset(o.x + 5.dp.toPx(), o.y), Offset(o.x + 26.dp.toPx(), o.y), strokeWidth = 1.5.dp.toPx())
                            drawCircle(color, radius = 5.dp.toPx(), center = o, style = Stroke(1.5.dp.toPx()))
                        }
                        Text(
                            "${String.format(Locale.ROOT, "%.1f", state.step.closeSpan)} m across",
                            fontSize = 11.sp,
                            color = Color.White,
                            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp),
                        )
                    }
                    ArrowPad(vm)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Step", fontSize = 14.sp)
                    for (step in AlignStep.entries) FilterChip(selected = state.step == step, onClick = { vm.step(step) }, label = { Text(step.label) })
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((show, label) in listOf(AlignShow.ALL to "All four", AlignShow.NEIGHBOURS to "With neighbours", AlignShow.ALONE to "Alone")) {
                FilterChip(selected = state.show == show, onClick = { vm.show(show) }, label = { Text(label) })
            }
            FilterChip(selected = state.overlap, onClick = { vm.overlap(!state.overlap) }, label = { Text("Overlap") })
        }
        // Resetting a camera or everything is asked first: it removes dots.
        var resetting by remember { mutableStateOf<Boolean?>(null) }
        val camera = CAMERA_NAMES[state.camera].lowercase(Locale.ROOT)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.handle < ManualAlign.HANDLES) OutlinedButton(onClick = vm::resetHandle) { Text(if (state.handle < ManualAlign.CORNERS) "Reset dot" else "Reset side") }
            else if (state.pin != null) OutlinedButton(onClick = vm::removePin) { Text(if (state.outlineHandle >= 0) "Put dot back" else "Remove dot") }
            OutlinedButton(onClick = { resetting = false }) { Text("Reset $camera") }
            OutlinedButton(onClick = { resetting = true }) { Text("Reset all") }
        }
        resetting?.let { all ->
            val added = if (all) state.draft.pins.sumOf { it.size } else state.pins.size
            AlertDialog(
                onDismissRequest = { resetting = null },
                title = { Text(if (all) "Reset all four cameras?" else "Reset the $camera camera?") },
                text = {
                    Text(
                        (if (all) "The road boxes go back to where they started" else "The road box goes back to where it started") +
                            (if (added > 0) " and $added other ${if (added == 1) "dot is" else "dots are"} removed." else "."),
                        textAlign = TextAlign.Start,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (all) vm.resetAll() else vm.resetCamera()
                        resetting = null
                    }) { Text("Reset") }
                },
                dismissButton = { TextButton(onClick = { resetting = null }) { Text("Keep") } },
            )
        }
        ExportCard(state, vm)
        Text(
            "The picture is what the 3D view shows. Dashed lines are the joins: each side of one comes from one camera, " +
                "so correct a spot with that camera's dots. Overlap lays the selected camera over the rest, to compare. " +
                "Round dots with a white middle run round the camera's whole picture (the outline); the small box on the road is its road box. " +
                "Add dot: tap a spot that looks wrong, then drag the new dot to where that spot belongs. " +
                "A dot holds its piece of the picture where you put it, and only you move it. " +
                "Place dots by marks lying flat on the road, such as painted lines: a thing that stands up fits only " +
                "at this one moment, and the road goes wrong once the car moves. " +
                "Drag a dot or a square on the picture, or use the arrows. " +
                (if (state.mode == AlignMode.BOWL) "Drag elsewhere to turn the view round the car and up or down; two fingers zoom and move. Arrows move along the car's own lines, as you see them. "
                else "Drag the road to move; two fingers zoom. ") +
                (if (state.draft.picture == AlignPicture.FISHEYE) "Fisheye view lays the raw picture on the road only: walls of the 3D view stay empty. " else "") +
                "A camera shows about 1.5 cm of road per pixel at 3 m, so 1 mm steps are finer than what can be seen.",
            fontSize = 12.sp,
            color = pal.muted.c(),
            modifier = Modifier.padding(bottom = 8.dp),
        )
    }
}

/**
 * The dots as a file to send: the same dots serve the top view and the 3D bowl. Apart from the
 * diagnostics report on purpose (owner, D174).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportCard(state: AlignUiState, vm: AlignViewModel) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val pal = LocalPalette.current
    var message by remember { mutableStateOf<String?>(null) }
    fun text() = vm.export(container.diagnostics.about(), LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)))
    fun fileName() = "kite-alignment-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT))}.json"

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(text().toByteArray()) } }.isSuccess
            message = if (ok) "File saved." else "The file could not be saved."
        }
    }

    fun share() {
        // The same folder and provider as the reports (res/xml/file_paths.xml).
        val sent = runCatching {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, fileName()).apply { writeText(text()) }
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/json")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Kite camera alignment")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            safeShare(context, send, "Share the alignment file")
        }
        message = if (sent.isSuccess) null else "The file could not be written."
    }

    Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text("Export the dots", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "All the dots, for corrected and fisheye view." +
                    if (state.unsaved) " Includes moves not yet saved." else "",
                fontSize = 12.sp,
                color = pal.muted.c(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { share() }) { Text("Share") }
                OutlinedButton(onClick = { save.launchSafely(context, fileName(), "saving a file") }) { Text("Save file") }
                OutlinedButton(onClick = {
                    val ok = runCatching {
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Kite alignment", text()))
                    }.isSuccess
                    message = if (ok) "Copied." else "This device could not copy it."
                }) { Text("Copy") }
            }
            message?.let { Text(it, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Eight directions round the middle; hold one to keep moving. */
@Composable
private fun ArrowPad(vm: AlignViewModel) {
    val rows = listOf(
        listOf(Triple("↖", -1 to 1, "Up left"), Triple("↑", 0 to 1, "Up"), Triple("↗", 1 to 1, "Up right")),
        listOf(Triple("←", -1 to 0, "Left"), null, Triple("→", 1 to 0, "Right")),
        listOf(Triple("↙", -1 to -1, "Down left"), Triple("↓", 0 to -1, "Down"), Triple("↘", 1 to -1, "Down right")),
    )
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in rows) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (key in row) {
                if (key == null) {
                    Box(Modifier.size(48.dp))
                    continue
                }
                val (sign, dir, name) = key
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                        .semantics { contentDescription = name }
                        .pointerInput(dir) {
                            // A step on a tap, steps on and on while held; a finger that only
                            // scrolls the panel from here does neither.
                            var repeat: Job? = null
                            detectTapGestures(
                                onPress = {
                                    tryAwaitRelease()
                                    repeat?.cancel()
                                    vm.keep()
                                },
                                onLongPress = {
                                    repeat = scope.launch {
                                        while (true) {
                                            vm.nudge(dir.first, dir.second)
                                            delay(60)
                                        }
                                    }
                                },
                                onTap = {
                                    vm.nudge(dir.first, dir.second)
                                    vm.keep()
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(sign, fontSize = 24.sp) }
            }
        }
    }
}

private fun metres(v: Float) = String.format(Locale.ROOT, "%.3f", v)

internal fun clock(ms: Long): String = "%d:%02d".format(Locale.ROOT, ms / 60_000, ms / 1000 % 60)
