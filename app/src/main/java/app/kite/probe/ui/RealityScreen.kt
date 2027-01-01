package app.kite.probe.ui

import android.app.Activity
import android.content.ContextWrapper
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.StillPixels
import app.kite.probe.domain.usecase.SplatCloud
import app.kite.probe.domain.usecase.WorldGrid
import app.kite.probe.footage.DepthModel
import app.kite.probe.footage.FootageReader
import app.kite.probe.footage.RealityState
import app.kite.probe.footage.WorldJob
import app.kite.probe.footage.WorldStore
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.log.AppLog
import app.kite.probe.presentation.align.AlignScreen
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Reality view, development stage (D86, D88): a 360° car video turned live into a photoreal 3D
 * world seen from a drone, made of the video's own pixels ([RealityGl]), with the car moving as
 * the video shows (read from the picture alone: no OBD, no GPS). Opened from the Files page.
 * Later it joins Home (owner, 23 Dec 2026).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RealityScreen(onBack: () -> Unit) {
    val uri = RealityState.uri
    var full by rememberSaveable { mutableStateOf(false) }
    if (Drive.isMoving() || uri == null) full = false
    val shotFull = ScreenshotHook.realityFull
    LaunchedEffect(shotFull) { shotFull?.let { full = it; ScreenshotHook.realityFull = null } }
    // The manual camera alignment (D168): its editor lies over this page, which keeps its place in the video.
    val store = LocalAppContainer.current.alignment
    var alignment by remember { mutableStateOf(store.load()) }
    var adjusting by rememberSaveable { mutableStateOf(false) }
    var showPlaced by remember { mutableIntStateOf(0) }
    if (uri == null) adjusting = false
    val shotAlign = ScreenshotHook.alignEditor
    LaunchedEffect(shotAlign) { shotAlign?.let { adjusting = it; ScreenshotHook.alignEditor = null } }
    Scaffold(
        topBar = {
            if (!full) TopAppBar(
                title = { Text("Reality view", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(if (full) androidx.compose.foundation.layout.PaddingValues() else padding), contentAlignment = Alignment.TopCenter) {
            when {
                // Rule 4: a video and a 3D view are not for the driver. With the editor open the
                // page stays as it is (paused, under the editor's park cover), so stopping brings
                // back the same moment and view, and nothing is built anew (D182).
                Drive.isMoving() && !adjusting -> Message(PARK_TITLE, PARK_WHY)
                uri == null -> ChooseVideo()
                else -> RealityBody(
                    uri, full,
                    alignment = alignment,
                    showPlaced = showPlaced,
                    onUseAlignment = { on -> alignment = alignment.copy(on = on).also(store::save) },
                    onAdjust = { adjusting = true },
                ) { full = it }
            }
        }
    }
    if (adjusting && uri != null) {
        AlignScreen(
            uri = uri,
            startMs = (RealityState.watchSec * 1000).toLong(),
            durationMs = ((RealityState.info?.durationSec ?: 0f) * 1000).toLong(),
            carMask = RealityState.carMask,
            moving = Drive.isMoving(),
        ) { saved ->
            adjusting = false
            alignment = store.load()
            if (saved) showPlaced++
        }
        // Rule 4: while the car moves the editor is covered, not closed, so nothing placed is lost (D182).
        if (Drive.isMoving()) ParkCover(onBack)
    }
}

private const val PARK_TITLE = "Park to use the reality view"
private const val PARK_WHY = "It plays a video and a 3D view, so it waits until the car stands still."

/** The park message laid over the editor; Back leaves the page, and the dots wait in their draft. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ParkCover(onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Adjust cameras", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Message(PARK_TITLE, "$PARK_WHY Your dots are kept.")
        }
    }
}

/**
 * No video open yet: pick one here. The reality view is built from the video alone, so it needs
 * no offline map (owner, 23 Dec 2026; D91).
 */
@Composable
private fun ChooseVideo() {
    val context = LocalContext.current
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: "Video"
            RealityState.open(uri, app.kite.probe.domain.usecase.FileLibrary.cleanName(name, "Video"))
        }
    }
    Column(Modifier.padding(24.dp).widthIn(max = 600.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Reality view from a 360° video", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "Choose a video from the car's 360° camera. Kite builds the 3D world from the video's own pictures: no offline map, OBD or GPS needed.",
            fontSize = 16.sp, color = LocalPalette.current.muted.c(), modifier = Modifier.padding(top = 8.dp),
        )
        Button(onClick = { pick.launchSafely(context, arrayOf("video/*"), "choosing a video") }, modifier = Modifier.padding(top = 16.dp)) {
            Text("Choose video")
        }
    }
}

@Composable
private fun Message(title: String, text: String) {
    Column(Modifier.padding(24.dp).widthIn(max = 600.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(text, fontSize = 16.sp, color = LocalPalette.current.muted.c(), modifier = Modifier.padding(top = 8.dp))
    }
}

/** Seconds the reading must be ahead of a held video before it plays on. */
private const val RESUME_AHEAD_S = 2f

/** What the screen shows of the movement now; changed a few times a second. */
private class Readout {
    var describe by mutableStateOf("Standing still")
    var kmh by mutableFloatStateOf(0f)
    var yaw by mutableFloatStateOf(0f)
    var turned by mutableFloatStateOf(0f)
    var conf by mutableFloatStateOf(1f)
    var row by mutableIntStateOf(-1)
}

/** Whichever player is on screen: the GPU reality view, or the plain video as a fallback. */
private class Playback {
    var gl: RealityVideoView? = null
    var plain: VideoView? = null
    var plainPlayer: android.media.MediaPlayer? = null

    fun position(): Int? = gl?.position() ?: plain?.let { runCatching { it.currentPosition }.getOrNull() }
    fun isPlaying(): Boolean = gl?.isPlaying() ?: plain?.isPlaying ?: false
    fun play() { gl?.play() ?: plain?.start() }
    fun pause() { gl?.pause() ?: plain?.pause() }
    fun seekTo(ms: Int, exact: Boolean = false) {
        gl?.let { it.seekTo(ms, exact); return }
        val mp = plainPlayer
        if (exact && mp != null) runCatching { mp.seekTo(ms.toLong(), android.media.MediaPlayer.SEEK_CLOSEST) }.onFailure { plain?.seekTo(ms) }
        else plain?.seekTo(ms)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RealityBody(
    uri: android.net.Uri,
    full: Boolean,
    alignment: CameraAlignment,
    showPlaced: Int,
    onUseAlignment: (Boolean) -> Unit,
    onAdjust: () -> Unit,
    setFull: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val track = RealityState.track
    val readout = remember { Readout() }
    val pose = remember(uri) { RealityPose() }
    val playback = remember(uri) { Playback() }
    val gpu = remember { RealityGl.supported(context) } && !RealityGl.failed
    var drone by rememberSaveable { mutableStateOf(true) }
    // D136: looking out from the car is the main view. D129: the drone view is the surround bowl;
    // the measured 3D world (splats, mesh) is a test. With the owner's dots on, the page opens on
    // the 3D view, the one that uses them: the look out never does (D186).
    var real by rememberSaveable { mutableStateOf(!alignment.on) }
    val measured = RealityState.wantWorld
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var playing by remember(uri) { mutableStateOf(false) }
    var videoError by remember(uri) { mutableStateOf<String?>(null) }
    // The owner's dots (D168): only the bowl and the 3D world follow them, stitched as the editor shows (D178).
    val placing = remember(alignment) { ManualAlign.activeRig(alignment) }
    LaunchedEffect(placing, playback.gl) { playback.gl?.setAlignment(placing) }
    // Just saved: show the 3D view, where the dots are seen.
    LaunchedEffect(showPlaced) {
        if (showPlaced > 0) {
            drone = true
            real = false
        }
    }

    // Read the car's movement (and where our own car is in the picture) out of the whole video once.
    LaunchedEffect(uri) {
        if (RealityState.info == null) RealityState.info = withContext(Dispatchers.IO) { FootageReader.info(context, uri) }
        if (RealityState.done) return@LaunchedEffect
        RealityState.restart()
        val t = RealityState.track
        try {
            val mask = withContext(Dispatchers.Default) {
                val still = StillPixels()
                FootageReader.read(context, uri, t, still) { p -> RealityState.progress = p }
                still.mask().also { AppLog.i("reality", "Own car mask: rig outline and ${still.frames} moving frames") }
            }
            RealityState.carMask = mask
            RealityState.done = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.i("footage", "Reading failed: ${e.javaClass.simpleName}: ${e.message}")
            RealityState.error = "Kite could not read this video (${e.message ?: e.javaClass.simpleName})."
        }
    }
    // Then its measured world (D93): loaded when built before, else built in the background while
    // the view plays. Its splats (D95) are shared with the view as they come, so what stands
    // appears while the video plays. Kept in the cache; a damaged file is built again.
    // It starts as soon as the reading has begun, where the video is watched (V4.1).
    LaunchedEffect(uri, track) {
        // Built only when the measured 3D world is asked for (D129): the surround view needs none.
        snapshotFlow { (RealityState.done || RealityState.progress > 0f) && RealityState.wantWorld }.first { it }
        if (RealityState.world != null || RealityState.worldError != null) return@LaunchedEffect
        val length = RealityState.info?.durationSec ?: 0f
        val watch = WorldJob.Watch(
            sec = { RealityState.watchSec },
            playing = { RealityState.watchPlaying },
            readDone = { RealityState.done },
            readFailed = { RealityState.error != null },
        )
        var built = false
        try {
            val world = withContext(Dispatchers.Default) {
                WorldStore.dropOld(context)
                val saved = WorldStore.load(context, uri, length)
                AppLog.i("world", if (saved != null) "Saved world found (builder ${WorldStore.BUILDER})" else "No saved world of builder ${WorldStore.BUILDER}: building it")
                val savedSplats = saved?.let { WorldStore.openSplats(context, uri, length) }
                val savedMesh = saved?.let { WorldStore.openMesh(context, uri, length) }
                if (saved != null && savedSplats != null && savedMesh != null) {
                    RealityState.splatStore = savedSplats
                    RealityState.meshStore = savedMesh
                    saved
                } else {
                    savedSplats?.close()
                    savedMesh?.close()
                    // A world saved earlier still shows; a new one needs the model (D164).
                    check(DepthModel.ON) { "the depth model is off in this version; new 3D worlds return in the next one" }
                    RealityState.worldProgress = 0f
                    val splats = SplatCloud()
                    val store = WorldStore.newSplats(context, uri, length)
                    val mesh = WorldStore.newMesh(context, uri, length)
                    RealityState.splatStore = store
                    RealityState.meshStore = mesh
                    RealityState.splats = splats
                    try {
                        WorldJob.build(context, uri, track, splats, store, mesh, watch) { p -> RealityState.worldProgress = p }
                            .also { w ->
                                built = true
                                if (RealityState.splats === splats) RealityState.splats = null
                                runCatching { WorldStore.keepSplats(context, uri, length); WorldStore.keepMesh(context, uri, length); WorldStore.save(context, uri, length, w) }
                                    .onFailure { AppLog.i("world", "World not saved: ${it.message}") }
                            }
                    } catch (e: Throwable) {
                        // Stopped or failed half way: what was built goes, so the next open builds it whole.
                        if (RealityState.splats === splats) RealityState.splats = null
                        if (RealityState.splatStore === store) RealityState.splatStore = null
                        if (RealityState.meshStore === mesh) RealityState.meshStore = null
                        runCatching { store.close() }
                        runCatching { mesh.close() }
                        WorldStore.dropSplats(context, uri, length)
                        WorldStore.dropMesh(context, uri, length)
                        throw e
                    }
                }
            }
            RealityState.world = world
        } catch (e: kotlinx.coroutines.CancellationException) {
            RealityState.worldProgress = -1f
            throw e
        } catch (e: Exception) {
            AppLog.i("world", "World not built: ${e.javaClass.simpleName}: ${e.message}")
            RealityState.worldError = e.message ?: e.javaClass.simpleName
        }
        RealityState.worldProgress = -1f
        // D127: while the video plays, a moment gets only the views that fit before the car
        // reaches the next one (4 of 12 on the owner's phone), and that thin world was what every
        // replay showed. So once it is there, it is built again with every view at every moment,
        // behind the view, and takes its place when done; replays then show the whole world.
        if (!DepthModel.ON || RealityState.world == null || WorldStore.isFull(context, uri, length)) return@LaunchedEffect
        if (built && WorldJob.lastThin == 0) { WorldStore.markFull(context, uri, length); return@LaunchedEffect }
        RealityState.fullProgress = 0f
        val splats2 = SplatCloud()
        val store2 = WorldStore.newSplats(context, uri, length, WorldStore.FULL_PART)
        val mesh2 = WorldStore.newMesh(context, uri, length, WorldStore.FULL_PART)
        try {
            val w2 = withContext(Dispatchers.Default) {
                WorldJob.build(context, uri, track, splats2, store2, mesh2, watch, full = true) { p -> RealityState.fullProgress = p }
                    .also { w ->
                        WorldStore.keepSplats(context, uri, length, WorldStore.FULL_PART)
                        WorldStore.keepMesh(context, uri, length, WorldStore.FULL_PART)
                        WorldStore.save(context, uri, length, w)
                        WorldStore.markFull(context, uri, length)
                    }
            }
            val oldSplats = RealityState.splatStore
            val oldMesh = RealityState.meshStore
            RealityState.splatStore = store2
            RealityState.meshStore = mesh2
            RealityState.world = w2
            AppLog.i("world", "World with every view in place of the thin one (D127)")
            RealityState.fullProgress = -1f
            // The view may still be reading the old ones off its thread for a moment.
            kotlinx.coroutines.delay(5_000)
            if (oldSplats !== RealityState.splatStore) runCatching { oldSplats?.close() }
            if (oldMesh !== RealityState.meshStore) runCatching { oldMesh?.close() }
        } catch (e: Throwable) {
            runCatching { store2.close() }
            runCatching { mesh2.close() }
            WorldStore.dropSplats(context, uri, length, WorldStore.FULL_PART)
            WorldStore.dropMesh(context, uri, length, WorldStore.FULL_PART)
            RealityState.fullProgress = -1f
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.i("world", "World with every view not built: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
    val carMask = RealityState.carMask
    LaunchedEffect(carMask, playback.gl) { playback.gl?.setMask(carMask) }
    val world = RealityState.world
    LaunchedEffect(world, playback.gl) { playback.gl?.setWorld(world) }
    val splats = RealityState.splats
    val splatStore = RealityState.splatStore
    LaunchedEffect(splatStore, splats, playback.gl) { playback.gl?.setSplats(splatStore, splats) }
    val meshStore = RealityState.meshStore
    LaunchedEffect(meshStore, playback.gl) { playback.gl?.setMesh(meshStore) }

    // Debug screenshots (D86, D88): play the 6 s before the moment, so the memory world fills in, then pause.
    val shotAt = ScreenshotHook.realityAt
    LaunchedEffect(shotAt, RealityState.done, durationMs) {
        val at = shotAt ?: return@LaunchedEffect
        if (!RealityState.done || durationMs <= 0) return@LaunchedEffect
        val ms = (at * 1000).toInt().coerceIn(0, durationMs)
        playback.seekTo((ms - 6000).coerceAtLeast(0), exact = true)
        kotlinx.coroutines.delay(400)
        playback.play()
        var waited = 0
        while ((playback.position() ?: 0) < ms - 60 && waited < 20_000) { kotlinx.coroutines.delay(20); waited += 20 }
        playback.pause()
        positionMs = playback.position() ?: ms
        ScreenshotHook.realityAt = null
        AppLog.i("shot", "Reality view at $at s")
    }

    // Follow the video: its position picks the movement row, which places the car for the 3D view.
    // A moment the reading has not reached yet has no known movement: the video waits there
    // (paused, saying so) and goes on by itself once the reading is past it (D95). Never the
    // last row read instead: that froze the car and showed "Reversing" from the start of the
    // video while it drove forward.
    LaunchedEffect(uri, track) {
        val out = FloatArray(6)
        var lastUi = 0L
        var lastPos = 0L
        var held = false
        while (true) {
            val now = withFrameNanos { it }
            val pos = playback.position() ?: positionMs
            val sec = pos / 1000f
            val known = RealityState.done || track.covers(sec)
            RealityState.watchSec = sec
            RealityState.watchPlaying = playback.isPlaying()
            if (!known) {
                if (playback.isPlaying()) { playback.pause(); held = true; AppLog.i("reality", "Waiting at ${FootageTrack.clock(sec)} for the reading (read to ${FootageTrack.clock(track.readToSec())})") }
                // The car stays where it was last known (the video waits right there), so the
                // view keeps its world instead of going dark.
                if (now - lastUi > 150_000_000L) {
                    lastUi = now
                    val read = track.readToSec()
                    readout.describe = if (read <= 0f) "Reading the drive… starting" else "Reading the drive… read to ${FootageTrack.clock(read)}; plays on by itself"
                    readout.row = -1
                }
            } else if (held && (RealityState.done || track.covers(sec + RESUME_AHEAD_S))) {
                held = false
                lastUi = 0L
                playback.play()
            }
            if (known && track.at(sec, out)) {
                pose.x = out[0]; pose.y = out[1]; pose.heading = out[2]; pose.timeSec = sec
                pose.set = true
                if (now - lastUi > 150_000_000L) {
                    lastUi = now
                    readout.describe = FootageMotion.describe(out[3], out[4])
                    readout.kmh = out[3]
                    readout.yaw = out[4]
                    readout.turned = out[2]
                    readout.conf = out[5]
                    readout.row = track.indexAt(sec)
                }
            }
            if (now - lastPos > 150_000_000L) {
                lastPos = now
                positionMs = pos
                playing = playback.isPlaying()
            }
        }
    }

    var barPx by remember { mutableIntStateOf(0) }
    val playPause = {
        if (playback.isPlaying()) playback.pause() else playback.play()
        playing = playback.isPlaying()
    }
    val seek = { f: Float ->
        val ms = (f * durationMs).toInt()
        playback.seekTo(ms)
        positionMs = ms
    }

    if (full) {
        BackHandler { setFull(false) }
        HideSystemBars()
    }
    // One screen for the page and full screen: the video box keeps its place in it and only changes
    // size. Never move it between two places (movableContentOf): a moved view no longer gets the
    // buttons' changes, so the picture stays on the view it had.
    val scroll = rememberScrollState()
    // As big as fits on the page: the whole picture on screen with the controls under it.
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    val pageVideoWidth = (screenH - 230.dp).coerceAtLeast(200.dp) * (16f / 9f)
    Column(
        if (full) Modifier.fillMaxSize().background(Color.Black)
        else Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).widthIn(max = 1400.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!full) Text(
            // The build on every screenshot, so an old APK still on the phone shows at a glance.
            "In development · a 3D world made live from the video's own pixels · movement from the video alone, no OBD, GPS or map · " +
                "build ${app.kite.probe.BuildInfo.shortCommit(app.kite.probe.BuildConfig.COMMIT)}",
            fontSize = 13.sp,
            color = DashColors.warn,
        )
        Box(
            if (full) Modifier.fillMaxSize()
            else Modifier.align(Alignment.CenterHorizontally).widthIn(max = pageVideoWidth).fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp)),
        ) {
            if (gpu) {
                RealityPane(uri, pose, drone, real, !measured, placing, if (full) barPx else 0, Modifier.fillMaxSize(), playback, onPrepared = { durationMs = it }, onError = { videoError = it })
            } else {
                VideoPane(uri, Modifier.fillMaxSize(), playback, onPrepared = { durationMs = it }, onError = { videoError = it })
            }
            if (drone) ViewLabel(readout, Modifier.align(Alignment.TopStart))
            if (gpu && drone && real) {
                LookButtons(playback, if (full) Modifier.align(Alignment.TopCenter).padding(top = 12.dp) else Modifier.align(Alignment.BottomEnd).padding(6.dp))
            }
            CornerButton(expand = !full, onClick = { setFull(!full) }, modifier = Modifier.align(Alignment.TopEnd).padding(if (full) 12.dp else 8.dp))
            // In full screen the controls lie over the picture.
            if (full) Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { barPx = it.height }
                    .background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Button(onClick = playPause) { Text(if (playing) "Pause" else "Play") }
                Text(
                    "${FootageTrack.clock(positionMs / 1000f)} / ${FootageTrack.clock(durationMs / 1000f)}",
                    fontSize = 15.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                Slider(
                    value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = seek,
                    enabled = durationMs > 0,
                    modifier = Modifier.weight(1f),
                )
                if (gpu) {
                    // One button steps through the views.
                    FilterChip(
                        selected = drone,
                        onClick = {
                            if (!drone) { drone = true; real = true } else if (real) real = false else drone = false
                        },
                        label = { Text(if (!drone) "Cameras" else if (real) "Real" else "3D", color = Color.White) },
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
        if (!full) {
            videoError?.let { Text(it, color = DashColors.bad, fontSize = 14.sp) }

            // Play, pause, seek, and which picture.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Button(onClick = playPause) { Text(if (playing) "Pause" else "Play") }
                Text(
                    "${FootageTrack.clock(positionMs / 1000f)} / ${FootageTrack.clock(durationMs / 1000f)}",
                    fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                Slider(
                    value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = seek,
                    enabled = durationMs > 0,
                    modifier = Modifier.weight(1f),
                )
            }
            if (gpu) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = drone && real, onClick = { drone = true; real = true; RealityState.wantWorld = false }, label = { Text("Real view") })
                    FilterChip(selected = drone && !real && !measured, onClick = { drone = true; real = false; RealityState.wantWorld = false }, label = { Text("3D drone view") })
                    FilterChip(selected = drone && !real && measured, onClick = { drone = true; real = false; RealityState.wantWorld = true }, label = { Text("3D world (test)") })
                    FilterChip(selected = !drone, onClick = { drone = false }, label = { Text("Cameras as recorded") })
                    FilterChip(selected = false, onClick = { setFull(true) }, label = { Text("Full screen") })
                    Text(
                        when {
                            !drone -> "The 2×2 picture exactly as the camera recorded it."
                            real && alignment.on -> "Looking out from the car. Your dots are not used in this view: see 3D drone view."
                            real -> "Looking out from the car: the cameras' own pictures with the lens curve taken out. Drag to look round; up and down to zoom."
                            measured -> "Test: a 3D world measured from the video (depth model). Drag to fly round the car."
                            else -> "The cameras' own pictures wrapped round the car, as a 360° camera does. Drag to fly round it; up and down to come closer."
                        },
                        fontSize = 13.sp,
                        color = pal.muted.c(),
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }

            if (gpu) {
                // The manual camera alignment (D168), an experiment beside the app's own placing.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = alignment.on,
                        onClick = {
                            val on = !alignment.on
                            onUseAlignment(on)
                            if (on && (!drone || real)) { drone = true; real = false }
                        },
                        label = { Text("My alignment") },
                    )
                    FilterChip(selected = false, onClick = { playback.pause(); playing = false; onAdjust() }, label = { Text("Adjust cameras") })
                    Text(
                        if (alignment.on) "Test: the 3D views place the cameras by your dots (${placedBy(alignment)}). Tap again to compare with the app's own."
                        else "Test: move the dots on each camera's picture yourself, then compare.",
                        fontSize = 13.sp,
                        color = pal.muted.c(),
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }

            // Reading progress, or what went wrong.
            RealityState.error?.let { Text(it, color = DashColors.bad, fontSize = 15.sp) }
            if (!RealityState.done && RealityState.error == null) {
                Column {
                    Text("Reading the car's movement… ${(RealityState.progress * 100).roundToInt()} %", fontSize = 14.sp)
                    LinearProgressIndicator(progress = { RealityState.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            // The measured 3D world (D93): built once per video, in the background.
            val wp = RealityState.worldProgress
            if (wp >= 0f) {
                Column {
                    Text("Building the 3D world where you watch… ${(wp * 100).roundToInt()} % of the video", fontSize = 14.sp)
                    val ms = WorldJob.msPerView
                    if (ms > 0f) Text("This device: depth ${"%.1f".format(ms / 1000f)} s a view, ${WorldJob.viewsPerMoment} of ${DepthViews.ALL.size} views a moment", fontSize = 12.sp, color = pal.muted.c())
                    // Where that time goes (D125), so a screenshot tells which part to make faster.
                    val st = WorldJob.stages
                    if (st.isNotEmpty()) Text("A view's time, ms: $st", fontSize = 11.sp, color = pal.muted.c())
                    // D106: this device is too slow to build the world as fast as the video plays; say
                    // how long the whole of it takes, and that it is kept for every replay.
                    val eta = WorldJob.etaSec
                    if (eta > 0) Text(
                        "Whole 3D world in about ${if (eta < 90) "$eta s" else "${(eta + 30) / 60} min"} at this pace. Pause to let it build " +
                            "with every view; it is saved, so the next time this video plays the whole world is there.",
                        fontSize = 12.sp, color = pal.muted.c(),
                    )
                    LinearProgressIndicator(progress = { wp }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            RealityState.world?.let { w ->
                val tiles = w.grid.tiles().size
                val things = RealityState.splatStore?.splats ?: 0L
                Text("3D world ready: ${"%.0f".format(tiles * (WorldGrid.TILE * WorldGrid.CELL) * (WorldGrid.TILE * WorldGrid.CELL))} m² of road, ${"%,d".format(things)} splats of what stands (builder ${WorldStore.BUILDER}).", fontSize = 13.sp, color = pal.muted.c())
            }
            RealityState.worldError?.let { Text("3D world not built: $it", fontSize = 13.sp, color = pal.muted.c()) }
            // D127: the world built again with every camera view, for the next replay.
            val fp = RealityState.fullProgress
            if (fp >= 0f) {
                Column {
                    val eta = WorldJob.etaSec
                    Text(
                        "Adding every camera view to the 3D world for the next replay… ${(fp * 100).roundToInt()} %" +
                            if (eta > 0) " (about ${if (eta < 90) "$eta s" else "${(eta + 30) / 60} min"})" else "",
                        fontSize = 13.sp, color = pal.muted.c(),
                    )
                    LinearProgressIndicator(progress = { fp }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            if (!gpu) {
                val why = RealityGl.failWhy
                Text(
                    if (why != null) "3D view off on this device, showing the plain video. Reason: $why"
                    else "3D view needs OpenGL ES 3; this device shows the plain video.",
                    fontSize = 13.sp, color = pal.muted.c(),
                )
            }

            // Now.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("Now", readout.describe, wide = true)
                Tile("Speed", "${abs(readout.kmh).roundToInt()} km/h${if (readout.kmh < -FootageMotion.MOVING_KMH) " back" else ""}")
                Tile("Turning", turnText(readout.yaw))
                Tile("Turned since start", degText(readout.turned))
                Tile("Picture read", "${(readout.conf * 100).roundToInt()} %")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.weight(1f)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Path from the video", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        PathView(track, track.size, readout.row, Modifier.fillMaxWidth().height(220.dp).padding(top = 6.dp))
                        Text("Green: start. Up is the way the car faced at the start.", fontSize = 12.sp, color = pal.muted.c())
                    }
                }
            }

            if (RealityState.done) {
                val phases = remember(track, track.size) { track.phases() }
                val (fwd, rev) = remember(track, track.size) { track.topSpeedsKmh() }
                val dist = remember(track, track.size) { track.distanceM() }
                Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("What the video shows", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        phases.forEach { Text(it.text(), fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp)) }
                        Text(
                            "About ${dist.roundToInt()} m driven. Top speed about ${fwd.roundToInt()} km/h forward" +
                                (if (rev > 1f) ", ${rev.roundToInt()} km/h reversing." else "."),
                            fontSize = 14.sp,
                            color = pal.muted.c(),
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }

            RealityState.info?.let { i ->
                Text(
                    "${RealityState.name} · ${i.width}×${i.height} · ${FootageTrack.clock(i.durationSec)}",
                    fontSize = 13.sp,
                    color = pal.muted.c(),
                )
            }
            Text(
                "Kite expects the 2×2 picture of a 360° camera: front top-left, rear top-right, left side bottom-left, " +
                    "right side bottom-right. Each fisheye is colour-matched, unwrapped and laid on the ground and a dome round the car, live; " +
                    "the ground, walls and sky already seen stay in memory and fill blind spots. Walls, trees and parked cars still lie on the dome, " +
                    "not yet in true 3D. Speeds are rough: good for slow town driving, not a speedometer.",
                fontSize = 13.sp,
                color = pal.muted.c(),
            )
            Box(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RealityPane(
    uri: android.net.Uri,
    pose: RealityPose,
    drone: Boolean,
    real: Boolean,
    bowl: Boolean,
    placing: ManualAlign.Rig?,
    bottomInset: Int,
    modifier: Modifier,
    playback: Playback,
    onPrepared: (Int) -> Unit,
    onError: (String) -> Unit,
) {
    Box(modifier.background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                RealityVideoView(ctx, uri, pose, onPrepared, onError).also {
                    it.carColor = carArgb()
                    it.setMask(RealityState.carMask)
                    it.setWorld(RealityState.world)
                    it.setSplats(RealityState.splatStore, RealityState.splats)
                    it.setMesh(RealityState.meshStore)
                    it.setAlignment(placing)
                    playback.gl = it
                }
            },
            update = { it.drone = drone; it.real = real; it.bowl = bowl; it.bottomInset = bottomInset },
            modifier = Modifier.fillMaxSize(),
            onRelease = { v -> if (playback.gl === v) playback.gl = null },
        )
    }
}

/**
 * What the car does now, over the picture; with the world's state while it is built.
 */
@Composable
private fun ViewLabel(readout: Readout, modifier: Modifier) {
    val built = RealityState.worldProgress
    val text = if (built in 0f..0.999f) "${readout.describe} · 3D world ${(built * 100).roundToInt()} % built" else readout.describe
    Text(text, style = mapText(14.sp), modifier = modifier.padding(start = 10.dp, top = 10.dp, end = 64.dp))
}

/** Four corner marks: open full screen ([expand]) or close it. Drawn, so no icon library is needed. */
/** Turns the real view to one of the four ways round the car. */
@Composable
private fun LookButtons(playback: Playback, modifier: Modifier) {
    Row(modifier.clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.45f))) {
        for ((label, yaw) in listOf("Front" to 0f, "Left" to -90f, "Right" to 90f, "Back" to 180f)) {
            Text(
                label,
                fontSize = 14.sp,
                color = Color.White,
                modifier = Modifier.clickable { playback.gl?.lookTo(yaw) }.padding(horizontal = 10.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun CornerButton(expand: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val label = if (expand) "Full screen" else "Leave full screen"
    IconButton(
        onClick = onClick,
        modifier = modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.45f)).semantics { contentDescription = label },
    ) {
        Canvas(Modifier.width(22.dp).height(22.dp)) {
            val s = size.minDimension
            val k = s * 0.36f
            val sw = s * 0.12f
            fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                // Expand: marks point out to the corners; leave: they point in.
                val ox = if (expand) x else x + dx * k
                val oy = if (expand) y else y + dy * k
                val sx = if (expand) dx else -dx
                val sy = if (expand) dy else -dy
                drawLine(Color.White, Offset(ox, oy), Offset(ox + sx * k, oy), sw, StrokeCap.Round)
                drawLine(Color.White, Offset(ox, oy), Offset(ox, oy + sy * k), sw, StrokeCap.Round)
            }
            corner(0f, 0f, 1f, 1f)
            corner(s, 0f, -1f, 1f)
            corner(0f, s, 1f, -1f)
            corner(s, s, -1f, -1f)
        }
    }
}

/** Full screen hides the status and navigation bars; a swipe from the edge shows them for a moment. */
@Composable
private fun HideSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        var c = view.context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        val window = (c as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun VideoPane(uri: android.net.Uri, modifier: Modifier, playback: Playback, onPrepared: (Int) -> Unit, onError: (String) -> Unit) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    contentDescription = "The 360° video"
                    setOnPreparedListener { mp ->
                        mp.isLooping = false
                        playback.plainPlayer = mp
                        onPrepared(mp.duration)
                        seekTo(1)
                    }
                    setOnErrorListener { _, what, extra ->
                        AppLog.i("footage", "Video player error $what/$extra")
                        onError("This device cannot play this video ($what).")
                        true
                    }
                    setVideoURI(uri)
                    playback.plain = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { v -> v.stopPlayback(); if (playback.plain === v) { playback.plain = null; playback.plainPlayer = null } },
        )
    }
    DisposableEffect(uri) { onDispose { playback.plain?.pause() } }
}

@Composable
private fun Tile(label: String, value: String, wide: Boolean = false) {
    val pal = LocalPalette.current
    Card(colors = CardDefaults.cardColors(containerColor = pal.card.c()), modifier = Modifier.width(if (wide) 260.dp else 150.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(label, fontSize = 12.sp, color = pal.muted.c())
            Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
        }
    }
}

private fun turnText(yaw: Float): String = when {
    yaw > FootageMotion.TURN_DPS -> "${yaw.roundToInt()}°/s right"
    yaw < -FootageMotion.TURN_DPS -> "${(-yaw).roundToInt()}°/s left"
    else -> "straight"
}

private fun degText(d: Float): String = when {
    d > 1f -> "${d.roundToInt()}° right"
    d < -1f -> "${(-d).roundToInt()}° left"
    else -> "0°"
}

/** The whole path, fitted to the box, start at the green dot, the car now at the white one. */
@Composable
private fun PathView(track: FootageTrack, size: Int, row: Int, modifier: Modifier) {
    val pal = LocalPalette.current
    val accent = pal.accent.c()
    // Rebuilt only as the reading adds rows (every 25 rows), not every frame.
    val bucket = size / 25
    val pts = remember(track, bucket) {
        val n = track.size
        val step = max(1, n / 1500)
        val list = ArrayList<Offset>(n / step + 2)
        var i = 0
        while (i < n) { list += Offset(track.xAt(i), track.yAt(i)); i += step }
        if (n > 0) list += Offset(track.xAt(n - 1), track.yAt(n - 1))
        list
    }
    Canvas(modifier) {
        if (pts.isEmpty()) return@Canvas
        var minX = 0f; var maxX = 0f; var minY = 0f; var maxY = 0f
        for (p in pts) { minX = minOf(minX, p.x); maxX = maxOf(maxX, p.x); minY = minOf(minY, p.y); maxY = maxOf(maxY, p.y) }
        val span = maxOf(maxX - minX, maxY - minY, 5f)
        val scale = minOf(this.size.width, this.size.height) * 0.85f / span
        val cx = this.size.width / 2f - (minX + maxX) / 2f * scale
        val cy = this.size.height / 2f + (minY + maxY) / 2f * scale
        fun at(x: Float, y: Float) = Offset(cx + x * scale, cy - y * scale)
        val path = Path()
        pts.forEachIndexed { k, p -> val o = at(p.x, p.y); if (k == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
        drawPath(path, accent, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(DashColors.ok, radius = 6.dp.toPx(), center = at(0f, 0f))
        if (row in 0 until track.size) {
            val o = at(track.xAt(row), track.yAt(row))
            val h = track.headingAt(row) * (PI / 180.0).toFloat()
            drawLine(Color.White, o, Offset(o.x + sin(h) * 14.dp.toPx(), o.y - cos(h) * 14.dp.toPx()), strokeWidth = 3.dp.toPx())
            drawCircle(Color.White, radius = 6.dp.toPx(), center = o)
        }
    }
}

/** Which dots place the cameras: of the corrected or the fisheye picture, and how many beyond the road boxes. */
private fun placedBy(alignment: CameraAlignment): String {
    val kind = if (alignment.picture == AlignPicture.CORRECTED) "Corrected view" else "Fisheye view"
    val dots = alignment.pins.sumOf { it.size }
    return if (dots == 0) kind else "$kind, $dots added and outline ${if (dots == 1) "dot" else "dots"}"
}
