package app.kite.probe.presentation.home

import app.kite.probe.trip.Drive
import app.kite.probe.ui.CarAngle
import app.kite.probe.ui.CarPicture
import app.kite.probe.ui.HomeIcons
import app.kite.probe.ui.HaloText
import app.kite.probe.ui.HaloIcon
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalDensity
import app.kite.probe.ui.NextTurnCard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import app.kite.probe.ui.focusRing

/** The 8 detail cards behind the dock (plan 1.4, 3.4). */
enum class HomeCard(val label: String) {
    ENGINE("Engine"),
    FUEL("Fuel"),
    TEMPS("Temps"),
    TRIP("Trip"),
    ELECTRICAL("Electrical"),
    MOTION("Motion"),
    CAMERAS("Cameras"),
    CODES("Codes"),
    ;

    val icon: ImageVector
        get() = when (this) {
            ENGINE -> HomeIcons.Engine
            FUEL -> HomeIcons.Fuel
            TEMPS -> HomeIcons.Thermometer
            TRIP -> HomeIcons.Route
            ELECTRICAL -> HomeIcons.Battery
            MOTION -> HomeIcons.Motion
            CAMERAS -> HomeIcons.Camera
            CODES -> HomeIcons.Warning
        }
}

/** The icon of a reading, so Home can show it without its name. */
internal fun readingIcon(label: String): ImageVector = when (label) {
    "Fuel" -> HomeIcons.Fuel
    "Coolant" -> HomeIcons.Thermometer
    "Trip" -> HomeIcons.Route
    "Range" -> HomeIcons.Range
    "ODO" -> HomeIcons.Odometer
    else -> HomeIcons.Battery
}

/**
 * Home (plan 3.3, 3.10). Car unit, tablet or TV: no scrolling, every part sized
 * from the screen, full screen (3.12). Status bar on top, the detail cards in a
 * column on the left, one button on the right that changes the view (D156).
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
    /** Kite as the home screen: the other apps. */
    onApps: () -> Unit = {},
    /** The Recording page. */
    onRecording: () -> Unit = {},
    /** Choosing a destination. */
    onDirections: () -> Unit = {},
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
    var phoneCameras by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(requestedCard) {
        requestedCard?.let { name ->
            // "ENGINE" opens the card; "ENGINE:full" its More page (CI screenshots and crash hunt, D72).
            HomeCard.entries.firstOrNull { it.name == name.substringBefore(':') }?.let { open = it; full = name.endsWith(":full") }
            onRequestTaken()
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (phone) {
            PhoneHomeContent(
                s, onLamp, onMap, onWorld = { phoneWorld = true }, onCameras = { phoneCameras = true }, onDirections = onDirections,
            ) { open = it; full = false }
        } else {
            TabletHomeContent(s, onTheme, onObd, onGps, onLamp, onMaps, onReality, onApps, onRecording, onDirections) { open = it; full = false }
        }
        if (phone && phoneCameras) PhoneCameras(onClose = { phoneCameras = false }, onReality = { phoneCameras = false; onReality() })
        // Phones (D81): the 3D road view full screen, over Home.
        if (phone && phoneWorld) PhoneWorld(s, onClose = { phoneWorld = false }, onMaps = { phoneWorld = false; onMaps() }, onReality = { phoneWorld = false; onReality() })
        open?.let { c ->
            CardOverlay(c, full, onBack = { if (full) full = false else open = null }, onClose = { open = null; full = false }) {
                card(c, full) { full = true }
            }
        }
    }
}

/** The view button with its two arrows on wide Home; also what the dials leave free for it. */
// Narrow, so the arrows sit close to their button and the button close to the screen's edge;
// the arrows are made tall instead, to stay easy to hit.
internal val ARROW_WIDTH = 30.dp
internal val MODE_WIDTH = 44.dp
internal val SWITCHER_WIDTH = ARROW_WIDTH * 2 + MODE_WIDTH

/** Sizes for one screen, in dp: the status bar, the card rail on the left, the two dials of the Dials view. */
internal data class HomeSizes(val status: Dp, val rail: Dp, val gauge: Dp, val gap: Dp)

internal fun homeSizes(width: Dp, height: Dp): HomeSizes {
    val gap = (height * 0.015f).coerceIn(4.dp, 12.dp)
    val status = (height * 0.085f).coerceIn(30.dp, 56.dp)
    val rail = (height * 0.12f).coerceIn(48.dp, 64.dp)
    // 2 dp spare so rounding to whole pixels never pushes anything off the screen.
    val free = height - status - gap * 3 - 2.dp
    // Both dials share the width with the rail, the view button and the readings between them.
    val gauge = minOf(free, (width - rail - SWITCHER_WIDTH) * 0.33f).coerceAtLeast(120.dp)
    return HomeSizes(status, rail, gauge, gap)
}

/**
 * Phone Home (plan 3.10): the same parts as the tablet, stacked and scrolling,
 * as bare icons (D159). The app bar above already shows the theme, OBD and GPS
 * buttons.
 */
