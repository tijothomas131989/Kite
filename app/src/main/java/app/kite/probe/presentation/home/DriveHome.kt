package app.kite.probe.presentation.home

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.drive.CameraHub
import app.kite.probe.drive.DriveSettings
import app.kite.probe.drive.HomeMode
import app.kite.probe.drive.Navigator
import app.kite.probe.drive.RecorderService
import app.kite.probe.location.GpsMonitor
import app.kite.probe.trip.Drive
import app.kite.probe.ui.DialGauge
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.NextTurnCard
import app.kite.probe.ui.Perms
import app.kite.probe.ui.RealityGl
import app.kite.probe.ui.RealityPose
import app.kite.probe.ui.RealityVideoView
import app.kite.probe.ui.WorldFollow
import app.kite.probe.ui.WorldInfo
import app.kite.probe.ui.WorldPreview
import app.kite.probe.ui.WorldView
import app.kite.probe.ui.c
import app.kite.probe.ui.focusRing
import app.kite.probe.ui.hasCameraHardware
import app.kite.probe.ui.recordingClock
import app.kite.probe.ui.rememberWorldIndex
import app.kite.probe.ui.worldDemoCar
import app.kite.probe.ui.worldHasCar
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/** What Home shows behind its gauges; each tap on the view button shows the next one. */
internal enum class HomeView(val label: String, val icon: String, val needsCamera: Boolean) {
    MAP("3D map", "🗺", false),
    CAMERAS("Fisheye", "📷", true),
    STRAIGHT("Corrected", "🎥", true),
    BOWL("Bowl", "🥣", true),
    DIALS("Dials", "⏱", false),
}

/** Where the fisheye view can look: all four pictures, or one camera (its index in [QuadRig.CAMS]). */
private val FISHEYE_SIDES = listOf("All" to -1, "Front" to 0, "Right" to 3, "Back" to 1, "Left" to 2)

/** Where the corrected view can look, degrees clockwise from ahead. */
private val LOOK_SIDES = listOf("Front" to 0f, "Right" to 90f, "Back" to 180f, "Left" to -90f)

/** The camera views' direction, kept while the view button goes round. */
private class Sides {
    var fisheye by mutableStateOf(0)
    var look by mutableStateOf(0)

    fun name(view: HomeView): String? = when (view) {
        HomeView.CAMERAS -> FISHEYE_SIDES[fisheye].first
        HomeView.STRAIGHT -> LOOK_SIDES[look].first
        else -> null
    }

    fun turn(view: HomeView, by: Int) {
        if (view == HomeView.CAMERAS) fisheye = (fisheye + by).mod(FISHEYE_SIDES.size)
        if (view == HomeView.STRAIGHT) look = (look + by).mod(LOOK_SIDES.size)
    }
}

/**
 * Home on wide screens (docs/DRIVE-PLAN.md section 4, D156): the chosen view behind, the car's
 * numbers on it, the detail cards in a column on the left, and one button on the right that goes
 * round the views; the camera views have an arrow on each side of it to change direction.
 */
