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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.usecase.TrackBuffer
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.TrackStore
import app.kite.probe.obd.ObdManager
import app.kite.probe.trip.Drive
import kotlin.math.floor

/**
 * The Map page, offline (plan 1.4, 3.9): the trip drawn on a plain grid
 * ("remembered road"), with the compass heading and the GPS readings.
 * Coordinates are rounded unless the user turns on "precise". Usable while
 * driving: nothing here needs a tap. An offline map under the track comes
 * later (D45).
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
    BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
        val wide = maxWidth > maxHeight
        val trackHeight = maxHeight * 0.55f
        val readings: @Composable (Modifier) -> Unit = { m ->
            Column(m.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val heading = fix?.bearingDeg?.takeIf { (fix.speedKmh ?: 0f) > 3f }
                Text("Heading", fontSize = 13.sp, color = p.muted.c())
                Text(
                    heading?.let { "${it.toInt()}° ${TrackMath.compassName(it)}" } ?: "—",
                    fontSize = 28.sp, fontWeight = FontWeight.Bold,
                )
                Tile("GPS speed", fix?.speedKmh?.let { "${it.toInt()} km/h" } ?: "—", Modifier.fillMaxWidth())
                Tile("Altitude", fix?.altitudeM?.let { "${f0(it)} m" } ?: "—", Modifier.fillMaxWidth())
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
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrackCanvas(track, demo, Modifier.weight(1.7f).fillMaxHeight())
                readings(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TrackCanvas(track, demo, Modifier.fillMaxWidth().height(trackHeight))
                readings(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun TrackCanvas(track: TrackBuffer, demo: Boolean, modifier: Modifier) {
    val p = LocalPalette.current
    val xy = remember(track) { FloatArray(track.capacity * 2) }
    val path = remember { Path() }
    val grid = p.lampOff.c()
    val line = p.accent.c()
    val dot = p.needle.c()
    val heading = GpsMonitor.fix?.bearingDeg
    Box(modifier.background(p.card.c(), RoundedCornerShape(p.corner.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            // Reading the version here redraws the canvas when GPS adds a point.
            if (TrackStore.version < 0) return@Canvas
            val pad = 24.dp.toPx()
            val view = TrackMath.project(track, xy, size.width, size.height, pad)
            // Grid: a round step in metres, drawn from the centre out.
            val stepM = TrackMath.gridStepM(TrackMath.spanM(track))
            val stepPx = (stepM * (view?.scale ?: (size.minDimension / 500f))).toFloat().coerceAtLeast(12f)
            val cx = size.width / 2
            val cy = size.height / 2
            var x = cx - floor(cx / stepPx) * stepPx
            while (x < size.width) { drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1f); x += stepPx }
            var y = cy - floor(cy / stepPx) * stepPx
            while (y < size.height) { drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f); y += stepPx }
            if (view == null) return@Canvas
            path.reset()
            path.moveTo(xy[0], xy[1])
            for (i in 1 until track.size) path.lineTo(xy[2 * i], xy[2 * i + 1])
            if (demo) path.close()
            drawPath(path, line, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = Offset(xy[2 * (track.size - 1)], xy[2 * (track.size - 1) + 1])
            drawCircle(dot, radius = 7.dp.toPx(), center = last)
            if (heading != null && !demo) {
                rotate(heading, pivot = last) {
                    drawLine(dot, last, Offset(last.x, last.y - 22.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        Column(Modifier.align(Alignment.TopStart).padding(10.dp)) {
            Text("N ↑", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = p.muted.c())
        }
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
