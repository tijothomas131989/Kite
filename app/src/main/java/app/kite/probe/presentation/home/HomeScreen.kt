package app.kite.probe.presentation.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.domain.model.HomeLamp
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.model.LampState
import app.kite.probe.domain.model.Tone
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.DashColors
import app.kite.probe.ui.DialGauge
import app.kite.probe.ui.HeadingSensorWhileShown
import app.kite.probe.ui.KiteIcons
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.c
import app.kite.probe.ui.contentOn

/** The 8 detail cards behind the dock (plan 1.4, 3.4). */
enum class HomeCard(val icon: String, val label: String) {
    ENGINE("⚙", "Engine"),
    FUEL("⛽", "Fuel"),
    TEMPS("🌡", "Temps"),
    TRIP("🧭", "Trip"),
    ELECTRICAL("🔋", "Electrical"),
    MOTION("📈", "Motion"),
    CAMERAS("📷", "Cameras"),
    CODES("⚠", "Codes"),
}

/**
 * Home for a car unit, tablet or TV (plan 3.3): no scrolling, every part sized
 * from the screen. Status bar on top, speed and rev dials with a middle column,
 * the warning lamps, and a dock of detail cards.
 *
 * Read-only while the car moves (rule 4): the dials keep working, taps that
 * leave Home wait for a parked car. The cards stay readable.
 */
@Composable
fun TabletHome(
    onTheme: () -> Unit,
    /** A card to open at once, by name (debug screenshots only). */
    requestedCard: String? = null,
    onRequestTaken: () -> Unit = {},
    onObd: () -> Unit,
    onGps: () -> Unit,
    onLamp: (LampKind) -> Unit,
    card: @Composable (HomeCard) -> Unit,
) {
    val container = LocalAppContainer.current
    val vm: HomeViewModel = viewModel { HomeViewModel(container.homeSource) }
    val s by vm.state.collectAsState()
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    HeadingSensorWhileShown()
    var open by rememberSaveable { mutableStateOf<HomeCard?>(null) }
    LaunchedEffect(requestedCard) {
        requestedCard?.let { name ->
            HomeCard.entries.firstOrNull { it.name == name }?.let { open = it }
            onRequestTaken()
        }
    }
    Box(Modifier.fillMaxSize()) {
        TabletHomeContent(s, onTheme, onObd, onGps, onLamp) { open = it }
        open?.let { c -> CardOverlay(c, onClose = { open = null }) { card(c) } }
    }
}

/** Sizes for one screen, in dp. The plan's rule: gauge = min(free height, 34% of the width). */
internal data class HomeSizes(val status: Dp, val lamps: Dp, val dock: Dp, val gauge: Dp, val gap: Dp)

internal fun homeSizes(width: Dp, height: Dp): HomeSizes {
    val gap = (height * 0.015f).coerceIn(4.dp, 12.dp)
    val status = (height * 0.085f).coerceIn(30.dp, 56.dp)
    val lamps = (height * 0.085f).coerceIn(28.dp, 52.dp)
    val dock = (height * 0.12f).coerceIn(44.dp, 84.dp)
    // 2 dp spare so rounding to whole pixels never pushes the dock off the screen.
    val free = height - status - lamps - dock - gap * 5 - 2.dp
    val gauge = minOf(free, width * 0.34f).coerceAtLeast(120.dp)
    return HomeSizes(status, lamps, dock, gauge, gap)
}

@Composable
internal fun TabletHomeContent(
    s: HomeUiState,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    onLamp: (LampKind) -> Unit,
    onCard: (HomeCard) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val z = homeSizes(maxWidth, maxHeight)
        Column(Modifier.fillMaxSize().padding(horizontal = z.gap * 1.5f, vertical = z.gap)) {
            StatusBar(s, z.status, onTheme, onObd, onGps)
            Spacer(Modifier.height(z.gap))
            Row(
                Modifier.fillMaxWidth().weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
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
            }
            Spacer(Modifier.height(z.gap))
            LampRow(s.lamps, z.lamps, s.moving, onLamp)
            Spacer(Modifier.height(z.gap))
            Dock(z.dock, onCard)
        }
    }
}

// ---------------------------------------------------------------- status bar

/** Time, day and date on the left; GPS, OBD, Bluetooth, voltage, device heat, warnings and DEMO on the right (plan 3.2). */
@Composable
internal fun StatusBar(s: HomeUiState, height: Dp, onTheme: () -> Unit, onObd: () -> Unit, onGps: () -> Unit) {
    val p = LocalPalette.current
    val big = textSize(height * 0.62f)
    val small = textSize(height * 0.36f)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val roomy = maxWidth > 700.dp
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onTheme, modifier = Modifier.size(height)) {
                Icon(KiteIcons.Palette, contentDescription = "Dashboard theme", tint = p.accent.c(), modifier = Modifier.size(height * 0.6f))
            }
            Text(s.time, fontSize = big, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            if (roomy) {
                Text(s.day, fontSize = small, color = p.muted.c(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 10.dp))
            }
            Spacer(Modifier.weight(1f))
            Chip(s.gps.label, s.gps.tone, small, enabled = !s.moving, onClick = onGps)
            s.heading?.let { Chip(it.label, it.tone, small) }
            Chip(s.obd.label, s.obd.tone, small, enabled = !s.moving, onClick = onObd)
            s.bluetooth?.let { Chip(it.label, it.tone, small) }
            s.voltage?.let { Chip(it.label, it.tone, small) }
            s.deviceTemp?.let { Chip(it.label, it.tone, small) }
            if (s.warnings > 0) Badge("⚠ ${s.warnings}", DashColors.warn, small)
            if (s.demo) Badge("DEMO", DashColors.warn, small)
        }
    }
}

