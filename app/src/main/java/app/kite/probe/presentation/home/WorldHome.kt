package app.kite.probe.presentation.home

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.model.Tone
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.ui.CompassRose
import app.kite.probe.ui.DashColors
import app.kite.probe.ui.DialGauge
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.WorldView
import app.kite.probe.ui.WorldInfo
import app.kite.probe.ui.c
import app.kite.probe.ui.focusRing
import app.kite.probe.ui.worldDemo

/**
 * Home with the world view (owner, 18 Dec 2026; D76): the car seen from behind on the real road,
 * the status bar on top, and the speed, engine and readings in a strip at the bottom over the
 * picture, then the warning lamps and the card dock as on the classic Home.
 * Nothing here needs a tap while driving.
 */
@Composable
internal fun WorldHomeContent(
    index: WorldIndex,
    s: HomeUiState,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    onLamp: (LampKind) -> Unit,
    onCard: (HomeCard) -> Unit,
    toggle: @Composable (TextUnit) -> Unit,
) {
    val p = LocalPalette.current
    val info = remember { WorldInfo() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val z = homeSizes(maxWidth, maxHeight)
        val h = maxHeight
        val lamps = (h * 0.065f).coerceIn(28.dp, 44.dp)
        val strip = (h * 0.23f).coerceIn(104.dp, 210.dp)
        val top = z.gap + z.status
        val bottom = z.gap + z.dock + z.gap + lamps + z.gap + strip
        // The car's wheels just above the strip, the horizon about a third of the way down the free part.
        // The rear bumper sits lower than the car's middle: keep a margin.
        val carFrac = ((h - bottom) / h - 0.075f).coerceIn(0.4f, 0.8f)
        val horizonFrac = ((top + (h - bottom - top) * 0.30f) / h).coerceIn(0.12f, carFrac - 0.15f)
        WorldView(index, info, Modifier.fillMaxSize(), horizonFrac, carFrac)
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
            StatusBar(s, z.status, onTheme, onObd, onGps, extra = toggle)
            Signs(info, s, (h * 0.1f).coerceIn(40.dp, 68.dp), Modifier.fillMaxWidth().padding(top = z.gap))
            if (WorldPreview.on) PreviewNote(Modifier.align(Alignment.CenterHorizontally).padding(top = z.gap))
            Spacer(Modifier.weight(1f))
            Strip(s, strip)
            Spacer(Modifier.height(z.gap))
            LampRow(s.lamps, lamps, s.moving, onLamp)
            Spacer(Modifier.height(z.gap))
            Dock(z.dock, onCard)
        }
    }
}

/** The road's speed limit as a round sign on the left, the road's name in the middle, and a red note when over the limit. */
@Composable
private fun Signs(info: WorldInfo, s: HomeUiState, size: Dp, modifier: Modifier) {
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
                color = if (over) Color.White else p.text.c(),
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = size * 0.1f)
                    .background(if (over) DashColors.bad else p.background.c().copy(alpha = 0.7f), RoundedCornerShape(size * 0.3f))
                    .padding(horizontal = size * 0.3f, vertical = size * 0.08f),
            )
        }
    }
}

/**
 * The strip at the bottom: engine dial, two readings, the speed large in the middle, two more
 * readings, and the compass.
 */
@Composable
private fun Strip(s: HomeUiState, height: Dp) {
    val p = LocalPalette.current
    val demo = worldDemo()
    val heading = HeadingMonitor.shown(demo)
    Row(
        Modifier.fillMaxWidth().height(height),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(height * 0.07f),
    ) {
        DialGauge(
            value = s.rpm, min = 0.0, max = s.rpmMax, step = 1000.0, label = "engine",
            valueText = s.rpmText, unit = "rpm", size = height * 0.9f, redFrom = s.redline,
            tickLabel = { (it / 1000).toInt().toString() },
            secondary = if (s.engineRunning) null else "engine off",
        )
        val r = s.readings
        r.getOrNull(1)?.let { Tile(it, height * 0.62f, Modifier.weight(1f)) }
        r.getOrNull(0)?.let { Tile(it, height * 0.62f, Modifier.weight(1f)) }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(height * 1.35f).semantics { contentDescription = "Speed ${s.speedText} km/h" },
        ) {
            Text(
                s.speedText, fontSize = textSize(height * 0.52f), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                color = p.text.c(),
            )
            Text(
                s.speedFrom?.let { "km/h · $it" } ?: "km/h",
                fontSize = textSize(height * 0.13f), color = p.muted.c(), maxLines = 1, softWrap = false,
            )
        }
        r.getOrNull(3)?.let { Tile(it, height * 0.62f, Modifier.weight(1f)) }
        r.getOrNull(2)?.let { Tile(it, height * 0.62f, Modifier.weight(1f)) }
        Box(Modifier.size(height), contentAlignment = Alignment.Center) {
            CompassRose(heading, height * 0.86f)
        }
    }
}

