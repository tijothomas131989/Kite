package app.kite.probe.ui

import android.widget.VideoView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.usecase.Along
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.footage.FootageReader
import app.kite.probe.footage.RealityState
import app.kite.probe.log.AppLog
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
 * Reality view, development stage (D86): a 360° car video beside the 3D world, the car in the
 * world moving as the video shows, read from the picture alone (no OBD, no GPS). Opened from
 * the Files page. Later it joins Home (owner, 23 Dec 2026).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RealityScreen(onBack: () -> Unit) {
    val uri = RealityState.uri
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Reality view", fontSize = 20.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            when {
                // Rule 4: a video and a 3D view are not for the driver.
                Drive.isMoving() -> Message("Park to use the reality view", "It plays a video and a 3D view, so it waits until the car stands still.")
                uri == null -> Message("No video open", "Open the Files page and tap Choose video under Recordings.")
                else -> RealityBody(uri)
            }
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

/** What the screen shows of the movement now; changed a few times a second. */
private class Readout {
    var describe by mutableStateOf("Standing still")
    var kmh by mutableFloatStateOf(0f)
    var yaw by mutableFloatStateOf(0f)
    var turned by mutableFloatStateOf(0f)
    var conf by mutableFloatStateOf(1f)
    var row by mutableIntStateOf(-1)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RealityBody(uri: android.net.Uri) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val track = RealityState.track
    val index = rememberWorldIndex()
    val follow = remember { WorldFollow() }
    val worldInfo = remember { WorldInfo() }
    val readout = remember { Readout() }
    val videoRef = remember { arrayOfNulls<VideoView>(1) }
    val playerRef = remember { arrayOfNulls<android.media.MediaPlayer>(1) }
    var durationMs by remember(uri) { mutableIntStateOf(0) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var playing by remember(uri) { mutableStateOf(false) }
    var videoError by remember(uri) { mutableStateOf<String?>(null) }

    // Read the car's movement out of the whole video once (in the background, with progress).
    LaunchedEffect(uri) {
        if (RealityState.info == null) RealityState.info = withContext(Dispatchers.IO) { FootageReader.info(context, uri) }
        if (RealityState.done) return@LaunchedEffect
        RealityState.restart()
        val t = RealityState.track
        try {
            withContext(Dispatchers.Default) {
                FootageReader.read(context, uri, t) { p -> RealityState.progress = p }
            }
            RealityState.done = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.i("footage", "Reading failed: ${e.javaClass.simpleName}: ${e.message}")
            RealityState.error = "Kite could not read this video (${e.message ?: e.javaClass.simpleName})."
        }
    }

    // Debug screenshots (D86): once the movement is read and the video is ready, show one moment, paused.
    val shotAt = ScreenshotHook.realityAt
    LaunchedEffect(shotAt, RealityState.done, durationMs) {
        val at = shotAt ?: return@LaunchedEffect
        if (!RealityState.done || durationMs <= 0) return@LaunchedEffect
        val ms = (at * 1000).toInt().coerceIn(0, durationMs)
        val mp = playerRef[0]
        // Exact frame, not the nearest key frame.
        if (mp != null) runCatching { mp.seekTo(ms.toLong(), android.media.MediaPlayer.SEEK_CLOSEST) }.onFailure { videoRef[0]?.seekTo(ms) }
        else videoRef[0]?.seekTo(ms)
        videoRef[0]?.pause()
        positionMs = ms
        ScreenshotHook.realityAt = null
        AppLog.i("shot", "Reality view at $at s")
    }

    // Where the drive starts on the map: the main road near the map's centre, like the preview drive.
    val start = remember(index) { index?.let { startOn(it) } }

    // Follow the video: its position picks the movement row, which moves the car in the world.
    LaunchedEffect(uri, track, start) {
        val out = FloatArray(6)
        val world = FloatArray(3)
        var lastUi = 0L
        var lastPos = 0L
        while (true) {
            val now = withFrameNanos { it }
            val v = videoRef[0]
            val pos = v?.let { runCatching { it.currentPosition }.getOrNull() } ?: positionMs
            if (track.at(pos / 1000f, out)) {
                if (start != null) {
                    FootageTrack.onMap(out[0], out[1], out[2], start[0], start[1], start[2], world)
                    follow.x = world[0]; follow.y = world[1]; follow.heading = world[2]
                    follow.set = true
                }
                if (now - lastUi > 150_000_000L) {
                    lastUi = now
                    readout.describe = FootageMotion.describe(out[3], out[4])
                    readout.kmh = out[3]
                    readout.yaw = out[4]
                    readout.turned = out[2]
                    readout.conf = out[5]
                    readout.row = track.indexAt(pos / 1000f)
                }
            }
            if (now - lastPos > 150_000_000L) {
                lastPos = now
                positionMs = pos
                v?.let { playing = it.isPlaying }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).widthIn(max = 1400.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "In development · the car's movement comes from the video alone, no OBD or GPS",
            fontSize = 13.sp,
            color = DashColors.warn,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 800.dp
            val video: @Composable (Modifier) -> Unit = { m ->
                VideoPane(uri, m, videoRef, playerRef, onPrepared = { durationMs = it }, onError = { videoError = it })
            }
            val world: @Composable (Modifier) -> Unit = { m ->
                WorldPane(index, worldInfo, follow, start != null, readout, m)
            }
            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    video(Modifier.weight(1f).aspectRatio(16f / 9f))
                    world(Modifier.weight(1f).aspectRatio(16f / 9f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    video(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    world(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                }
            }
        }
        videoError?.let { Text(it, color = DashColors.bad, fontSize = 14.sp) }

        // Play, pause and seek.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Button(onClick = {
                val v = videoRef[0] ?: return@Button
                if (v.isPlaying) v.pause() else v.start()
                playing = v.isPlaying
            }) { Text(if (playing) "Pause" else "Play") }
            Text(
                "${FootageTrack.clock(positionMs / 1000f)} / ${FootageTrack.clock(durationMs / 1000f)}",
                fontSize = 15.sp,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            Slider(
                value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onValueChange = { f ->
                    val ms = (f * durationMs).toInt()
                    videoRef[0]?.seekTo(ms)
                    positionMs = ms
                },
                enabled = durationMs > 0,
                modifier = Modifier.weight(1f),
            )
        }

        // Reading progress, or what went wrong.
        RealityState.error?.let { Text(it, color = DashColors.bad, fontSize = 15.sp) }
        if (!RealityState.done && RealityState.error == null) {
            Column {
                Text("Reading the car's movement… ${(RealityState.progress * 100).roundToInt()} %", fontSize = 14.sp)
                LinearProgressIndicator(progress = { RealityState.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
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
                "right side bottom-right. A turn moves all four views the same way; driving moves the side views apart. " +
                "Speeds are rough: good for slow town driving, not a speedometer.",
            fontSize = 13.sp,
            color = pal.muted.c(),
        )
        if (index == null) {
            Text("No offline map here yet: download a district in Settings → Maps to see the drive in the 3D world.", fontSize = 13.sp, color = pal.muted.c())
        }
        Box(Modifier.height(24.dp))
    }
}

@Composable
private fun VideoPane(uri: android.net.Uri, modifier: Modifier, ref: Array<VideoView?>, player: Array<android.media.MediaPlayer?>, onPrepared: (Int) -> Unit, onError: (String) -> Unit) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    contentDescription = "The 360° video"
                    setOnPreparedListener { mp ->
                        mp.isLooping = false
                        player[0] = mp
                        onPrepared(mp.duration)
                        seekTo(1)
                    }
                    setOnErrorListener { _, what, extra ->
                        AppLog.i("footage", "Video player error $what/$extra")
                        onError("This device cannot play this video ($what).")
                        true
                    }
                    setVideoURI(uri)
                    ref[0] = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { v -> v.stopPlayback(); if (ref[0] === v) ref[0] = null },
        )
    }
    DisposableEffect(uri) { onDispose { ref[0]?.pause() } }
}

@Composable
private fun WorldPane(index: WorldIndex?, info: WorldInfo, follow: WorldFollow, placed: Boolean, readout: Readout, modifier: Modifier) {
    val pal = LocalPalette.current
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(pal.card.c())) {
        if (index != null && placed) {
            WorldView(index, info, Modifier.fillMaxSize(), horizonFrac = 0.3f, carFrac = 0.62f, follow = follow)
            Text(
                readout.describe,
                style = mapText(14.sp),
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
            )
        } else {
            Column(Modifier.align(Alignment.Center).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("3D world", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (index == null) "Needs an offline map. Settings → Maps." else "This map has no road to start on.",
                    fontSize = 14.sp,
                    color = pal.muted.c(),
                )
            }
        }
    }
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

/** The main road near the map's centre, 30 % along, and its heading: x, y, heading. */
private fun startOn(index: WorldIndex): FloatArray? {
    val roads = index.pack.roads
    val road = Along.longestNearCentre(roads, roads.cls, RoadClass.SECONDARY, 600f)
    if (road < 0) return null
    val out = FloatArray(2)
    val h = Along.at(roads, road, Along.lengthM(roads, road) * 0.3f, out)
    return floatArrayOf(out[0], out[1], HeadingRules.norm(h))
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
