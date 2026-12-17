package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.domain.usecase.Ground
import app.kite.probe.domain.usecase.TerrainWords
import app.kite.probe.domain.model.LandCover
import app.kite.probe.data.world.WorldCore
import app.kite.probe.location.MapStore
import app.kite.probe.presentation.profile.LocalUiProfile
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.TrackBuffer
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.location.TrackStore
import app.kite.probe.obd.ObdManager
import app.kite.probe.trip.Drive
import kotlin.math.floor

/**
 * The Map page, offline (plan 1.4, 3.9; real map: docs/MAP-PLAN.md, D56, D57). With a
 * map (downloaded in Settings → Maps, built in, or a file from the phone's storage) it shows the real
 * streets with the car and its track; without one, the trip on a plain grid.
 * Compass heading, GPS readings and ground height beside it. Coordinates are
 * rounded unless the user turns on "precise". Nothing here needs a tap while driving.
 */
@Composable
fun MapPage() {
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
    val pack = MapStore.pack
    // Paths and hill shading for the map, made off the main thread once per map file.
    val draw by produceState<MapDraw?>(null, pack) { value = pack?.let { withContext(Dispatchers.Default) { MapDraw(it) } } }
    // Satellite pictures and land cover of the tiles (MAP-PLAN M4), made off the main thread.
    val imageryList = MapStore.imagery
    val imagery by produceState<ImageryDraw?>(null, draw, imageryList, p.dark) {
        val d = draw
        value = if (d == null || imageryList.isEmpty()) null else withContext(Dispatchers.Default) { ImageryDraw(d, imageryList, p.dark) }
    }
    val mapDemo = rememberMapDemo(draw, demo)
    val heading = mapDemo?.let { Heading(it.heading ?: 0f, HeadingSource.DEMO) } ?: HeadingMonitor.shown(demo)
    val car: CarOnMap? = when {
        mapDemo != null -> mapDemo
        draw != null && fix != null && draw!!.pack.contains(fix.latitude, fix.longitude) ->
            CarOnMap(draw!!.proj.x(fix.longitude), draw!!.proj.y(fix.latitude), heading?.degrees)
        else -> null
    }
    val ground = draw?.let { d ->
        val g = d.pack.ground
        when {
            g == null -> null
            mapDemo != null -> Ground.heightM(g, d.proj.lat(mapDemo.y), d.proj.lon(mapDemo.x))
            fix != null -> Ground.heightM(g, fix.latitude, fix.longitude)
            else -> null
        }
    }
    // Terrain from the Rust world core (D58): the grade ahead while moving, the ground slope when still.
    val terrain: Pair<String, String>? = draw?.takeIf { WorldCore.grounds > 0 }?.let { d ->
        val lat = mapDemo?.let { d.proj.lat(it.y) } ?: fix?.latitude
        val lon = mapDemo?.let { d.proj.lon(it.x) } ?: fix?.longitude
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
    val demoAt = draw?.let { d -> mapDemo?.let { Triple(d.proj.lat(it.y), d.proj.lon(it.x), it.heading) } }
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
    val landHere: String? = draw?.takeIf { imagery?.hasLand == true }?.let { d ->
        val lat = mapDemo?.let { d.proj.lat(it.y) } ?: fix?.latitude
        val lon = mapDemo?.let { d.proj.lon(it.x) } ?: fix?.longitude
        if (lat == null || lon == null) "—" else WorldCore.landCoverAt(lat, lon)?.let { LandCover.name(it) } ?: "—"
    }
    val awayKm = draw?.let { d ->
        if (fix == null || car != null) null
        else TrackMath.distanceM(fix.latitude, fix.longitude, d.pack.lat0, d.pack.lon0) / 1000
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
        val wide = maxWidth > maxHeight
        val trackHeight = maxHeight * 0.55f
        val readings: @Composable (Modifier) -> Unit = { m ->
            Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CompassRose(heading, 96.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("Heading", fontSize = 13.sp, color = p.muted.c())
                        Text(
                            heading?.let { "${HeadingRules.name16(it.degrees)} ${it.degrees.toInt()}°" } ?: "—",
                            fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        )
                        Text(
                            heading?.let { "going ${HeadingRules.words(it.degrees)} · ${it.source.label}" } ?: "drive a little: GPS gives the heading",
                            fontSize = 13.sp, color = p.muted.c(),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                    Text("Heading up (track turns with the car)", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = headingUp, onCheckedChange = { headingUp = it })
                }
                Tile("GPS speed", fix?.speedKmh?.let { "${it.toInt()} km/h" } ?: "—", Modifier.fillMaxWidth())
                Tile("Altitude (GPS)", fix?.altitudeM?.let { "${f0(it)} m" } ?: "—", Modifier.fillMaxWidth())
                if (draw?.pack?.ground != null) {
                    Tile("Ground height (map)", ground?.let { "${f0(it.toDouble())} m" } ?: "—", Modifier.fillMaxWidth())
                }
                terrain?.let { (title, value) -> Tile(title, value, Modifier.fillMaxWidth()) }
                landHere?.let { Tile("Land here", it, Modifier.fillMaxWidth()) }
                if (WorldCore.available) CarMotionTile(motion)
                Tile(
                    "Satellites",
                    when {
                        !GpsMonitor.running -> "GPS off"
                        fix == null -> "searching (${GpsMonitor.satellitesVisible ?: 0} seen)"
                        else -> "${GpsMonitor.satellitesUsed ?: 0} used · ±${fix.accuracyM?.toInt() ?: "?"} m"
                    },
                    Modifier.fillMaxWidth(),
                )
                Tile("Trip", Drive.dash?.let { "${f1(it.tripKm)} km" } ?: "—", Modifier.fillMaxWidth())
                Text("Position", fontSize = 13.sp, color = p.muted.c(), modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                Text(
                    fix?.let { TrackMath.coordText(it.latitude, it.longitude, precise) } ?: "—",
                    fontSize = 17.sp, modifier = Modifier.padding(start = 8.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                    Text("Precise", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = precise, onCheckedChange = { precise = it })
                }
                MapFileSection(
                    draw?.pack, showBuildings, { showBuildings = it }, showTerrain, { showTerrain = it },
                    satellite = if (imagery?.hasSatellite == true) showSatellite else null, onSatellite = { showSatellite = it },
                )
            }
        }
        val phone = LocalUiProfile.current.profile == UiProfile.PHONE
        val mapView: @Composable (Modifier) -> Unit = { m ->
            val d = draw
            if (d != null) {
                Box(m) {
                    RealMap(
                        d, car, if (demo) null else TrackStore.track, headingUp, showBuildings, showTerrain,
                        imagery, showSatellite,
                        oneFingerPan = phone, modifier = Modifier.fillMaxSize(),
                    )
                    awayKm?.let { km ->
                        Text(
                            "The car is ${if (km >= 10) km.toInt().toString() else f1(km)} km from this map (${d.pack.name})",
                            fontSize = 14.sp, color = p.text.c(),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp)
                                .background(p.card.c().copy(alpha = 0.9f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            } else {
                TrackCanvas(track, demo, heading, headingUp, m)
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                mapView(Modifier.weight(1.7f).fillMaxHeight())
                readings(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                mapView(Modifier.fillMaxWidth().height(trackHeight))
                readings(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun TrackCanvas(track: TrackBuffer, demo: Boolean, heading: Heading?, headingUp: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    val xy = remember(track) { FloatArray(track.capacity * 2) }
    val path = remember { Path() }
    val colors = TrackColors(p.lampOff.c(), p.accent.c(), p.needle.c())
    val turned = headingUp && heading != null
    Box(modifier.background(p.card.c(), RoundedCornerShape(p.corner.dp)).clipToBounds()) {
        Canvas(Modifier.fillMaxSize()) {
            // Reading the version here redraws the canvas when GPS adds a point.
            if (TrackStore.version < 0) return@Canvas
            // Heading up: turn the whole picture so the car's direction points up.
            rotate(if (turned) -heading!!.degrees else 0f) { drawTrack(track, xy, path, demo, heading, colors) }
        }
        Text(
            if (turned) "heading up" else "N ↑", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.muted.c(),
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
        )
        val note = when {
            demo -> "Demo track: not a real drive"
            track.size == 0 -> "Waiting for GPS. The trip draws here as you drive."
            else -> null
        }
        note?.let {
            Text(it, fontSize = 14.sp, color = p.muted.c(), modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp))
        }
        val step = TrackMath.gridStepM(TrackMath.spanM(track))
        Text(
            "grid ${if (step >= 1000) "${(step / 1000).toInt()} km" else "${step.toInt()} m"} · offline",
            fontSize = 12.sp, color = p.muted.c(), modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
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