@Composable
internal fun TabletHomeContent(
    s: HomeUiState,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    onLamp: (LampKind) -> Unit,
    onMaps: () -> Unit,
    onReality: () -> Unit,
    onApps: () -> Unit,
    onRecording: () -> Unit,
    onDirections: () -> Unit,
    onCard: (HomeCard) -> Unit,
) {
    val context = LocalContext.current
    DriveSettings.load(context)
    val index = rememberWorldIndex()
    val realCar = worldHasCar(index, worldDemoCar())
    val cameraViews = remember { hasCameraHardware(context) && RealityGl.supported(context) }
    val chosen = DriveSettings.homeView?.let { name -> HomeView.entries.firstOrNull { it.name == name } }
    val view = (chosen ?: if (realCar) HomeView.MAP else HomeView.DIALS)
        .let { if ((it.needsCamera && !cameraViews) || (it == HomeView.MAP && index == null)) HomeView.DIALS else it }
    var needMap by remember { mutableStateOf(false) }
    // The car is not on the loaded map: the 3D map shows a preview drive (D81).
    LaunchedEffect(view, index != null, realCar) { WorldPreview.on = view == HomeView.MAP && !realCar }
    DisposableEffect(Unit) { onDispose { WorldPreview.on = false } }
    val round = HomeView.entries.filter { !it.needsCamera || cameraViews }
    val after = { v: HomeView -> round[(round.indexOf(v) + 1) % round.size] }
    val next: () -> Unit = {
        val v = after(view)
        if (v == HomeView.MAP && index == null) needMap = true else DriveSettings.updateHomeView(v.name)
    }
    if (needMap) {
        // Without a map the button goes on to the view after the map one.
        NeedMapDialog(
            onDismiss = { needMap = false; DriveSettings.updateHomeView(after(HomeView.MAP).name) },
            onMaps = { needMap = false; onMaps() },
            onReality = { needMap = false; onReality() },
        )
    }
    val isHome = remember { HomeMode.isHome(context) }
    val sides = remember { Sides() }
    val record: @Composable (TextUnit) -> Unit = { size -> RecordChip(size, enabled = !s.moving, onClick = onRecording) }
    val warnings = { onLamp(worstLamp(s.lamps)) }
    val switcher: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
            ViewSwitcher(view, sides.name(view), enabled = !s.moving, onNext = next, onTurn = { sides.turn(view, it) })
            // Under the view button, not under its right arrow.
            val under = Modifier.padding(end = ARROW_WIDTH + 6.dp).width(MODE_WIDTH)
            SmallButton("🔍 Go to", enabled = !s.moving, onDirections, under)
            if (isHome) SmallButton("All apps", enabled = !s.moving, onApps, under)
        }
    }

    if (view == HomeView.DIALS) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val z = homeSizes(maxWidth, maxHeight)
            Column(Modifier.fillMaxSize().padding(horizontal = z.gap * 1.5f, vertical = z.gap)) {
                StatusBar(s, z.status, onTheme, onObd, onGps, warnings, extra = record)
                Spacer(Modifier.height(z.gap))
                Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    SideRail(z.rail, onCard)
                    DialGauge(
                        value = s.speed, min = 0.0, max = 180.0, step = 20.0,
                        label = s.speedFrom?.let { "speed ($it)" } ?: "speed",
                        valueText = s.speedText, unit = "km/h", size = z.gauge,
                    )
                    MiddleColumn(s.readings, Modifier.weight(1f).fillMaxHeight().padding(horizontal = z.gap * 2))
                    DialGauge(
                        value = s.rpm, min = 0.0, max = s.rpmMax, step = 1000.0, label = "engine",
                        valueText = s.rpmText, unit = "rpm", size = z.gauge, redFrom = s.redline,
                        tickLabel = { (it / 1000).toInt().toString() },
                        secondary = if (s.engineRunning) null else "engine off",
                    )
                    Spacer(Modifier.width(SWITCHER_WIDTH))
                }
            }
            switcher(Modifier.align(Alignment.TopEnd).padding(top = z.status + z.gap * 2, end = z.gap))
            NextTurnCard(Modifier.align(Alignment.TopCenter).padding(top = z.status + z.gap * 2))
        }
        return
    }

    val p = LocalPalette.current
    val info = remember { WorldInfo() }
    var camera by remember { mutableStateOf<RealityVideoView?>(null) }
    LaunchedEffect(camera, sides.look) { camera?.lookTo(LOOK_SIDES[sides.look].second) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val z = homeSizes(maxWidth, maxHeight)
        val h = maxHeight
        val left = z.gap * 1.5f + z.rail + z.gap
        // The strip's dials, speed and four readings have to fit beside the card column.
        val strip = minOf((h * 0.23f).coerceIn(104.dp, 210.dp), (maxWidth - left - z.gap * 1.5f) / 7.2f).coerceAtLeast(80.dp)
        val top = z.gap + z.status
        val bottom = z.gap + strip
        if (view == HomeView.MAP && index != null) {
            MapScene(index, info, h, top, bottom)
        } else {
            // The camera's picture sits between the status bar and the numbers, so none of it is hidden.
            LiveCameraView(
                view, { camera = it },
                Modifier.fillMaxSize().padding(start = left, top = top, bottom = bottom - strip * 0.35f),
                fisheyeSide = FISHEYE_SIDES[sides.fisheye].second,
            )
        }
        val bg = p.background.c()
        Box(
            Modifier.fillMaxWidth().height(top + z.gap * 3)
                .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.85f), bg.copy(alpha = 0.45f), Color.Transparent))),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottom + 28.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, bg.copy(alpha = 0.72f), bg.copy(alpha = 0.94f)))),
        )
        Column(Modifier.fillMaxSize().padding(horizontal = z.gap * 1.5f, vertical = z.gap)) {
            StatusBar(s, z.status, onTheme, onObd, onGps, warnings, extra = record)
            Row(Modifier.fillMaxWidth().weight(1f).padding(top = z.gap)) {
                SideRail(z.rail, onCard)
                Column(Modifier.weight(1f).fillMaxHeight().padding(start = z.gap)) {
                    NextTurnCard(Modifier.align(Alignment.CenterHorizontally))
                    if (view == HomeView.MAP && Navigator.phase == Navigator.Phase.OFF) {
                        Signs(info, s, (h * 0.1f).coerceIn(40.dp, 68.dp), Modifier.fillMaxWidth())
                        if (WorldPreview.on) PreviewNote(Modifier.align(Alignment.CenterHorizontally).padding(top = z.gap))
                    }
                    Spacer(Modifier.weight(1f))
                    Strip(s, strip)
                }
            }
        }
        switcher(Modifier.align(Alignment.TopEnd).padding(top = top + z.gap, end = z.gap))
    }
}

