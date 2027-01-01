package app.kite.probe.presentation.home

import app.kite.probe.ui.LocalDotsSpace
import app.kite.probe.ui.carArgb
import app.kite.probe.ui.OnScene
import app.kite.probe.ui.KiteIcons
import app.kite.probe.ui.HomeIcons
import app.kite.probe.ui.CarPicture
import app.kite.probe.ui.CarAngle
import app.kite.probe.ui.HaloIcon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.widthIn
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
internal enum class HomeView(val label: String, val needsCamera: Boolean) {
    MAP("3D map", false),
    CAMERAS("Fisheye", true),
    STRAIGHT("Corrected", true),
    BOWL("Bowl", true),
    CAR("My car", false),
    DIALS("Dials", false),
    ;

    val icon: ImageVector
        get() = when (this) {
            MAP -> HomeIcons.Map
            CAMERAS -> HomeIcons.Fisheye
            STRAIGHT -> HomeIcons.Grid
            BOWL -> KiteIcons.ThreeSixty
            CAR -> HomeIcons.Car
            DIALS -> HomeIcons.Dials
        }
}

/** A picture view that ran this long did not close Kite. */
private const val VIEW_SETTLE_MS = 15_000L

/** Where the fisheye view can look: all four pictures, or one camera (its index in [QuadRig.CAMS]). */
private val FISHEYE_SIDES = listOf("All" to -1, "Front" to 0, "Right" to 3, "Back" to 1, "Left" to 2)

/** Where the corrected view can look, degrees clockwise from ahead. */
private val LOOK_SIDES = listOf("Front" to 0f, "Right" to 90f, "Back" to 180f, "Left" to -90f)

/** The direction of the camera and car views, kept while the view button goes round. */
private class Sides {
    var fisheye by mutableStateOf(0)
    var look by mutableStateOf(0)

    /** The side of the car the "My car" view shows. */
    var car by mutableStateOf(CarAngle.FRONT_RIGHT.ordinal)

    fun name(view: HomeView): String? = when (view) {
        HomeView.CAMERAS -> FISHEYE_SIDES[fisheye].first
        HomeView.STRAIGHT -> LOOK_SIDES[look].first
        HomeView.CAR -> CarAngle.entries[car].label
        else -> null
    }

    fun turn(view: HomeView, by: Int) {
        if (view == HomeView.CAMERAS) fisheye = (fisheye + by).mod(FISHEYE_SIDES.size)
        if (view == HomeView.STRAIGHT) look = (look + by).mod(LOOK_SIDES.size)
        if (view == HomeView.CAR) car = (car + by).mod(CarAngle.entries.size)
    }
}

