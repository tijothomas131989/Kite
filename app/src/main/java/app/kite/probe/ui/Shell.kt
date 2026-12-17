package app.kite.probe.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.Verdict
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.location.GpsMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.trip.Drive
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** True inside the app shell: [Page] then draws no bar of its own. */
val LocalInShell = compositionLocalOf { false }

/** The five places in the bottom bar. [lockedWhileMoving] tabs are forms: parked car or passenger only (rule 4). */
enum class Tab(val screen: Screen, val label: String, val lockedWhileMoving: Boolean) {
    DASH(Screen.DASHBOARD, "Dash", false),
    PAPERS(Screen.PAPERS, "Papers", true),
    EXPENSES(Screen.EXPENSES, "Expenses", true),
    HEALTH(Screen.HEALTH, "Health", true),
    MORE(Screen.SETTINGS, "More", false),
    ;

    companion object {
        fun of(screen: Screen): Tab? = entries.firstOrNull { it.screen == screen }
    }
}

/**
 * Frame for the five main places: a centred app bar (theme on the left, OBD
 * and GPS as status icons on the right) and a bottom bar. Detail screens
 * opened from here use [Page] with a back arrow instead.
 */
@Composable
fun AppShell(
    tab: Tab,
    onTab: (Tab) -> Unit,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    content: @Composable () -> Unit,
) {
    val pal = LocalPalette.current
    val moving = Drive.isMoving()
    // A form left open when the car starts to move goes back to the dashboard.
    LaunchedEffect(moving, tab) { if (moving && tab.lockedWhileMoving) onTab(Tab.DASH) }
    // Car unit, tablet and TV (plan 3.3): the tabs move to a side rail so Home gets the
    // full height, and Home draws its own status bar instead of the app bar.
    val wideProfile = LocalUiProfile.current.profile != UiProfile.PHONE
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = pal.text.c(),
        modifier = Modifier.background(Brush.verticalGradient(listOf(pal.background.c(), pal.background2.c()))),
        topBar = { if (!(wideProfile && tab == Tab.DASH)) KiteTopBar(onTheme, onObd, onGps) },
        bottomBar = { if (!wideProfile) KiteBottomBar(tab, moving, onTab) },
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            if (wideProfile) KiteRail(tab, moving, onTab)
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalInShell provides true) { content() }
            }
        }
    }
}

@Composable
private fun KiteRail(tab: Tab, moving: Boolean, onTab: (Tab) -> Unit) {
    val pal = LocalPalette.current
    val verdict = Health.now().verdict
    NavigationRail(containerColor = pal.card.c(), contentColor = pal.text.c()) {
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly) {
            Tab.entries.forEach { t ->
                NavigationRailItem(
                    selected = t == tab,
                    onClick = { if (t != tab) onTab(t) },
                    enabled = !(moving && t.lockedWhileMoving),
                    icon = { TabIcon(t, verdict) },
                    label = { Text(t.label, fontSize = 12.sp, maxLines = 1) },
                    colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = pal.accent.c(),
                        selectedTextColor = pal.accent.c(),
                        indicatorColor = pal.accent.c().copy(alpha = 0.18f),
                        unselectedIconColor = pal.muted.c(),
                        unselectedTextColor = pal.muted.c(),
                        disabledIconColor = pal.muted.c().copy(alpha = 0.35f),
                        disabledTextColor = pal.muted.c().copy(alpha = 0.35f),
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KiteTopBar(onTheme: () -> Unit, onObd: () -> Unit, onGps: () -> Unit) {
    val pal = LocalPalette.current
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    var clock by remember { mutableStateOf("") }
    if (wide) {
        LaunchedEffect(Unit) {
            val fmt = DateTimeFormatter.ofPattern("HH:mm")
            while (true) {
                clock = LocalTime.now().format(fmt)
                delay(5_000)
            }
        }
    }
    CenterAlignedTopAppBar(
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(AppBrand.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text(Drive.profile.name, fontSize = 12.sp, color = pal.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            IconButton(onClick = onTheme) { Icon(KiteIcons.Palette, contentDescription = "Dashboard theme", tint = pal.accent.c()) }
        },
        actions = {
            if (wide && clock.isNotEmpty()) Text(clock, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 4.dp))
            val (obdColor, obdText) = obdIcon()
            StatusIcon(KiteIcons.Bluetooth, obdColor, obdText, onObd)
            val (gpsColor, gpsText) = gpsIcon()
            StatusIcon(Icons.Filled.LocationOn, gpsColor, gpsText, onGps)
        },
        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
            containerColor = Color.Transparent,
            titleContentColor = pal.text.c(),
            actionIconContentColor = pal.text.c(),
            navigationIconContentColor = pal.text.c(),
        ),
    )
}

/** A status icon with a small coloured dot: green live, amber demo or retrying, blue searching, grey off, red stopped. */
@Composable
private fun StatusIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, color: Color, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Box {
            Icon(icon, contentDescription = description, tint = color, modifier = Modifier.size(24.dp))
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(8.dp)
                    .background(color, CircleShape),
            )
        }
    }
}