/** The one button for the view: each tap shows the next; in the camera views the arrows turn it. */
@Composable
private fun ViewSwitcher(view: HomeView, direction: String?, enabled: Boolean, onNext: () -> Unit, onTurn: (Int) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    // The arrows keep their places when hidden, so the button does not move under the finger.
    Row(Modifier.width(SWITCHER_WIDTH), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (direction != null) Arrow("‹", "Turn the camera view left") { onTurn(-1) } else Spacer(Modifier.width(ARROW_WIDTH))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .width(MODE_WIDTH)
                .heightIn(min = 62.dp)
                .background(p.card.c().copy(alpha = 0.88f), shape)
                .then(if (enabled) Modifier.focusRing(shape).clickable(onClick = onNext) else Modifier)
                .border(1.dp, if (enabled) p.accent.c() else p.muted.c(), shape)
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "View: ${view.label}${direction?.let { ", $it" } ?: ""}. Tap for the next view"
                },
        ) {
            val color = if (enabled) p.text.c() else p.muted.c()
            Text(view.icon, fontSize = textSize(22.dp), maxLines = 1)
            Text(view.label, fontSize = textSize(13.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, color = color)
            direction?.let { Text(it, fontSize = textSize(12.dp), maxLines = 1, softWrap = false, color = p.accent.c()) }
        }
        if (direction != null) Arrow("›", "Turn the camera view right") { onTurn(1) } else Spacer(Modifier.width(ARROW_WIDTH))
    }
}

@Composable
private fun Arrow(mark: String, says: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(14.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(ARROW_WIDTH)
            .heightIn(min = 62.dp)
            .background(p.card.c().copy(alpha = 0.88f), shape)
            .focusRing(shape)
            .clickable(onClick = onClick)
            .border(1.dp, p.accent.c(), shape)
            .semantics { contentDescription = says },
    ) {
        Text(mark, fontSize = textSize(30.dp), fontWeight = FontWeight.Bold, color = p.text.c(), maxLines = 1)
    }
}

@Composable
private fun SmallButton(label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .background(p.card.c().copy(alpha = 0.85f), shape)
            .then(if (enabled) Modifier.focusRing(shape).clickable(onClick = onClick) else Modifier)
            .border(1.dp, if (enabled) p.accent.c() else p.muted.c(), shape)
            .padding(horizontal = 4.dp),
    ) {
        Text(label, fontSize = textSize(13.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, color = if (enabled) p.text.c() else p.muted.c())
    }
}

@Composable
private fun MapScene(index: WorldIndex, info: WorldInfo, height: Dp, top: Dp, bottom: Dp) {
    // The car's wheels just above the strip, the horizon about a third of the way down the free part.
    val carFrac = ((height - bottom) / height - 0.075f).coerceIn(0.4f, 0.8f)
    val horizonFrac = ((top + (height - bottom - top) * 0.30f) / height).coerceIn(0.12f, carFrac - 0.15f)
    // A practice drive along the route moves the car of the view too.
    val follow = remember { WorldFollow() }
    val at = Navigator.practiceAt
    if (at != null) {
        follow.x = index.proj.x(at.second)
        follow.y = index.proj.y(at.first)
        follow.heading = at.third
        follow.set = true
    }
    WorldView(index, info, Modifier.fillMaxSize(), horizonFrac, carFrac, if (at != null) follow else null, Navigator.path)
}

