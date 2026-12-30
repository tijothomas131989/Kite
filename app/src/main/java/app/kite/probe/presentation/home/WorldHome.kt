package app.kite.probe.presentation.home

import androidx.compose.ui.semantics.semantics
import app.kite.probe.ui.OnScene
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.Icons
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import app.kite.probe.ui.WorldPreview
import app.kite.probe.ui.worldDemoCar
import app.kite.probe.ui.worldHasCar
import app.kite.probe.ui.rememberWorldIndex
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.kite.probe.domain.model.Tone
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.ui.CompassRose
import app.kite.probe.ui.DialGauge
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.WorldView
import app.kite.probe.ui.WorldInfo
import app.kite.probe.ui.c
import app.kite.probe.ui.worldDemo

/** The road's speed limit as a round sign on the left, the road's name in the middle, and a red note when over the limit. */
@Composable
internal fun Signs(info: WorldInfo, s: HomeUiState, size: Dp, modifier: Modifier) {
    val p = LocalPalette.current
    val limit = info.limit
    val over = limit != null && (s.speed ?: 0.0) > limit + 3
    Box(modifier) {
        if (limit != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(size)
                    .background(Color.White, CircleShape)
                    .border(size * 0.11f, Color(0xFFD32F2F), CircleShape)
                    .semantics { contentDescription = "Speed limit $limit km/h, from the map" },
            ) {
                Text("$limit", fontSize = textSize(size * 0.38f), fontWeight = FontWeight.Bold, color = Color.Black, maxLines = 1)
            }
        }
        val text = when {
            over -> "Slow down · limit $limit km/h"
            else -> info.road
        }
        if (text != null) {
            Text(
                text,
                fontSize = textSize(size * 0.34f),
                fontWeight = if (over) FontWeight.Bold else FontWeight.SemiBold,
                color = if (over) p.bad.c() else p.text.c(),
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = size * 0.1f, start = size * 1.1f, end = size * 1.1f),
            )
        }
    }
}

/**
 * The numbers along the bottom, drawn straight on the screen (D159): the engine dial in the left
 * corner, coolant and fuel, the speed in the theme's gauge style in the middle, battery and range,
 * and the compass in the right corner.
 */
@Composable
internal fun Strip(s: HomeUiState, height: Dp) {
    val demo = worldDemo()
    val heading = HeadingMonitor.shown(demo)
    Row(
        Modifier.fillMaxWidth().height(height),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(height * 0.05f),
    ) {
        DialGauge(
            value = s.rpm, min = 0.0, max = s.rpmMax, step = 1000.0, label = "",
            valueText = s.rpmText, unit = "rpm", size = height * 0.92f, redFrom = s.redline,
            tickLabel = { (it / 1000).toInt().toString() },
            secondary = if (s.engineRunning) null else "engine off",
        )
        val r = s.readings
        val value = height * 0.15f
        Column(Modifier.weight(1f).padding(bottom = height * 0.1f), verticalArrangement = Arrangement.spacedBy(height * 0.1f), horizontalAlignment = Alignment.CenterHorizontally) {
            r.getOrNull(1)?.let { ReadingItem(it, value) }
            r.getOrNull(0)?.let { ReadingItem(it, value) }
        }
        DialGauge(
            value = s.speed, min = 0.0, max = 180.0, step = 20.0, label = s.speedFrom ?: "",
            valueText = s.speedText, unit = "km/h", size = height, compact = true,
        )
        Column(Modifier.weight(1f).padding(bottom = height * 0.1f), verticalArrangement = Arrangement.spacedBy(height * 0.1f), horizontalAlignment = Alignment.CenterHorizontally) {
            ReadingItem(Reading("Battery", s.voltage?.label ?: "—", s.voltage?.tone ?: Tone.OFF), value)
            r.getOrNull(3)?.let { ReadingItem(it, value) }
        }
        CompassRose(heading, height * 0.86f)
    }
}

/** Says that the 3D view shows a preview drive, not the car (D81). */
@Composable
internal fun PreviewNote(modifier: Modifier) {
    Text(
        "Preview drive: your car is not on the offline map yet",
        fontSize = textSize(14.dp), fontWeight = FontWeight.SemiBold, color = LocalPalette.current.warn.c(), maxLines = 2, textAlign = TextAlign.Center,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

/** The 3D view needs an offline map and none is loaded (D81). */
@Composable
internal fun NeedMapDialog(onDismiss: () -> Unit, onMaps: () -> Unit, onReality: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("No offline map yet") },
        text = {
            Text(
                "The 3D road view is built from an offline map, and none is loaded. Download your district, then tap 3D view again. " +
                    "Where the car is not on the map, Kite shows a preview drive.\n\n" +
                    "The 360° reality view needs no map: it is built from a 360° camera video alone.",
            )
        },
        confirmButton = { TextButton(onClick = onMaps) { Text("Download maps") } },
        dismissButton = {
            Row {
                TextButton(onClick = onReality) { Text("360° video") }
                TextButton(onClick = onDismiss) { Text("Not now") }
            }
        },
    )
}

/**
 * The 3D road view on a phone (D81): full screen over Home, with the speed and
 * a Close button. The car's real position when the map covers it; a preview
 * drive on the loaded map otherwise; a note when no map is loaded.
 */
@Composable
internal fun PhoneWorld(s: HomeUiState, onClose: () -> Unit, onMaps: () -> Unit, onReality: () -> Unit) {
    val index = rememberWorldIndex()
    val realCar = worldHasCar(index, worldDemoCar())
    LaunchedEffect(index != null, realCar) { WorldPreview.on = index != null && !realCar }
    DisposableEffect(Unit) { onDispose { WorldPreview.on = false } }
    BackHandler(onBack = onClose)
    val info = remember { WorldInfo() }
    OnScene(index != null) {
        val q = LocalPalette.current
        Box(Modifier.fillMaxSize().background(q.background.c())) {
            if (index != null) {
                WorldView(index, info, Modifier.fillMaxSize(), 0.3f, 0.74f, route = app.kite.probe.drive.Navigator.path)
            } else {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("No offline map yet", fontSize = textSize(22.dp), fontWeight = FontWeight.Bold, color = q.text.c(), textAlign = TextAlign.Center)
                    Text(
                        "The 3D view is built from an offline map. Download your district, then open this again.",
                        fontSize = textSize(16.dp), color = q.muted.c(), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
                    )
                    Button(onClick = onMaps, modifier = Modifier.padding(top = 16.dp)) { Text("Download maps") }
                    Text(
                        "The 360° reality view needs no map: it is built from a 360° camera video alone.",
                        fontSize = textSize(15.dp), color = q.muted.c(), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp),
                    )
                    androidx.compose.material3.OutlinedButton(onClick = onReality, modifier = Modifier.padding(top = 8.dp)) { Text("Open a 360° video") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                IconTap(Icons.Filled.Close, "Close the 3D road view", q.accent.c(), onClick = onClose)
            }
            if (index != null) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (WorldPreview.on) PreviewNote(Modifier.padding(bottom = 8.dp))
                    info.road?.let { Text(it, fontSize = textSize(16.dp), color = q.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Text(s.speedText, fontSize = textSize(44.dp), fontWeight = FontWeight.Bold, color = q.text.c(), maxLines = 1)
                    Text(s.speedFrom?.let { "km/h · $it" } ?: "km/h", fontSize = textSize(14.dp), color = q.muted.c(), maxLines = 1)
                }
            }
        }
    }
}