/**
 * Home on wide screens (docs/DRIVE-PLAN.md section 4, D156, D159): the chosen view behind and
 * bare icons pushed to the edges, in the theme's colours: status top right, the detail cards down
 * the left, one button on the right that goes round the views (with arrows where a view turns),
 * and the car's numbers along the bottom. No panels, no shading.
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
    val view = (chosen ?: if (realCar) HomeView.MAP else HomeView.CAR)
        .let { if ((it.needsCamera && !cameraViews) || (it == HomeView.MAP && index == null)) HomeView.DIALS else it }
    var needMap by remember { mutableStateOf(false) }
    // The car is not on the loaded map: the 3D map shows a preview drive (D81).
    LaunchedEffect(view, index != null, realCar) { WorldPreview.on = view == HomeView.MAP && !realCar }
    DisposableEffect(Unit) { onDispose { WorldPreview.on = false } }
    // Field report 30 Dec 2026: Kite closed on a picture view, then again at every start.
    DisposableEffect(view) {
        DriveSettings.viewShown(view.name)
        if (view != HomeView.CAR && view != HomeView.DIALS) DriveSettings.viewStarting(view.name)
        onDispose { DriveSettings.viewSettled() }
    }
    LaunchedEffect(view) { delay(VIEW_SETTLE_MS); DriveSettings.viewSettled() }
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
        Column(m, horizontalAlignment = Alignment.End) {
            ViewSwitcher(view, sides.name(view), enabled = !s.moving, onNext = next, onTurn = { sides.turn(view, it) })
            // Under the view button, not under its right arrow.
            val under = Modifier.padding(end = ARROW_WIDTH).width(MODE_WIDTH)
            IconTap(HomeIcons.GoTo, "Go to a place", LocalPalette.current.accent.c(), under, enabled = !s.moving, onClick = onDirections)
            if (isHome) IconTap(HomeIcons.Apps, "All apps", LocalPalette.current.accent.c(), under, enabled = !s.moving, onClick = onApps)
        }
    }

    // A camera or the map behind: draw in colours made for a picture.
    val scene = view != HomeView.DIALS && view != HomeView.CAR
    OnScene(scene) {
        val p = LocalPalette.current
        val info = remember { WorldInfo() }
        var camera by remember { mutableStateOf<RealityVideoView?>(null) }
        LaunchedEffect(camera, sides.look) { camera?.lookTo(LOOK_SIDES[sides.look].second) }
        // The page dots float over the bottom edge: the icons keep above them, the picture does not.
        val dots = LocalDotsSpace.current
        BoxWithConstraints(Modifier.fillMaxSize().then(if (scene) Modifier.background(p.background.c()) else Modifier)) {
            val z = homeSizes(maxWidth, maxHeight - dots)
            val h = maxHeight
            val edge = 2.dp
            if (view == HomeView.DIALS) {
                Column(Modifier.fillMaxSize().padding(start = edge, top = edge, end = edge, bottom = edge + dots)) {
                    StatusBar(s, z.status, onTheme, onObd, onGps, warnings, extra = record)
                    Spacer(Modifier.height(z.gap))
                    Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        SideRail(z.rail, onCard)
                        DialGauge(
                            value = s.speed, min = 0.0, max = 180.0, step = 20.0,
                            label = s.speedFrom?.let { "speed ($it)" } ?: "speed",
                            valueText = s.speedText, unit = "km/h", size = z.gauge,
                        )
                        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = z.gap), horizontalAlignment = Alignment.CenterHorizontally) {
                            CarPicture(CarAngle.FRONT_RIGHT, Drive.profile.colourHex, Modifier.fillMaxWidth().weight(0.42f))
                            MiddleColumn(s.readings, Modifier.weight(0.58f).fillMaxWidth())
                        }
                        DialGauge(
                            value = s.rpm, min = 0.0, max = s.rpmMax, step = 1000.0, label = "engine",
                            valueText = s.rpmText, unit = "rpm", size = z.gauge, redFrom = s.redline,
                            tickLabel = { (it / 1000).toInt().toString() },
                            secondary = if (s.engineRunning) null else "engine off",
                        )
                        Spacer(Modifier.width(SWITCHER_WIDTH))
                    }
                }
                switcher(Modifier.align(Alignment.TopEnd).padding(top = z.status + z.gap, end = edge))
                NextTurnCard(Modifier.align(Alignment.TopCenter).padding(top = z.status + z.gap), bare = true)
            } else {
                val left = edge + z.rail
                // The strip's dials, speed and four readings have to fit across the screen.
                val strip = minOf(((h - dots) * 0.23f).coerceIn(96.dp, 200.dp), (maxWidth - edge * 2) / 6.6f).coerceAtLeast(72.dp)
                val top = edge + z.status
                val bottom = edge + strip + dots
                if (view == HomeView.MAP && index != null) {
                    MapScene(index, info, h, top, bottom)
                } else if (view == HomeView.CAR) {
                    Box(Modifier.fillMaxSize().padding(start = left, end = SWITCHER_WIDTH * 0.6f, top = top, bottom = bottom - strip * 0.2f), contentAlignment = Alignment.Center) {
                        CarPicture(CarAngle.entries[sides.car], Drive.profile.colourHex, Modifier.fillMaxSize())
                    }
                } else {
                    // Behind everything, like the map: no bars round the icons.
                    LiveCameraView(
                        view, { camera = it }, Modifier.fillMaxSize(),
                        fisheyeSide = FISHEYE_SIDES[sides.fisheye].second,
                        fill = true, coveredLeft = left, coveredBottom = bottom,
                    )
                }
                Column(Modifier.fillMaxSize().padding(start = edge, top = edge, end = edge, bottom = edge + dots)) {
                    StatusBar(s, z.status, onTheme, onObd, onGps, warnings, extra = record)
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        SideRail(z.rail, onCard)
                        Column(Modifier.weight(1f).fillMaxHeight().padding(start = z.gap)) {
                            NextTurnCard(Modifier.align(Alignment.CenterHorizontally), bare = true)
                            if (view == HomeView.MAP && Navigator.phase == Navigator.Phase.OFF) {
                                Signs(info, s, (h * 0.1f).coerceIn(40.dp, 68.dp), Modifier.fillMaxWidth())
                                if (WorldPreview.on) PreviewNote(Modifier.align(Alignment.CenterHorizontally).padding(top = z.gap))
                            }
                        }
                    }
                    Strip(s, strip)
                }
                switcher(Modifier.align(Alignment.TopEnd).padding(top = top + z.gap, end = edge))
            }
        }
    }
}

/** The one button for the view: each tap shows the next; where a view turns, the arrows turn it. */
@Composable
private fun ViewSwitcher(view: HomeView, direction: String?, enabled: Boolean, onNext: () -> Unit, onTurn: (Int) -> Unit) {
    val p = LocalPalette.current
    // The direction is named for a moment after a turn, then the icon stands alone.
    var shown by remember { mutableStateOf<String?>(null) }
    var before by remember { mutableStateOf(view to direction) }
    LaunchedEffect(view, direction) {
        if (before != view to direction) {
            before = view to direction
            shown = direction ?: view.label
            delay(2500)
        }
        shown = null
    }
    // The arrows keep their places when hidden, so the button does not move under the finger.
    Column(Modifier.width(SWITCHER_WIDTH), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (direction != null) IconTap(HomeIcons.Left, "Turn the view left", p.text.c(), Modifier.width(ARROW_WIDTH).heightIn(min = 56.dp), ARROW_WIDTH) { onTurn(-1) }
            else Spacer(Modifier.width(ARROW_WIDTH))
            IconTap(
                view.icon, "View: ${view.label}${direction?.let { ", $it" } ?: ""}. Tap for the next view", p.accent.c(),
                Modifier.width(MODE_WIDTH).heightIn(min = 56.dp), 36.dp, enabled = enabled, onClick = onNext,
            )
            if (direction != null) IconTap(HomeIcons.Right, "Turn the view right", p.text.c(), Modifier.width(ARROW_WIDTH).heightIn(min = 56.dp), ARROW_WIDTH) { onTurn(1) }
            else Spacer(Modifier.width(ARROW_WIDTH))
        }
        Text(shown ?: "", fontSize = textSize(12.dp), maxLines = 1, softWrap = false, color = p.text.c())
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

/** Recording state on the status bar: a red dot and the time; opens the Recording page. */
@Composable
private fun RecordChip(size: TextUnit, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val recording = RecorderService.recording
    val problem = !recording && RecorderService.problem != null
    val side = with(LocalDensity.current) { size.toDp() } * 1.25f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .then(if (enabled) Modifier.focusRing().clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 5.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = when {
                    recording -> "Recording. Open recording settings"
                    problem -> "Recording problem. Open recording settings"
                    else -> "Not recording. Open recording settings"
                }
            },
    ) {
        HaloIcon(
            if (recording) HomeIcons.Record else HomeIcons.NotRecording,
            if (recording) p.bad.c() else if (problem) p.warn.c() else p.muted.c(),
            side,
        )
        if (recording) Text(recordingClock(), fontSize = size, color = p.text.c(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 3.dp))
    }
}