/** Buttons at least 48 dp high, the chosen one filled and marked. */
@Composable
internal fun ViewButtons(buttons: List<Triple<String, Boolean, () -> Unit>>, columns: Int, enabled: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in buttons.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, chosen, onClick) in row) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .background(if (chosen) p.accent.c() else p.card.c().copy(alpha = 0.85f), shape)
                            .then(if (enabled) Modifier.focusRing(shape).clickable(onClick = onClick) else Modifier)
                            .border(1.dp, if (enabled) p.accent.c() else p.muted.c(), shape)
                            .padding(horizontal = 4.dp)
                            .semantics { contentDescription = if (chosen) "$label, shown now" else label },
                    ) {
                        Text(
                            label, fontSize = textSize(14.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            color = if (chosen) p.background.c() else if (enabled) p.text.c() else p.muted.c(),
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Recording state in words on the status bar; opens the Recording page. */
@Composable
private fun RecordChip(size: TextUnit, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val recording = RecorderService.recording
    val text = when {
        recording -> "● REC ${recordingClock()}"
        RecorderService.problem != null -> "REC problem"
        else -> "REC off"
    }
    Text(
        text,
        fontSize = size, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        color = if (recording) Color.White else p.muted.c(),
        modifier = Modifier
            .padding(start = 8.dp)
            .background(if (recording) Color(0xFFB3261E) else Color.Transparent, RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.focusRing(RoundedCornerShape(8.dp)).clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics { contentDescription = if (recording) "Recording. Open recording settings" else "Not recording. Open recording settings" },
    )
}

/**
 * The live picture of the car's camera as the recorded views draw it. For the straight and bowl
 * views the car's movement comes from GPS or OBD speed and the GPS direction.
 */
@Composable
internal fun LiveCameraView(view: HomeView, onView: (RealityVideoView?) -> Unit, modifier: Modifier, fisheyeSide: Int = -1) {
    val context = LocalContext.current
    val p = LocalPalette.current
    var allowed by remember { mutableStateOf(Perms.granted(context, Perms.CAMERA)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = Perms.granted(context, Perms.CAMERA) }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (!allowed) {
            Button(onClick = { permission.launch(Perms.CAMERA) }) { Text("Allow the camera") }
            return@Box
        }
        val pose = remember { RealityPose() }
        LivePose(pose)
        val currentOnView by rememberUpdatedState(onView)
        DisposableEffect(Unit) { onDispose { currentOnView(null) } }
        AndroidView(
            factory = { ctx: Context -> RealityVideoView(ctx, null, pose, {}, {}).also { currentOnView(it) } },
            modifier = Modifier.fillMaxSize(),
            update = {
                it.drone = view != HomeView.CAMERAS
                it.real = view == HomeView.STRAIGHT
                it.bowl = true
                // Cutting one camera out only makes sense for the four-picture camera.
                it.rawCam = if (DriveSettings.cameraIsQuad) fisheyeSide else -1
            },
        )
        val note = when {
            CameraHub.state != CameraHub.State.LIVE -> CameraHub.problem ?: "Starting the camera…"
            view != HomeView.CAMERAS && !DriveSettings.cameraIsQuad -> "This view needs the car's 360 camera. Find it under Settings, Recording."
            view == HomeView.CAMERAS && fisheyeSide >= 0 && !DriveSettings.cameraIsQuad -> "Front, right, back and left need the car's 360 camera."
            else -> null
        }
        note?.let {
            Text(
                it, fontSize = textSize(14.dp), color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).background(p.background.c().copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(10.dp),
            )
        }
    }
}

/** Moves [pose] as the car moves: speed from the car (else GPS), direction from GPS while rolling. */
@Composable
private fun LivePose(pose: RealityPose) {
    LaunchedEffect(pose) {
        val start = System.nanoTime()
        var last = start
        while (true) {
            delay(50)
            val now = System.nanoTime()
            val dt = ((now - last) / 1e9f).coerceAtMost(0.5f)
            last = now
            val kmh = Drive.dash?.speedObd ?: GpsMonitor.freshSpeedKmh() ?: 0.0
            val bearing = GpsMonitor.fix?.bearingDeg
            if (bearing != null && kmh > 5) pose.heading = bearing
            val metres = (kmh / 3.6).toFloat() * dt
            val rad = Math.toRadians(pose.heading.toDouble())
            pose.x += metres * sin(rad).toFloat()
            pose.y += metres * cos(rad).toFloat()
            pose.timeSec = (now - start) / 1e9f
            pose.set = true
        }
    }
}

/** Phones (D81): the camera views full screen over Home, with their buttons under the picture. */
@Composable
internal fun PhoneCameras(onClose: () -> Unit, onReality: () -> Unit) {
    val p = LocalPalette.current
    DriveSettings.load(LocalContext.current)
    var view by remember { mutableStateOf(HomeView.CAMERAS) }
    var camera by remember { mutableStateOf<RealityVideoView?>(null) }
    val sides = remember { Sides() }
    val round = listOf(HomeView.CAMERAS, HomeView.STRAIGHT, HomeView.BOWL)
    LaunchedEffect(camera, sides.look) { camera?.lookTo(LOOK_SIDES[sides.look].second) }
    BackHandler(onBack = onClose)
    Column(
        Modifier.fillMaxSize().background(p.background.c()).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LiveCameraView(view, { camera = it }, Modifier.fillMaxWidth().weight(1f), fisheyeSide = FISHEYE_SIDES[sides.fisheye].second)
        ViewSwitcher(
            view, sides.name(view), enabled = true,
            onNext = { view = round[(round.indexOf(view) + 1) % round.size] },
            onTurn = { sides.turn(view, it) },
        )
        ViewButtons(listOf(Triple("3D test", false, onReality), Triple("Close", false, onClose)), columns = 2, enabled = true, Modifier.fillMaxWidth())
    }
}