private fun obdIcon(): Pair<Color, String> = when {
    ObdManager.isDemo -> DashColors.warn to "OBD: demo car"
    ObdManager.state == ObdState.RUNNING -> DashColors.ok to "OBD: live"
    ObdManager.state == ObdState.RETRYING -> DashColors.warn to "OBD: reconnecting"
    ObdManager.state == ObdState.CONNECTING || ObdManager.state == ObdState.STARTING -> DashColors.cold to "OBD: connecting"
    ObdManager.state == ObdState.FAILED -> DashColors.bad to "OBD: stopped"
    else -> DashColors.off to "OBD: off"
}

private fun gpsIcon(): Pair<Color, String> = when {
    !GpsMonitor.running -> DashColors.off to "GPS: off"
    GpsMonitor.fix == null -> DashColors.cold to "GPS: searching"
    else -> DashColors.ok to "GPS: ${GpsMonitor.satellitesUsed ?: 0} satellites"
}

@Composable
private fun KiteBottomBar(tab: Tab, moving: Boolean, onTab: (Tab) -> Unit) {
    val pal = LocalPalette.current
    val verdict = Health.now().verdict
    NavigationBar(containerColor = pal.card.c(), contentColor = pal.text.c(), tonalElevation = 0.dp) {
        Tab.entries.forEach { t ->
            NavigationBarItem(
                selected = t == tab,
                onClick = { if (t != tab) onTab(t) },
                enabled = !(moving && t.lockedWhileMoving),
                icon = { TabIcon(t, verdict) },
                label = { Text(t.label, fontSize = 12.sp, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = pal.accent.c(),
                    selectedTextColor = pal.accent.c(),
                    indicatorColor = pal.accent.c().copy(alpha = 0.18f),
                    unselectedIconColor = pal.muted.c(),
                    unselectedTextColor = pal.muted.c(),
                    disabledIconColor = pal.muted.c().copy(alpha = 0.35f),
                    disabledTextColor = pal.muted.c().copy(alpha = 0.35f),
                ),
            )
        }
    }
}

@Composable
private fun TabIcon(t: Tab, verdict: Verdict) {
    when (t) {
        Tab.DASH -> Icon(KiteIcons.Car, contentDescription = null)
        Tab.PAPERS -> Icon(Icons.Filled.DateRange, contentDescription = null)
        Tab.EXPENSES -> Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Text("₹", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Tab.HEALTH -> Box {
            Icon(Icons.Filled.Favorite, contentDescription = null)
            // A dot in the verdict colour when something needs attention.
            if (verdict == Verdict.STOP || verdict == Verdict.FIX_SOON || verdict == Verdict.WATCH) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(9.dp)
                        .background(verdictColor(verdict), CircleShape),
                )
            }
        }
        Tab.MORE -> Icon(Icons.Filled.Menu, contentDescription = null)
    }
}