/**
 * The live picture of the car's camera as the recorded views draw it. For the straight and bowl
 * views the car's movement comes from GPS or OBD speed and the GPS direction. [fill] has the
 * picture cover its whole area; [coveredLeft] and [coveredBottom] are what icons lie over, so the
 * small picture inside it keeps clear of them.
 */
@Composable
internal fun LiveCameraView(
    view: HomeView,
    onView: (RealityVideoView?) -> Unit,
    modifier: Modifier,
    fisheyeSide: Int = -1,
    fill: Boolean = false,
    coveredLeft: Dp = 0.dp,
    coveredBottom: Dp = 0.dp,
) {
    val context = LocalContext.current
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
        val (leftPx, bottomPx) = with(LocalDensity.current) { coveredLeft.roundToPx() to coveredBottom.roundToPx() }
        AndroidView(
            factory = { ctx: Context -> RealityVideoView(ctx, null, pose, {}, {}).also { currentOnView(it) } },
            modifier = Modifier.fillMaxSize(),
            update = {
                it.drone = view != HomeView.CAMERAS
                it.real = view == HomeView.STRAIGHT
                it.bowl = true
                it.carColor = carArgb()
                // Cutting one camera out only makes sense for the four-picture camera.
                it.rawCam = if (DriveSettings.cameraIsQuad) fisheyeSide else -1
                it.fill = fill
                it.leftInset = leftPx
                it.bottomInset = bottomPx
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
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp).widthIn(max = 320.dp),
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
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconTap(KiteIcons.ThreeSixty, "3D test", p.accent.c(), onClick = onReality)
            ViewSwitcher(
                view, sides.name(view), enabled = true,
                onNext = { view = round[(round.indexOf(view) + 1) % round.size] },
                onTurn = { sides.turn(view, it) },
            )
            IconTap(Icons.Filled.Close, "Close", p.accent.c(), onClick = onClose)
        }
    }
}
