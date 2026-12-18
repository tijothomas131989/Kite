package app.kite.probe.presentation.home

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
import app.kite.probe.ui.WorldCanvas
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
        WorldCanvas(index, info, Modifier.fillMaxSize(), horizonFrac, carFrac)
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
