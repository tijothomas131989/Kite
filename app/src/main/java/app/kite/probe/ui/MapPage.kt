package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.data.world.WorldCore
import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import app.kite.probe.domain.model.LandCover
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.domain.usecase.Ground
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.domain.usecase.TerrainWords
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.domain.usecase.TrackBuffer
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.drive.Destination
import app.kite.probe.drive.Navigator
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.location.MapStore
import app.kite.probe.location.TrackStore
import app.kite.probe.obd.ObdManager
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.trip.Drive
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Map page, offline (plan 1.4, 3.9; real map: docs/MAP-PLAN.md, D56, D57). With a
 * map (downloaded in Settings → Maps, built in, or a file from the phone's storage) it shows the real
 * streets with the car and its track; without one, the trip on a plain grid.
 * Compass heading, GPS readings and ground height beside it. Coordinates are
 * rounded unless the user turns on "precise". Nothing here needs a tap while driving.
 */
@Composable
fun MapPage(
    /** Opens Settings → Maps (D82): the download is one tap from the map on every device. */
    onMaps: () -> Unit = {},
    statusIcons: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    var precise by rememberSaveable { mutableStateOf(false) }
    val fix = GpsMonitor.fix
    // Reading the version recomposes when GPS adds a point (demo switch, notes).
    if (TrackStore.version < 0) return
    val demoTrack = remember { TrackBuffer(120).also { TrackMath.demoLoop(it) } }
    val demo = TrackStore.track.size < 2 && ObdManager.isDemo
    val track = if (demo) demoTrack else TrackStore.track
    var headingUp by rememberSaveable { mutableStateOf(false) }
    var showBuildings by rememberSaveable { mutableStateOf(true) }
    var showTerrain by rememberSaveable { mutableStateOf(true) }
    var showSatellite by rememberSaveable { mutableStateOf(true) }
    HeadingSensorWhileShown()
    val context = LocalContext.current
    LaunchedEffect(Unit) { MapStore.ensureLoaded(context) }
    // Downloaded tiles follow the car (D57): a new 2 × 2 block loads when it moves on.
    LaunchedEffect(fix?.latitude, fix?.longitude) { fix?.let { MapStore.focus(context, it.latitude, it.longitude) } }
    // The map around the car (the 3D view and the world core use it too): readings, the demo drive.
    val pack = MapStore.pack
    val proj = remember(pack) { pack?.let { LocalProjection(it.lat0, it.lon0) } }
    // What the page draws (D91): the world outline, every downloaded tile in its place, and the
    // built-in or loaded map when it is not made of tiles.
    val installed = MapStore.installedTiles
    val basePack = pack?.takeIf { MapStore.tiles.isEmpty() }
    val baseDraw by produceState<MapDraw?>(null, basePack) { value = basePack?.let { withContext(Dispatchers.Default) { MapDraw(it) } } }
    val imageryList = MapStore.imagery
    val baseImagery by produceState<ImageryDraw?>(null, baseDraw, imageryList, p.dark) {
        val d = baseDraw
        value = if (d == null || imageryList.isEmpty()) null else withContext(Dispatchers.Default) { ImageryDraw(d, imageryList, p.dark) }
    }
    val frameAt = MapLevels.frame(installed, pack?.lat0, pack?.lon0, fix?.latitude, fix?.longitude)
    val frame = remember(frameAt[0], frameAt[1]) { LocalProjection(frameAt[0], frameAt[1]) }
    val world = MapStore.world
    val worldPaths by produceState<WorldPaths?>(null, world, frame) { value = world?.let { withContext(Dispatchers.Default) { WorldPaths(it, frame) } } }
    val scene by produceState<MapScene?>(null, frame, worldPaths, installed, baseDraw, baseImagery) {
        value = withContext(Dispatchers.Default) { MapScene(frame, worldPaths, installed, baseDraw, baseImagery) }
    }
    val epoch = MapStore.tileEpoch
    val cache = remember(installed, epoch, p.dark) { if (installed.isEmpty()) null else MapTileCache(context.applicationContext, p.dark) }
    DisposableEffect(cache) { onDispose { cache?.close() } }
    val mapDemo = rememberMapDemo(pack, demo)
    val heading = mapDemo?.let { Heading(it.heading ?: 0f, HeadingSource.DEMO) } ?: HeadingMonitor.shown(demo)
    // Where the car is, anywhere on the world: the demo car on the map, or the GPS fix.
    val carLat = mapDemo?.let { proj?.lat(it.y) } ?: fix?.latitude
    val carLon = mapDemo?.let { proj?.lon(it.x) } ?: fix?.longitude
    val car: CarOnMap? = if (carLat != null && carLon != null) {
        CarOnMap(frame.x(carLon), frame.y(carLat), mapDemo?.heading ?: heading?.degrees)
    } else null
    val ground = pack?.let { pk ->
        val g = pk.ground
        when {
            g == null || carLat == null || carLon == null -> null
            else -> Ground.heightM(g, carLat, carLon)
        }
    }
    // Terrain from the Rust world core (D58): the grade ahead while moving, the ground slope when still.
    val terrain: Pair<String, String>? = pack?.takeIf { WorldCore.grounds > 0 }?.let {
        val lat = carLat
        val lon = carLon
        val dir = mapDemo?.heading ?: fix?.takeIf { (it.speedKmh ?: 0f) >= 5f }?.bearingDeg
        when {
            lat == null || lon == null -> "Road grade" to "—"
            dir != null -> "Road ahead" to (WorldCore.gradePercent(lat, lon, dir)?.let { TerrainWords.grade(it) } ?: "—")
            else -> "Ground slope here" to (WorldCore.slope(lat, lon)?.let { TerrainWords.slope(it.percent, it.downhillDeg) } ?: "—")
        }
    }
    // Car motion and the follow camera from the Rust core (MAP-PLAN M5): one step per fix,
    // or per demo move. Off the main thread: the core may be busy loading map tiles.
    var motion by remember { mutableStateOf<WorldCore.CarMotion?>(null) }
    LaunchedEffect(demo) {
        withContext(Dispatchers.Default) { WorldCore.resetMotion() }
        motion = null
    }
    val demoAt = proj?.let { pr -> mapDemo?.let { Triple(pr.lat(it.y), pr.lon(it.x), it.heading) } }
    LaunchedEffect(demoAt) {
        val (lat, lon, dir) = demoAt ?: return@LaunchedEffect
        motion = withContext(Dispatchers.Default) {
            WorldCore.step(android.os.SystemClock.elapsedRealtime() / 1000.0, lat, lon, DEMO_MPS, dir)
        } ?: motion
    }
    LaunchedEffect(fix?.elapsedNs) {
        val f = fix ?: return@LaunchedEffect
        if (mapDemo != null) return@LaunchedEffect
        val m = withContext(Dispatchers.Default) {
            WorldCore.step(f.elapsedNs / 1e9, f.latitude, f.longitude, f.speedKmh?.let { it / 3.6f }, f.bearingDeg)
        } ?: return@LaunchedEffect
        motion = m
        MotionLog.note(m, f.elapsedNs)
    }
    // Land cover under the car, from the world core (ESA WorldCover).
    val landHere: String? = pack?.takeIf { imageryList.any { it.landCover != null } }?.let {
        if (carLat == null || carLon == null) "—" else WorldCore.landCoverAt(carLat, carLon)?.let { LandCover.name(it) } ?: "—"
    }
    // The car is on no map on the device: how far the nearest one is.
    val awayKm = if (fix == null || mapDemo != null) null else {
        val onMap = TileGrid.idAt(fix.latitude, fix.longitude) in installed || basePack?.contains(fix.latitude, fix.longitude) == true
        val near = installed.mapNotNull { TileGrid.centre(it) }.minByOrNull { TrackMath.distanceM(fix.latitude, fix.longitude, it[0], it[1]) }
            ?: basePack?.let { doubleArrayOf(it.lat0, it.lon0) }
        if (onMap || near == null) null else TrackMath.distanceM(fix.latitude, fix.longitude, near[0], near[1]) / 1000
    }
    val satHere = (cache?.let { it.version >= 0 && it.anySatellite } == true) || baseImagery?.hasSatellite == true
    val phone = LocalUiProfile.current.profile == UiProfile.PHONE
    var panel by rememberSaveable { mutableStateOf(MapPanel.NONE) }
    var held by remember { mutableStateOf<Destination?>(null) }
    held?.let { DriveHereDialog(it) { held = null } }
    // While the car is practised along a route, it is the car the map shows.
    val rehearsal = Navigator.practiceAt?.let { (lat, lon, dir) -> CarOnMap(frame.x(lon), frame.y(lat), dir) }
    // Full screen (owner, 17 Dec 2026): the map fills the page; everything else floats over it.
    // Nothing here scrolls the page: on tablets and TV it is one fixed screen.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        // Narrow phones: the five icons take the top row; the compass goes under them.
        val narrow = maxWidth < 440.dp
        // Free room for the floating buttons: the top row, and the page dots at the bottom.
        val chrome = PaddingValues(top = 64.dp, bottom = 40.dp)
        val sc = scene
        if (sc != null) {
            RealMap(
                sc, cache, rehearsal ?: car, if (demo) null else TrackStore.track, headingUp, showBuildings, showTerrain, showSatellite,
                oneFingerPan = phone, modifier = Modifier.fillMaxSize(), fullBleed = true, chrome = chrome,
                route = Navigator.path,
                onHold = { lat, lon -> if (!Drive.isMoving()) held = Destination("The spot you pressed", lat, lon) },
            )
        } else {
            TrackCanvas(track, demo, heading, headingUp, Modifier.fillMaxSize())
        }
        // Top left: compass (tap: north up or heading up), heading and speed. No box behind it (owner, 18 Dec).
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 6.dp, top = if (narrow) 54.dp else 6.dp)
                .focusRing(RoundedCornerShape(28.dp))
                .clickable(onClickLabel = if (headingUp) "Show north up" else "Turn the map with the car") { headingUp = !headingUp }
                .padding(4.dp),
        ) {
            CompassRose(heading, 48.dp)
            Column(Modifier.padding(start = 8.dp)) {
                Text(
                    heading?.let { "${HeadingRules.name16(it.degrees)} ${it.degrees.toInt()}°" } ?: "—",
                    style = mapText(18.sp, bold = true), maxLines = 1,
                )
                Text(
                    "${fix?.speedKmh?.let { "${it.toInt()} km/h" } ?: "— km/h"} · ${if (headingUp) "heading up" else "north up"}",
                    style = mapText(12.sp), maxLines = 1,
                )
            }
        }
        // Top right: layers, details, and the app's status icons (theme, OBD, GPS), bare and close together.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp),
        ) {
            BareIcon(Icons.Filled.Search, "Go to a place", on = panel == MapPanel.ROUTE) { panel = if (panel == MapPanel.ROUTE) MapPanel.NONE else MapPanel.ROUTE }
            BareIcon(KiteIcons.Layers, "Map layers", on = panel == MapPanel.LAYERS) { panel = if (panel == MapPanel.LAYERS) MapPanel.NONE else MapPanel.LAYERS }
            BareIcon(Icons.Filled.Info, "Readings and map details", on = panel == MapPanel.DETAILS) { panel = if (panel == MapPanel.DETAILS) MapPanel.NONE else MapPanel.DETAILS }
            BareIcon(KiteIcons.Download, "Download maps", on = false, onClick = onMaps)
            statusIcons()
        }
        // The next turn, in the middle below the top row.
        if (panel == MapPanel.NONE) NextTurnCard(Modifier.align(Alignment.TopCenter).padding(top = if (narrow) 110.dp else 66.dp, start = 10.dp, end = 10.dp))
        // The car is outside this map: a short note in the bottom-left corner; a tap explains.
        var awayOpen by rememberSaveable { mutableStateOf(false) }
        if (awayKm != null) {
            val km = if (awayKm >= 10) awayKm.toInt().toString() else f1(awayKm)
            MapCornerNote(
                Icons.Filled.Warning, DashColors.warn, "Off map · $km km",
                "The car is $km km from this map. Tap for more.",
                Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 66.dp),
            ) { awayOpen = true }
            if (awayOpen) {
                MapPopup("The car is off this map", onClose = { awayOpen = false }) {
                    Text("The car is $km km from the nearest map on this device.", fontSize = 15.sp)
                    Text(
                        "The world outline still shows where it is. To see its streets, download the map of that district: " +
                            "it fits in its place beside the maps you have.",
                        fontSize = 14.sp, color = p.muted.c(),
                    )
                    TextButton(onClick = { awayOpen = false; onMaps() }) { Text("Download maps") }
                }
            }
        }
        // Panels float over the map: on the left on wide screens, at the bottom on tall ones.
        val panelModifier = if (wide) {
            Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 72.dp).width(minOf(360.dp, maxWidth * 0.42f)).heightIn(max = maxHeight - 120.dp)
        } else {
            Modifier.align(Alignment.BottomCenter).padding(start = 10.dp, end = 10.dp, bottom = 44.dp).fillMaxWidth().heightIn(max = maxHeight * 0.55f)
        }
        when (panel) {
            MapPanel.NONE -> Unit
            MapPanel.ROUTE -> GlassPanel("Go to", panelModifier, { panel = MapPanel.NONE }) {
                DirectionsContent(onStarted = { panel = MapPanel.NONE }, onBack = { panel = MapPanel.NONE })
            }
            MapPanel.LAYERS -> GlassPanel("Map layers", panelModifier, { panel = MapPanel.NONE }) {
                MapFileSection(
                    pack, installed.size, showBuildings, { showBuildings = it }, showTerrain, { showTerrain = it },
                    satellite = if (satHere) showSatellite else null, onSatellite = { showSatellite = it },
                    onMaps = { panel = MapPanel.NONE; onMaps() },
                )
            }
            MapPanel.DETAILS -> GlassPanel("Readings", panelModifier, { panel = MapPanel.NONE }) {
                Stat("Heading", heading?.let { "${HeadingRules.name16(it.degrees)} ${it.degrees.toInt()}° · ${it.source.label}" } ?: "drive a little: GPS gives the heading")
                Stat("GPS speed", fix?.speedKmh?.let { "${it.toInt()} km/h" } ?: "—")
                Stat("Altitude (GPS)", fix?.altitudeM?.let { "${f0(it)} m" } ?: "—")
                if (pack?.ground != null) Stat("Ground height (map)", ground?.let { "${f0(it.toDouble())} m" } ?: "—")
                terrain?.let { (title, value) -> Stat(title, value) }
                landHere?.let { Stat("Land here", it) }
                Stat(
                    "Satellites",
                    when {
                        !GpsMonitor.running -> "GPS off"
                        fix == null -> "searching (${GpsMonitor.satellitesVisible ?: 0} seen)"
                        else -> "${GpsMonitor.satellitesUsed ?: 0} used · ±${fix.accuracyM?.toInt() ?: "?"} m"
                    },
                )
                Stat("Trip", Drive.dash?.let { "${f1(it.tripKm)} km" } ?: "—")
                Stat("Position", fix?.let { TrackMath.coordText(it.latitude, it.longitude, precise) } ?: "—")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Precise position", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = precise, onCheckedChange = { precise = it })
                }
                if (WorldCore.available) CarMotionTile(motion)
                // Navigation stays in Google Maps (or any maps app): Kite only hands over the place (D76, no Maps SDK).
                fix?.let { f ->
                    val parked = (f.speedKmh ?: 0f) < 5f
                    OutlinedButton(
                        enabled = parked,
                        onClick = {
                            val at = "${f.latitude},${f.longitude}"
                            safeStart(context, android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("geo:$at?q=$at")), "a maps app")
                        },
                    ) { Text(if (parked) "Open in Google Maps" else "Open in Google Maps (when parked)") }
                }
            }
        }
    }
}

