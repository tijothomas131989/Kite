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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import android.content.Context
import app.kite.probe.ui.rememberWorldIndex
import app.kite.probe.ui.WorldPreview
import app.kite.probe.ui.worldDemoCar
import app.kite.probe.ui.worldHasCar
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
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.ui.DashColors
import app.kite.probe.ui.DialGauge
import app.kite.probe.ui.HeadingSensorWhileShown
import app.kite.probe.ui.KiteIcons
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.c
import app.kite.probe.ui.contentOn
import app.kite.probe.ui.focusRing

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
 * Home (plan 3.3, 3.10). Car unit, tablet or TV: no scrolling, every part sized
 * from the screen, full screen (3.12). Status bar on top, speed and rev dials
 * with a middle column, the warning lamps, and a dock of detail cards.
 * Phone: the same parts stacked in one scrolling column, under the app bars.
 *
 * Read-only while the car moves (rule 4): the dials keep working, taps that
 * leave Home wait for a parked car. The cards stay readable.
 */
@Composable
fun KiteHome(
    onTheme: () -> Unit,
    /** A card to open at once, by name (debug screenshots only). */
    requestedCard: String? = null,
    onRequestTaken: () -> Unit = {},
    onObd: () -> Unit,
    onGps: () -> Unit,
    onLamp: (LampKind) -> Unit,
    /** Opens the Map page (phone only; wide screens swipe to it). */
    onMap: () -> Unit = {},
    /** Opens Settings → Maps, to download a district (D82). */
    onMaps: () -> Unit = {},
    /** Opens the 360° reality view, which needs no map (D91). */
    onReality: () -> Unit = {},
    /** A card's content: [full] false is the one-screen summary, true the "More" page with every detail. */
    card: @Composable (HomeCard, full: Boolean, onMore: () -> Unit) -> Unit,
) {
    val phone = LocalUiProfile.current.profile == UiProfile.PHONE
    val container = LocalAppContainer.current
    val vm: HomeViewModel = viewModel { HomeViewModel(container.homeSource) }
    val s by vm.state.collectAsState()
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    HeadingSensorWhileShown()
    if (!phone) ImmersiveWhileShown()
    var open by rememberSaveable { mutableStateOf<HomeCard?>(null) }
    var full by rememberSaveable { mutableStateOf(false) }
    var phoneWorld by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requestedCard) {
        requestedCard?.let { name ->
            // "ENGINE" opens the card; "ENGINE:full" its More page (CI screenshots and crash hunt, D72).
            HomeCard.entries.firstOrNull { it.name == name.substringBefore(':') }?.let { open = it; full = name.endsWith(":full") }
            onRequestTaken()
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (phone) {
            PhoneHomeContent(s, onLamp, onMap, onWorld = { phoneWorld = true }) { open = it; full = false }
        } else {
            TabletHomeContent(s, onTheme, onObd, onGps, onLamp, onMaps, onReality) { open = it; full = false }
        }
        // Phones (D81): the 3D road view full screen, over Home.
        if (phone && phoneWorld) PhoneWorld(s, onClose = { phoneWorld = false }, onMaps = { phoneWorld = false; onMaps() }, onReality = { phoneWorld = false; onReality() })
        open?.let { c ->
            CardOverlay(c, full, onBack = { if (full) full = false else open = null }, onClose = { open = null; full = false }) {
                card(c, full) { full = true }
            }
        }
    }
}