@Composable
internal fun PhoneHomeContent(
    s: HomeUiState,
    onLamp: (LampKind) -> Unit,
    onMap: () -> Unit,
    onWorld: () -> Unit,
    onCameras: () -> Unit,
    onDirections: () -> Unit,
    onCard: (HomeCard) -> Unit,
) = HaloText {
    val p = LocalPalette.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = 10.dp
        val gauge = ((maxWidth - gap * 3) / 2).coerceIn(120.dp, 260.dp)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            PhoneStatus(s) { onLamp(worstLamp(s.lamps)) }
            CarPicture(CarAngle.FRONT_RIGHT, Drive.profile.colourHex, Modifier.fillMaxWidth().heightIn(max = 260.dp).aspectRatio(16f / 9f))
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
            Readings(s.readings, Modifier.fillMaxWidth())
            NextTurnCard(Modifier.fillMaxWidth(), bare = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconTap(HomeIcons.Map, "Open the map and compass", p.accent.c(), onClick = onMap)
                IconTap(HomeIcons.GoTo, "Open the directions", p.accent.c(), onClick = onDirections)
                IconTap(HomeIcons.Route, "Open the 3D road view", p.accent.c(), onClick = onWorld)
                IconTap(HomeIcons.Fisheye, "Open the camera views", p.accent.c(), onClick = onCameras)
            }
            Dock(56.dp, onCard, perRow = 4)
        }
    }
}

/** A bare icon that can be tapped, at least 48 dp to the finger. */
@Composable
internal fun IconTap(
    icon: ImageVector,
    says: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(if (enabled) Modifier.focusRing(CircleShape).clickable(onClick = onClick) else Modifier)
            .semantics { contentDescription = says },
    ) {
        HaloIcon(icon, if (enabled) tint else LocalPalette.current.muted.c(), size)
    }
}

/** A row of status icons that scrolls sideways when the phone is narrow. */
@Composable
private fun PhoneStatus(s: HomeUiState, onWarnings: () -> Unit) {
    val p = LocalPalette.current
    val small = textSize(15.dp)
    Row(
        Modifier.fillMaxWidth().height(32.dp).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Most important first: a narrow phone scrolls the rest sideways.
        Text(s.time, fontSize = textSize(20.dp), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, color = p.text.c())
        WarningIcon(s, small, onWarnings)
        if (s.demo) Demo(small)
        s.heading?.let { StatusIcon(HomeIcons.Heading, it, small, turn = s.headingDegrees) }
        s.voltage?.let { StatusIcon(HomeIcons.Battery, it, small) }
        s.deviceTemp?.let { StatusIcon(HomeIcons.DeviceHeat, it, small) }
        s.bluetooth?.let { StatusIcon(KiteIcons.Bluetooth, it, small) }
    }
}

// ---------------------------------------------------------------- status bar

/**
 * Theme and time in the top left corner; GPS, heading, OBD, Bluetooth, voltage,
 * device heat, warnings and DEMO as icons in the top right (plan 3.2, D159).
 */
@Composable
internal fun StatusBar(
    s: HomeUiState, height: Dp, onTheme: () -> Unit, onObd: () -> Unit, onGps: () -> Unit,
    onWarnings: () -> Unit,
    /** The recording icon on wide screens. */
    extra: @Composable (TextUnit) -> Unit = {},
) {
    val p = LocalPalette.current
    val big = textSize(height * 0.62f)
    val small = textSize(height * 0.36f)
    Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        IconTap(KiteIcons.Palette, "Dashboard theme", p.accent.c(), Modifier.size(height), height * 0.6f, onClick = onTheme)
        Text(s.time, fontSize = big, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, color = p.text.c())
        Spacer(Modifier.weight(1f))
        extra(small)
        StatusIcon(if (s.gps.tone == Tone.OFF) HomeIcons.GpsOff else HomeIcons.Gps, s.gps, small, enabled = !s.moving, onClick = onGps)
        s.heading?.let { StatusIcon(HomeIcons.Heading, it, small, turn = s.headingDegrees) }
        StatusIcon(HomeIcons.Obd, s.obd.copy(short = null), small, enabled = !s.moving, onClick = onObd)
        s.bluetooth?.let { StatusIcon(KiteIcons.Bluetooth, it, small) }
        s.voltage?.let { StatusIcon(HomeIcons.Battery, it, small) }
        s.deviceTemp?.let { StatusIcon(HomeIcons.DeviceHeat, it, small) }
        WarningIcon(s, small, onWarnings)
        if (s.demo) Demo(small)
    }
}