/** Which panel floats over the full-screen map. */
private enum class MapPanel { NONE, LAYERS, DETAILS, ROUTE }

/** A see-through panel over the map with a title and a close button. Only the panel scrolls, never the page. */
@Composable
private fun GlassPanel(title: String, modifier: Modifier, onClose: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(modifier.background(p.card.c().copy(alpha = 0.86f), RoundedCornerShape(16.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            BareIcon(Icons.Filled.Close, "Close", tint = p.text.c(), size = 24.dp, onClick = onClose)
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

/** One reading in a panel: small label, value below. */
@Composable
private fun Stat(label: String, value: String) {
    val p = LocalPalette.current
    Column {
        Text(label, fontSize = 12.sp, color = p.muted.c())
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TrackCanvas(track: TrackBuffer, demo: Boolean, heading: Heading?, headingUp: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    val xy = remember(track) { FloatArray(track.capacity * 2) }
    val path = remember { Path() }
    val colors = TrackColors(p.lampOff.c(), p.accent.c(), p.needle.c())
    val turned = headingUp && heading != null
    Box(modifier.background(p.card.c()).clipToBounds()) {
        Canvas(Modifier.fillMaxSize()) {
            // Reading the version here redraws the canvas when GPS adds a point.
            if (TrackStore.version < 0) return@Canvas
            // Heading up: turn the whole picture so the car's direction points up.
            rotate(if (turned) -heading!!.degrees else 0f) { drawTrack(track, xy, path, demo, heading, colors) }
        }
        val note = when {
            demo -> "Demo track: not a real drive"
            track.size == 0 -> "Waiting for GPS. The trip draws here as you drive."
            else -> null
        }
        note?.let {
            Text(it, fontSize = 14.sp, color = p.muted.c(), modifier = Modifier.align(Alignment.Center).padding(top = 120.dp, start = 16.dp, end = 16.dp))
        }
        val step = TrackMath.gridStepM(TrackMath.spanM(track))
        Text(
            "grid ${if (step >= 1000) "${(step / 1000).toInt()} km" else "${step.toInt()} m"} · offline",
            fontSize = 12.sp, color = p.muted.c(), modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 48.dp),
        )
    }
}

private class TrackColors(val grid: Color, val line: Color, val dot: Color)

private fun DrawScope.drawTrack(track: TrackBuffer, xy: FloatArray, path: Path, demo: Boolean, heading: Heading?, c: TrackColors) {
    val pad = 24.dp.toPx()
    val view = TrackMath.project(track, xy, size.width, size.height, pad)
    // Grid: a round step in metres, drawn from the centre out, a little past the
    // edges so the corners stay covered when the picture turns.
    val stepM = TrackMath.gridStepM(TrackMath.spanM(track))
    val stepPx = (stepM * (view?.scale ?: (size.minDimension / 500f))).toFloat().coerceAtLeast(12f)
    val cx = size.width / 2
    val cy = size.height / 2
    val reach = maxOf(size.width, size.height)
    var x = cx - floor(reach / stepPx) * stepPx
    while (x < cx + reach) { drawLine(c.grid, Offset(x, cy - reach), Offset(x, cy + reach), 1f); x += stepPx }
    var y = cy - floor(reach / stepPx) * stepPx
    while (y < cy + reach) { drawLine(c.grid, Offset(cx - reach, y), Offset(cx + reach, y), 1f); y += stepPx }
    if (view == null) return
    path.reset()
    path.moveTo(xy[0], xy[1])
    for (i in 1 until track.size) path.lineTo(xy[2 * i], xy[2 * i + 1])
    if (demo) path.close()
    drawPath(path, c.line, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    val last = Offset(xy[2 * (track.size - 1)], xy[2 * (track.size - 1) + 1])
    drawCircle(c.dot, radius = 7.dp.toPx(), center = last)
    if (heading != null) {
        rotate(heading.degrees, pivot = last) {
            drawLine(c.dot, last, Offset(last.x, last.y - 24.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        }
    }
}