/** Home's view choice (world or dials), kept between starts. Not personal data. */
private const val VIEW_PREFS = "home_view"
private const val KEY_WORLD = "world"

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
    onMaps: () -> Unit,
    onReality: () -> Unit,
    onCard: (HomeCard) -> Unit,
) {
    // The world view (D76) when a map covers the car (or in demo mode); the classic dials otherwise or by choice.
    // D81: the "3D view" button is always there. Car not on the map: a preview drive on the loaded map. No map: say so.
    val index = rememberWorldIndex()
    val realCar = worldHasCar(index, worldDemoCar())
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(VIEW_PREFS, Context.MODE_PRIVATE) }
    var world by remember { mutableStateOf(prefs.getBoolean(KEY_WORLD, true)) }
    var needMap by remember { mutableStateOf(false) }
    LaunchedEffect(realCar) { if (realCar) WorldPreview.on = false }
    DisposableEffect(Unit) { onDispose { WorldPreview.on = false } }
    val showWorld = index != null && world && (realCar || WorldPreview.on)
    val toggle: @Composable (TextUnit) -> Unit = { size ->
        ViewToggle(showWorld, enabled = !s.moving, size = size) {
            if (showWorld) {
                world = false
                WorldPreview.on = false
            } else if (index == null) {
                needMap = true
            } else {
                if (!realCar) WorldPreview.on = true
                world = true
            }
            prefs.edit().putBoolean(KEY_WORLD, world).apply()
        }
    }
    if (needMap) NeedMapDialog(onDismiss = { needMap = false }, onMaps = { needMap = false; onMaps() }, onReality = { needMap = false; onReality() })
    if (showWorld && index != null) {
        WorldHomeContent(index, s, onTheme, onObd, onGps, onLamp, onCard, toggle)
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val z = homeSizes(maxWidth, maxHeight)
        Column(Modifier.fillMaxSize().padding(horizontal = z.gap * 1.5f, vertical = z.gap)) {
            StatusBar(s, z.status, onTheme, onObd, onGps, extra = toggle)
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

/**
 * Phone Home (plan 3.10): the same parts as the tablet, stacked and scrolling.
 * The app bar above already shows the theme, OBD and GPS buttons, so the strip
 * here holds the rest: time, heading, voltage, device heat, warnings and DEMO.
 */
@Composable
internal fun PhoneHomeContent(
    s: HomeUiState,
    onLamp: (LampKind) -> Unit,
    onMap: () -> Unit,
    onWorld: () -> Unit,
    onCard: (HomeCard) -> Unit,
) {
    val p = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = 10.dp
        val gauge = ((maxWidth - gap * 3) / 2).coerceIn(120.dp, 260.dp)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = gap, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            PhoneStatus(s)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                DialGauge(
                    value = s.speed, min = 0.0, max = 180.0, step = 20.0,
                    label = s.speedFrom?.let { "speed ($it)" } ?: "speed",
                    valueText = s.speedText, unit = "km/h", size = gauge,
                )
                DialGauge(
                    value = s.rpm, min = 0.0, max = s.rpmMax, step = 1000.0, label = "engine",
                    valueText = s.rpmText, unit = "rpm", size = gauge, redFrom = s.redline,
                    tickLabel = { (it / 1000).toInt().toString() },
                    secondary = if (s.engineRunning) null else "engine off",
                )
            }
            MiddleColumn(
                s.readings,
                Modifier
                    .fillMaxWidth()
                    .height(46.dp * s.readings.size.coerceAtLeast(1))
                    .background(p.card.c(), RoundedCornerShape(p.corner.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
            MapRow(s, onMap)
            WorldRow(onWorld)
            LampRow(s.lamps, 40.dp, s.moving, onLamp, perRow = 3)
            Dock(64.dp, onCard, perRow = 4)
        }
    }
}

/** A strip of status chips that scrolls sideways when the phone is narrow. */
@Composable
private fun PhoneStatus(s: HomeUiState) {
    val p = LocalPalette.current
    val small = textSize(15.dp)
    Row(
        Modifier.fillMaxWidth().height(30.dp).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Most important first: a narrow phone scrolls the rest sideways.
        Text(s.time, fontSize = textSize(20.dp), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        if (s.warnings > 0) Badge("⚠ ${s.warnings}", DashColors.warn, small)
        if (s.demo) Badge("DEMO", DashColors.warn, small)
        s.voltage?.let { Chip(it.label, it.tone, small) }
        s.deviceTemp?.let { Chip(it.label, it.tone, small) }
        s.bluetooth?.let { Chip(it.label, it.tone, small) }
        Text(s.day, fontSize = small, color = p.muted.c(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 10.dp))
    }
}

/** The way to the 3D road view on phones (D81). */
@Composable
private fun WorldRow(onWorld: () -> Unit) {
    val p = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(p.card.c(), RoundedCornerShape(p.corner.dp))
            .focusRing(RoundedCornerShape(p.corner.dp))
            .clickable(onClick = onWorld)
            .padding(horizontal = 14.dp)
            .semantics { contentDescription = "Open the 3D road view" },
    ) {
        Text("🛣", fontSize = textSize(22.dp))
        Text(
            "3D road view", fontSize = textSize(17.dp), fontWeight = FontWeight.SemiBold, maxLines = 1,
            modifier = Modifier.padding(start = 10.dp).weight(1f),
        )
        Text("Open ›", fontSize = textSize(16.dp), color = p.accent.c(), maxLines = 1)
    }
}

/** Heading in words, and the way to the Map page (phones have no swipe pages). */
@Composable
private fun MapRow(s: HomeUiState, onMap: () -> Unit) {
    val p = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(p.card.c(), RoundedCornerShape(p.corner.dp))
            .focusRing(RoundedCornerShape(p.corner.dp))
            .clickable(onClick = onMap)
            .padding(horizontal = 14.dp)
            .semantics { contentDescription = "Open the map and compass" },
    ) {
        Text("🧭", fontSize = textSize(22.dp))
        Text(
            s.heading?.label ?: "Heading: waiting for GPS",
            fontSize = textSize(17.dp), fontWeight = FontWeight.SemiBold, maxLines = 1,
            color = s.heading?.let { toneColor(it.tone) } ?: p.muted.c(),
            modifier = Modifier.padding(start = 10.dp).weight(1f),
        )
        Text("Map ›", fontSize = textSize(16.dp), color = p.accent.c(), maxLines = 1)
    }
}

// ---------------------------------------------------------------- status bar

/** Time, day and date on the left; GPS, OBD, Bluetooth, voltage, device heat, warnings and DEMO on the right (plan 3.2). */
@Composable
internal fun StatusBar(
    s: HomeUiState, height: Dp, onTheme: () -> Unit, onObd: () -> Unit, onGps: () -> Unit,
    /** The 3D view / dials switch, when the world view can be shown. */
    extra: @Composable (TextUnit) -> Unit = {},
) {
    val p = LocalPalette.current
    val big = textSize(height * 0.62f)
    val small = textSize(height * 0.36f)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val roomy = maxWidth > 700.dp
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onTheme, modifier = Modifier.focusRing(CircleShape).size(height)) {
                Icon(KiteIcons.Palette, contentDescription = "Dashboard theme", tint = p.accent.c(), modifier = Modifier.size(height * 0.6f))
            }
            Text(s.time, fontSize = big, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            if (roomy) {
                Text(s.day, fontSize = small, color = p.muted.c(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 10.dp))
            }
            Spacer(Modifier.weight(1f))
            extra(small)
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
            .then(if (enabled) Modifier.focusRing().clickable(onClick = onClick) else Modifier)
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
internal fun textSize(d: Dp): TextUnit = with(LocalDensity.current) { d.toPx().toSp() }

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
internal fun LampRow(lamps: List<HomeLamp>, height: Dp, moving: Boolean, onLamp: (LampKind) -> Unit, perRow: Int = 0) {
    val n = if (perRow > 0) perRow else lamps.size.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lamps.chunked(n).forEach { row -> LampLine(row, n, height, moving, onLamp) }
    }
}

@Composable
private fun LampLine(lamps: List<HomeLamp>, slots: Int, height: Dp, moving: Boolean, onLamp: (LampKind) -> Unit) {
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
                    .then(if (!moving) Modifier.focusRing().clickable { onLamp(l.kind) } else Modifier)
                    .semantics { contentDescription = "${l.kind.label} lamp, ${l.state.name.lowercase()}" },
            ) {
                Text(text, fontSize = size, fontWeight = FontWeight.Bold, color = fg, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
        repeat(slots - lamps.size) { Spacer(Modifier.weight(1f)) }
    }
}

// ---------------------------------------------------------------- dock

@Composable
internal fun Dock(height: Dp, onCard: (HomeCard) -> Unit, perRow: Int = HomeCard.entries.size) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HomeCard.entries.chunked(perRow).forEach { DockLine(it, height, onCard) }
    }
}