@Composable
private fun Chip(label: String, tone: Tone, size: TextUnit, enabled: Boolean = false, onClick: () -> Unit = {}) {
    val color = toneColor(tone)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(start = 6.dp)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .semantics { contentDescription = "$label, ${tone.name.lowercase()}" },
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, fontSize = size, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun Badge(text: String, color: Color, size: TextUnit) {
    Text(
        text, fontSize = size, fontWeight = FontWeight.Bold, color = contentOn(color), maxLines = 1, softWrap = false,
        modifier = Modifier.padding(start = 8.dp).background(color, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

@Composable
internal fun toneColor(t: Tone): Color = when (t) {
    Tone.OFF -> DashColors.off
    Tone.SEARCHING -> DashColors.cold
    Tone.OK -> DashColors.ok
    Tone.WARN -> DashColors.warn
    Tone.BAD -> DashColors.bad
}

/** dp to sp that ignores the font scale, so text always fits the box it was sized for. */
@Composable
private fun textSize(d: Dp): TextUnit = with(LocalDensity.current) { d.toPx().toSp() }

// ---------------------------------------------------------------- middle

@Composable
private fun MiddleColumn(readings: List<Reading>, modifier: Modifier) {
    val p = LocalPalette.current
    BoxWithConstraints(modifier) {
        val row = maxHeight / readings.size.coerceAtLeast(1)
        val label = textSize(minOf(row * 0.30f, maxWidth * 0.075f))
        val value = textSize(minOf(row * 0.42f, maxWidth * 0.11f))
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            readings.forEach { r ->
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(r.label, fontSize = label, color = p.muted.c(), maxLines = 1, modifier = Modifier.weight(1f))
                        Text(
                            r.value, fontSize = value, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            color = if (r.tone == Tone.BAD || r.tone == Tone.WARN) toneColor(r.tone) else p.text.c(),
                        )
                    }
                    r.fraction?.let { f ->
                        Box(Modifier.fillMaxWidth().height(4.dp).background(p.track.c(), RoundedCornerShape(2.dp))) {
                            Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(toneColor(r.tone), RoundedCornerShape(2.dp)))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- lamps

@Composable
internal fun LampRow(lamps: List<HomeLamp>, height: Dp, moving: Boolean, onLamp: (LampKind) -> Unit) {
    val p = LocalPalette.current
    val size = textSize(height * 0.36f)
    Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        lamps.forEach { l ->
            val color = when (l.state) {
                LampState.BAD -> DashColors.bad
                LampState.WARN -> DashColors.warn
                else -> p.lampOff.c()
            }
            val lit = l.state == LampState.WARN || l.state == LampState.BAD
            val fg = when {
                lit -> contentOn(color)
                l.state == LampState.UNKNOWN -> p.muted.c().copy(alpha = 0.45f)
                else -> p.muted.c()
            }
            val text = l.kind.label + (l.note?.let { " $it" } ?: "")
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (lit) color else Color.Transparent, RoundedCornerShape(minOf(p.corner, 10).dp))
                    .border(BorderStroke(1.dp, if (lit) color else p.lampOff.c()), RoundedCornerShape(minOf(p.corner, 10).dp))
                    .then(if (!moving) Modifier.clickable { onLamp(l.kind) } else Modifier)
                    .semantics { contentDescription = "${l.kind.label} lamp, ${l.state.name.lowercase()}" },
            ) {
                Text(text, fontSize = size, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ---------------------------------------------------------------- dock

@Composable
internal fun Dock(height: Dp, onCard: (HomeCard) -> Unit) {
    val p = LocalPalette.current
    val icon = textSize(height * 0.38f)
    val label = textSize(height * 0.22f)
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .background(p.card.c(), RoundedCornerShape(p.corner.dp)),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HomeCard.entries.forEach { c ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f).fillMaxHeight().clickable { onCard(c) },
            ) {
                Text(c.icon, fontSize = icon, maxLines = 1)
                Text(c.label, fontSize = label, color = p.muted.c(), maxLines = 1, softWrap = false)
            }
        }
    }
}

// ---------------------------------------------------------------- card overlay

/** A detail card over Home: about 80% of the screen, closed with ✕, Back or a tap outside. */
@Composable
internal fun CardOverlay(c: HomeCard, onClose: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    BackHandler(onBack = onClose)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.82f)
                .fillMaxHeight(0.86f)
                .background(p.background.c(), RoundedCornerShape(p.corner.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${c.icon}  ${c.label}", fontWeight = FontWeight.Bold, color = p.accent.c(), modifier = Modifier.weight(1f).padding(start = 8.dp))
                IconButton(onClick = onClose) {
                    Text("✕", textAlign = TextAlign.Center, modifier = Modifier.width(24.dp))
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) { content() }
        }
    }
}
