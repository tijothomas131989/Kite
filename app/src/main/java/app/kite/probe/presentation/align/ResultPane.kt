package app.kite.probe.presentation.align

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.OrbitView
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.ui.AlignRenderer
import app.kite.probe.ui.PlayerAsk
import app.kite.probe.ui.playResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** How often the player is started before it says why nothing shows. */
private const val PLAYER_TRIES = 3

/** What the result player shows. Kept by the editor, so hiding the player loses nothing. */
@Stable
internal class ResultState(startMs: Long) {
    var bowl by mutableStateOf(false)
    var view by mutableStateOf<TopView?>(null)
    var orbit by mutableStateOf(OrbitView())
    var playing by mutableStateOf(false)
    /** The video's time on show. */
    var positionMs by mutableLongStateOf(startMs)
    /** Where the player was last sent, and how often. */
    var seekMs by mutableLongStateOf(startMs)
        private set
    var seekNo by mutableIntStateOf(0)
        private set

    fun seek(ms: Long) {
        seekMs = ms
        positionMs = ms
        seekNo++
    }
}

/**
 * The editor's second view (D185): the video as the dots stand now, saved or not, playing, from
 * above or on the 3D bowl, with no dot or line over it. One finger moves (from above) or turns (3D)
 * the view, two fingers zoom.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResultPane(
    uri: Uri,
    mask: ByteArray,
    durationMs: Long,
    draft: CameraAlignment,
    unsavedDots: Int,
    state: ResultState,
    /** False until the video may be opened. */
    ready: Boolean,
    big: Boolean,
    onBig: () -> Unit,
    onEditHere: (Long) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    // The renderer before the player below, so that leaving stops the player first.
    val renderer = remember { AlignRenderer() }
    DisposableEffect(renderer) { onDispose { renderer.close() } }
    val pictures = remember { Pictures() }
    val ask = remember { MutableStateFlow(PlayerAsk(seekMs = state.seekMs, seekNo = state.seekNo)) }
    val rig = remember(draft) { ManualAlign.rig(draft) }
    var canvas by remember { mutableStateOf(IntSize.Zero) }
    var failure by remember { mutableStateOf<String?>(null) }
    // The top view fits the whole car at first, and keeps showing as much when the pane changes size.
    var fitted by remember { mutableIntStateOf(0) }
    LaunchedEffect(canvas) {
        val side = minOf(canvas.width, canvas.height)
        if (side <= 0) return@LaunchedEffect
        val v = state.view
        state.view = if (v == null) TopView.fitting(canvas.width.toFloat(), canvas.height.toFloat())
        else if (fitted > 0) v.copy(mpp = (v.mpp * fitted / side).coerceIn(TopView.MIN_MPP, TopView.MAX_MPP))
        else v
        fitted = side
    }
    // Every change of what is asked reaches the player: the flow watches all that is read here.
    val placed by rememberUpdatedState(rig)
    LaunchedEffect(ask, state) {
        snapshotFlow { PlayerAsk(placed, state.bowl, state.view, state.orbit, canvas.width, canvas.height, state.playing, state.seekMs, state.seekNo) }
            .collect { ask.value = it }
    }
    DisposableEffect(Unit) {
        // A player that comes back goes on from where it was.
        if (state.seekMs != state.positionMs) state.seek(state.positionMs)
        onDispose { state.playing = false }
    }
    // Once the editor has its picture; a video read before stays open.
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready) open = true }
    LaunchedEffect(uri, mask, open) {
        if (!open) return@LaunchedEffect
        // It returns only when it cannot go on: tried again a few times before that is left said.
        repeat(PLAYER_TRIES) { n ->
            delay(n * 1000L)
            failure = null
            playResult(
                context, uri, mask, renderer, ask,
                into = pictures::next,
                show = pictures::show,
                at = { if (ask.value.seekNo == state.seekNo) state.positionMs = it },
                ended = { state.playing = false },
                failed = { failure = it },
            )
        }
    }
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) state.playing = false }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    Column(modifier) {
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().background(Color(0xFF12141A)).onSizeChanged { canvas = it }) {
            pictures.shown?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            Canvas(
                Modifier.fillMaxSize()
                    .semantics { contentDescription = "Result: the video as your dots place it, with no dots drawn. Drag to move or turn the view; two fingers zoom." }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown()
                            var fingers = 1
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val w = size.width.toFloat(); val h = size.height.toFloat()
                                val view = state.view
                                if (pressed.size >= 2) {
                                    fingers = 2
                                    val pan = event.calculatePan()
                                    if (state.bowl) state.orbit = state.orbit.zoomed(event.calculateZoom()).panned(pan.x, pan.y, h)
                                    else if (view != null) {
                                        val centre = event.calculateCentroid()
                                        state.view = view.zoomed(event.calculateZoom(), centre.x, centre.y, w, h).panned(pan.x, pan.y)
                                    }
                                } else if (fingers == 1) {
                                    val by = pressed[0].positionChange()
                                    if (state.bowl) state.orbit = state.orbit.turned(by.x, by.y, w, h)
                                    else if (view != null) state.view = view.panned(by.x, by.y)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            ) {}
            val note = failure ?: if (pictures.shown == null) "Reading the video…" else null
            note?.let { Text(it, color = Color.White, fontSize = 14.sp, modifier = Modifier.align(Alignment.Center).padding(12.dp)) }
            FlowRow(Modifier.align(Alignment.TopStart).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PaneChip("Top view", !state.bowl) { state.bowl = false }
                PaneChip("3D bowl", state.bowl) { state.bowl = true }
                PaneChip("Fit", false) {
                    if (state.bowl) state.orbit = OrbitView()
                    else if (canvas.width > 0) state.view = TopView.fitting(canvas.width.toFloat(), canvas.height.toFloat())
                }
                PaneChip(if (big) "Both" else "Bigger", false, onBig)
            }
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 6.dp)) {
                PaneChip("Edit this moment", false) {
                    state.playing = false
                    onEditHere(state.positionMs)
                }
                Text(
                    "Result, no dots · " + when (unsavedDots) {
                        0 -> "as saved"
                        1 -> "1 dot not saved"
                        else -> "$unsavedDots dots not saved"
                    },
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 6.dp)) {
            TextButton(
                onClick = {
                    // Played out: once more from the start.
                    if (!state.playing && durationMs > 0 && state.positionMs >= durationMs - 400) state.seek(0)
                    state.playing = !state.playing
                },
                enabled = failure == null,
            ) { Text(if (state.playing) "Pause" else "Play") }
            Text(clock(state.positionMs), fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
            Slider(
                value = if (durationMs > 0) (state.positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onValueChange = { state.seek((it * durationMs).toLong()) },
                enabled = durationMs > 0,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