@Composable
private fun DockLine(cards: List<HomeCard>, height: Dp, onCard: (HomeCard) -> Unit) {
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
        cards.forEach { c ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f).fillMaxHeight().focusRing().clickable { onCard(c) },
            ) {
                Text(c.icon, fontSize = icon, maxLines = 1)
                Text(c.label, fontSize = label, color = p.muted.c(), maxLines = 1, softWrap = false)
            }
        }
    }
}

// ---------------------------------------------------------------- card overlay

/**
 * A detail card over Home (owner, 18 Dec 2026): about 80% of the screen, and everything in it fits
 * without scrolling. Its "More" button opens the same card as a full page with every detail, which
 * may scroll. Closed with ✕, Back or a tap outside; Back on the full page returns to the card.
 */
@Composable
internal fun CardOverlay(c: HomeCard, full: Boolean, onBack: () -> Unit, onClose: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    val phone = LocalUiProfile.current.profile == UiProfile.PHONE
    BackHandler(onBack = onBack)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        val size = when {
            full -> Modifier.fillMaxSize()
            phone -> Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.88f)
            else -> Modifier.fillMaxWidth(0.86f).fillMaxHeight(0.88f)
        }
        Column(
            size
                .background(p.background.c(), RoundedCornerShape(if (full) 0.dp else p.corner.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (full) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to the ${c.label} card")
                    }
                }
                Text(
                    if (full) "${c.label}: all details" else "${c.icon}  ${c.label}",
                    fontWeight = FontWeight.Bold, color = p.accent.c(), modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                IconButton(onClick = onClose) {
                    Text("✕", textAlign = TextAlign.Center, modifier = Modifier.width(24.dp))
                }
            }
            if (full) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) { content() }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f)) { content() }
            }
        }
    }
}