/** One state as an icon in its colour, with a short value beside it when there is one. */
@Composable
private fun StatusIcon(icon: ImageVector, chip: StatusChip, size: TextUnit, enabled: Boolean = false, turn: Float = 0f, onClick: () -> Unit = {}) {
    val p = LocalPalette.current
    val color = if (chip.tone == Tone.OFF) p.muted.c() else toneColor(chip.tone)
    val side = with(LocalDensity.current) { size.toDp() } * 1.25f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .then(if (enabled) Modifier.focusRing().clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 5.dp, vertical = 4.dp)
            .semantics(mergeDescendants = true) { contentDescription = "${chip.label}, ${chip.tone.name.lowercase()}" },
    ) {
        HaloIcon(icon, color, side, turn = turn)
        chip.short?.let { Text(it, fontSize = size, color = p.text.c(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 3.dp)) }
    }
}

@Composable
private fun Demo(size: TextUnit) {
    Text("DEMO", fontSize = size, fontWeight = FontWeight.Bold, color = DashColors.warn, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 6.dp, end = 4.dp))
}

/** How many warnings there are, red when one is serious. A tap opens them, only when parked. */
@Composable
private fun WarningIcon(s: HomeUiState, size: TextUnit, onOpen: () -> Unit) {
    if (s.warnings <= 0) return
    val tone = if (s.lamps.any { it.state == LampState.BAD }) Tone.BAD else Tone.WARN
    StatusIcon(HomeIcons.Warning, StatusChip("${s.warnings} warnings. Open them", tone, "${s.warnings}"), size, enabled = !s.moving, onClick = onOpen)
}

/** What a tap on the warning count opens: the worst warning's page, else the car's health (a hot tablet). */
internal fun worstLamp(lamps: List<HomeLamp>): LampKind =
    (lamps.firstOrNull { it.state == LampState.BAD } ?: lamps.firstOrNull { it.state == LampState.WARN })?.kind ?: LampKind.HOT

@Composable
internal fun toneColor(t: Tone): Color {
    val p = LocalPalette.current
    return when (t) {
        Tone.OFF -> p.muted.c()
        Tone.SEARCHING -> p.cold.c()
        Tone.OK -> p.ok.c()
        Tone.WARN -> p.warn.c()
        Tone.BAD -> p.bad.c()
    }
}

/** dp to sp that ignores the font scale, so text always fits the box it was sized for. */
@Composable
internal fun textSize(d: Dp): TextUnit = with(LocalDensity.current) { d.toPx().toSp() }

// ---------------------------------------------------------------- middle

/** The readings one under the other: icon, value and (for fuel and coolant) a thin bar. */
@Composable
internal fun MiddleColumn(readings: List<Reading>, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val row = maxHeight / readings.size.coerceAtLeast(1)
        val value = minOf(row * 0.46f, maxWidth * 0.13f)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally) {
            readings.forEach { ReadingItem(it, value) }
        }
    }
}

/** The readings side by side (phones). */
@Composable
internal fun Readings(readings: List<Reading>, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly) {
        readings.forEach { ReadingItem(it, 17.dp) }
    }
}

@Composable
internal fun ReadingItem(r: Reading, value: Dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val alarm = r.tone == Tone.BAD || r.tone == Tone.WARN
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = "${r.label} ${r.value}" },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HaloIcon(readingIcon(r.label), if (alarm) toneColor(r.tone) else p.accent.c(), value * 1.1f)
            Text(
                r.value, fontSize = textSize(value), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                color = if (alarm) toneColor(r.tone) else p.text.c(), modifier = Modifier.padding(start = 6.dp),
            )
        }
        r.fraction?.let { f ->
            Box(Modifier.padding(top = 2.dp).width(value * 3.6f).height(3.dp).background(p.track.c(), RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(toneColor(r.tone), RoundedCornerShape(2.dp)))
            }
        }
    }
}

// ---------------------------------------------------------------- dock

@Composable
internal fun Dock(height: Dp, onCard: (HomeCard) -> Unit, perRow: Int = HomeCard.entries.size) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HomeCard.entries.chunked(perRow).forEach { line ->
            Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                line.forEach { c -> IconTap(c.icon, c.label, p.accent.c(), Modifier.weight(1f)) { onCard(c) } }
            }
        }
    }
}

/** The same cards as a column of icons on the left edge of wide screens, clear of the road ahead. */
@Composable
internal fun SideRail(width: Dp, onCard: (HomeCard) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    BoxWithConstraints(modifier.width(width).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
        // Eight to the height; a tall screen keeps them together instead of spreading them out.
        val row = minOf(maxHeight / HomeCard.entries.size, 64.dp)
        val icon = minOf(row * 0.52f, 30.dp)
        Column(Modifier.width(width)) {
            HomeCard.entries.forEach { c ->
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier.width(width).height(row).focusRing().clickable { onCard(c) }
                        .semantics(mergeDescendants = true) { contentDescription = c.label },
                ) {
                    HaloIcon(c.icon, p.accent.c(), icon, Modifier.padding(start = 2.dp))
                }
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
                if (!full) Icon(c.icon, contentDescription = null, tint = p.accent.c(), modifier = Modifier.padding(start = 8.dp).size(24.dp))
                Text(
                    if (full) "${c.label}: all details" else c.label,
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