/** One reading in a small see-through card: name, value, and a bar when it has one. */
@Composable
private fun Tile(r: Reading, height: Dp, modifier: Modifier) {
    val p = LocalPalette.current
    Column(
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(height)
            .background(p.card.c().copy(alpha = 0.78f), RoundedCornerShape(minOf(p.corner, 14).dp))
            .padding(horizontal = height * 0.14f, vertical = height * 0.08f),
    ) {
        Text(r.label, fontSize = textSize(height * 0.2f), color = p.muted.c(), maxLines = 1, softWrap = false)
        Text(
            r.value, fontSize = textSize(height * 0.3f), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Clip,
            color = if (r.tone == Tone.BAD || r.tone == Tone.WARN) toneColor(r.tone) else p.text.c(),
        )
        r.fraction?.let { f ->
            Box(Modifier.padding(top = height * 0.05f).fillMaxWidth().height(4.dp).background(p.track.c(), RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(toneColor(r.tone), RoundedCornerShape(2.dp)))
            }
        }
    }
}

/** Switches Home between the world view and the classic dials. Only while parked (rule 4). */
@Composable
internal fun ViewToggle(world: Boolean, enabled: Boolean, size: TextUnit, onClick: () -> Unit) {
    val p = LocalPalette.current
    Text(
        if (world) "Dials" else "3D view",
        fontSize = size, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        color = if (enabled) p.accent.c() else p.muted.c(),
        modifier = Modifier
            .padding(start = 8.dp)
            .then(if (enabled) Modifier.focusRing(RoundedCornerShape(8.dp)).clickable(onClick = onClick) else Modifier)
            .border(1.dp, if (enabled) p.accent.c() else p.muted.c(), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics { contentDescription = if (world) "Show the classic dials" else "Show the 3D road view" },
    )
}

/** Says that the 3D view shows a preview drive, not the car (D81). */
@Composable
private fun PreviewNote(modifier: Modifier) {
    Text(
        "Preview drive: your car is not on the offline map yet",
        fontSize = textSize(15.dp), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, textAlign = TextAlign.Center,
        modifier = modifier
            .background(DashColors.warn.copy(alpha = 0.9f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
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
    val p = LocalPalette.current
    val index = rememberWorldIndex()
    val realCar = worldHasCar(index, worldDemoCar())
    LaunchedEffect(index != null, realCar) { WorldPreview.on = index != null && !realCar }
    DisposableEffect(Unit) { onDispose { WorldPreview.on = false } }
    BackHandler(onBack = onClose)
    val info = remember { WorldInfo() }
    Box(Modifier.fillMaxSize().background(p.background.c())) {
        if (index != null) {
            WorldView(index, info, Modifier.fillMaxSize(), 0.3f, 0.74f)
        } else {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("No offline map yet", fontSize = textSize(22.dp), fontWeight = FontWeight.Bold, color = p.text.c(), textAlign = TextAlign.Center)
                Text(
                    "The 3D view is built from an offline map. Download your district, then open this again.",
                    fontSize = textSize(16.dp), color = p.muted.c(), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp),
                )
                Button(onClick = onMaps, modifier = Modifier.padding(top = 16.dp)) { Text("Download maps") }
                Text(
                    "The 360° reality view needs no map: it is built from a 360° camera video alone.",
                    fontSize = textSize(15.dp), color = p.muted.c(), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp),
                )
                androidx.compose.material3.OutlinedButton(onClick = onReality, modifier = Modifier.padding(top = 8.dp)) { Text("Open a 360° video") }
            }
        }
        val bg = p.background.c()
        Row(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(bg.copy(alpha = 0.9f), bg.copy(alpha = 0.5f), Color.Transparent)))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("3D road view", fontSize = textSize(19.dp), fontWeight = FontWeight.Bold, color = p.text.c(), modifier = Modifier.weight(1f))
            Text(
                "Close", fontSize = textSize(17.dp), fontWeight = FontWeight.SemiBold, color = p.accent.c(),
                modifier = Modifier
                    .focusRing(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClose)
                    .border(1.dp, p.accent.c(), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        if (index != null) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, bg.copy(alpha = 0.85f))))
                    .padding(bottom = 18.dp, top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (WorldPreview.on) PreviewNote(Modifier.padding(bottom = 8.dp))
                info.road?.let { Text(it, fontSize = textSize(16.dp), color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(s.speedText, fontSize = textSize(44.dp), fontWeight = FontWeight.Bold, color = p.text.c(), maxLines = 1)
                Text(s.speedFrom?.let { "km/h · $it" } ?: "km/h", fontSize = textSize(14.dp), color = p.muted.c(), maxLines = 1)
            }
        }
    }
}
