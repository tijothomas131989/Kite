package app.kite.probe.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.Verdict
import app.kite.probe.domain.model.KitePage
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.domain.usecase.MovingRule
import app.kite.probe.location.GpsMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.trip.Drive
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop

/** True inside the app shell: [Page] then draws no bar of its own. */
val LocalInShell = compositionLocalOf { false }

/** Height the floating page dots take at the bottom of a full-screen page; 0 where there are none. */
val LocalDotsSpace = compositionLocalOf { 0.dp }

private val DOTS_HEIGHT = 28.dp

/**
 * The main places. Phones show the six with [onPhoneBar] in the bottom bar;
 * car units, tablets and TV swipe between the [KitePage]s (plan 3.5).
 * [lockedWhileMoving] tabs are forms: parked car or passenger only (rule 4).
 */
enum class Tab(val screen: Screen, val label: String, val lockedWhileMoving: Boolean, val onPhoneBar: Boolean = true) {
    DASH(Screen.DASHBOARD, "Dash", false),
    PAPERS(Screen.PAPERS, "Papers", true),
    FILES(Screen.FILES, "Files", true),
    EXPENSES(Screen.EXPENSES, "Expenses", true),
    HEALTH(Screen.HEALTH, "Health", true),
    MORE(Screen.SETTINGS, "More", false),
    MAP(Screen.MAP, "Map", false, onPhoneBar = false),
    ;

    /** The swipe page this tab lives on: Papers sits inside Car health (plan 1.4). */
    val page: KitePage
        get() = when (this) {
            DASH -> KitePage.HOME
            PAPERS, HEALTH -> KitePage.HEALTH
            EXPENSES -> KitePage.EXPENSES
            FILES -> KitePage.FILES
            MORE -> KitePage.SETTINGS
            MAP -> KitePage.MAP
        }

    companion object {
        fun of(screen: Screen): Tab? = entries.firstOrNull { it.screen == screen }

        fun of(page: KitePage): Tab = when (page) {
            KitePage.MAP -> MAP
            KitePage.HOME -> DASH
            KitePage.HEALTH -> HEALTH
            KitePage.SETTINGS -> MORE
            KitePage.EXPENSES -> EXPENSES
            KitePage.FILES -> FILES
        }
    }
}

/**
 * Frame for the main places. Phones: a centred app bar (theme on the left,
 * OBD and GPS as status icons on the right) and a bottom bar. Car units,
 * tablets and TV: swipe pages with page dots (plan 3.5); Home draws its own
 * status bar. Detail screens opened from here use [Page] with a back arrow.
 * [content] draws the page of the tab it is given.
 */
@Composable
fun AppShell(
    tab: Tab,
    onTab: (Tab) -> Unit,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    content: @Composable (Tab) -> Unit,
) {
    val pal = LocalPalette.current
    val moving = Drive.isMoving()
    val wideProfile = LocalUiProfile.current.profile != UiProfile.PHONE
    // Phone: a form left open when the car starts to move goes back to the dashboard.
    // Swipe pages instead show "Park to use this page" (plan 3.5).
    LaunchedEffect(moving, tab, wideProfile) { if (!wideProfile && moving && tab.lockedWhileMoving) onTab(Tab.DASH) }
    val background = Modifier.background(Brush.verticalGradient(listOf(pal.background.c(), pal.background2.c())))
    if (wideProfile) {
        PagerShell(tab, onTab, moving, background, onTheme, onObd, onGps, content)
        return
    }
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = pal.text.c(),
        modifier = background,
        // The Map is full screen: its status icons float over the map instead.
        topBar = { if (tab != Tab.MAP) KiteTopBar(onTheme, onObd, onGps) },
        bottomBar = { KiteBottomBar(tab, moving, onTab) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            CompositionLocalProvider(LocalInShell provides true) { content(tab) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagerShell(
    tab: Tab,
    onTab: (Tab) -> Unit,
    moving: Boolean,
    background: Modifier,
    onTheme: () -> Unit,
    onObd: () -> Unit,
    onGps: () -> Unit,
    content: @Composable (Tab) -> Unit,
) {
    val pal = LocalPalette.current
    val pages = KitePage.entries
    val pager = rememberPagerState(initialPage = tab.page.ordinal) { pages.size }
    val currentTab by rememberUpdatedState(tab)
    // Tab chosen in code (a lamp, Back, a shared SMS): move the pager there.
    LaunchedEffect(tab.page) {
        // Instant, not animated: on TV, D-pad focus on the page passed on the way
        // could pull the pager back (the TV screenshot of Map showed Home).
        if (pager.currentPage != tab.page.ordinal) pager.scrollToPage(tab.page.ordinal)
    }
    // Swiped by hand: tell the app which place is open.
    LaunchedEffect(pager) {
        // drop(1): the first value is where the pager started, not a swipe. Acting on it
        // could undo a jump made at the same moment (the TV screenshot opened Home, not Map).
        snapshotFlow { pager.settledPage }.drop(1).collect { i ->
            if (pages[i] != currentTab.page) onTab(Tab.of(pages[i]))
        }
    }
    val onHome = pages[pager.settledPage] == KitePage.HOME
    // Home and the Map are full screen: no top bar, and the page dots float over them, with no
    // strip of their own behind.
    val onMap = pages[pager.settledPage] == KitePage.MAP
    val tv = LocalUiProfile.current.profile == UiProfile.TV
    val focus = LocalFocusManager.current
    // D-pad left/right (plan 3.11): move focus inside the page; at its edge, open the page beside it.
    val pageKeys = Modifier.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        val (dir, step) = when (e.key) {
            Key.DirectionLeft -> FocusDirection.Left to -1
            Key.DirectionRight -> FocusDirection.Right to 1
            else -> return@onKeyEvent false
        }
        if (!focus.moveFocus(dir)) {
            currentTab.page.beside(step)?.let { next ->
                // The old page's focus would stay behind; the next key press starts on the new page.
                focus.clearFocus()
                onTab(Tab.of(next))
            }
        }
        true
    }
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = pal.text.c(),
        // TV safe margins (plan 3.11): keep clear of the screen edge some TVs cut off.
        modifier = background.then(if (tv) Modifier.padding(horizontal = 48.dp, vertical = 27.dp) else Modifier),
        topBar = { if (!onHome && !onMap) KiteTopBar(onTheme, onObd, onGps) },
    ) { padding ->
        // On TV the focused button would pull its page back into view and undo a
        // page change (the TV screenshot of Map showed Home). Pages change only by
        // swipe, dots or code; focus still scrolls the lists inside a page.
        val inside = LocalBringIntoViewSpec.current
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoPageScroll) {
            HorizontalPager(pager, Modifier.fillMaxSize().padding(padding).then(pageKeys), key = { pages[it].name }) { i ->
                val page = pages[i]
                CompositionLocalProvider(LocalBringIntoViewSpec provides inside) {
                    // Home and the Map draw under the dots; other pages end above them.
                    val under = page == KitePage.HOME || page == KitePage.MAP
                    Box(Modifier.fillMaxSize().padding(bottom = if (under) 0.dp else DOTS_HEIGHT)) {
                        if (MovingRule.locked(page, moving)) {
                            ParkToUse(page)
                        } else {
                            CompositionLocalProvider(
                                LocalInShell provides true,
                                LocalDotsSpace provides if (page == KitePage.HOME) DOTS_HEIGHT else 0.dp,
                            ) { content(Tab.of(page)) }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxSize().padding(padding)) {
                PageDots(
                    pages[pager.settledPage],
                    Modifier.align(Alignment.BottomCenter).padding(bottom = if (onMap) 6.dp else 0.dp),
                    overPicture = onHome || onMap,
                ) { onTab(Tab.of(it)) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private object NoPageScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/** Shown instead of a form page while the car moves (rule 4). */
@Composable
private fun ParkToUse(page: KitePage) {
    val pal = LocalPalette.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(page.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = pal.muted.c())
        Text("Park to use this page", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Text("Swipe back to Home while driving.", fontSize = 16.sp, color = pal.muted.c(), modifier = Modifier.padding(top = 8.dp))
    }
}

/** One dot per page, the open one wider, and its name. Each dot opens its page (D-pad and TV too). */
@Composable
private fun PageDots(
    current: KitePage,
    modifier: Modifier,
    overPicture: Boolean,
    onPage: (KitePage) -> Unit,
) {
    val pal = LocalPalette.current
    Row(
        modifier.height(DOTS_HEIGHT),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitePage.entries.forEach { p ->
            val on = p == current
            Box(
                Modifier
                    .focusRing(CircleShape)
                    .clickable(onClickLabel = p.title) { onPage(p) }
                    .padding(horizontal = 6.dp, vertical = 8.dp)
                    .size(width = if (on) 22.dp else 8.dp, height = 8.dp)
                    .then(if (overPicture) Modifier.border(1.dp, Color.Black.copy(alpha = 0.5f), CircleShape) else Modifier)
                    .background(if (on) pal.accent.c() else if (overPicture) MapInk.copy(alpha = 0.8f) else pal.muted.c().copy(alpha = 0.5f), CircleShape)
                    .semantics { contentDescription = p.title },
            )
        }
        // Home shows icons only (D159): no name beside its dots. Over the map: white text with a
        // shadow and no box behind (owner, 18 Dec).
        if (current == KitePage.MAP) Text(current.title, style = mapText(13.sp), modifier = Modifier.padding(start = 10.dp))
        else if (current != KitePage.HOME) Text(current.title, fontSize = 13.sp, color = pal.muted.c(), modifier = Modifier.padding(start = 10.dp))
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
            // The app's logo and name, centred, the car's name under them (owner, 18 Dec 2026).
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(app.kite.probe.R.drawable.app_logo),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)),
                    )
                    Text(AppBrand.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(start = 8.dp))
                }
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

/** Theme, OBD and GPS as bare icons over the full-screen map, close together (owner, 18 Dec). */
@Composable
internal fun MapStatusIcons(onTheme: () -> Unit, onObd: () -> Unit, onGps: () -> Unit) {
    val pal = LocalPalette.current
    Row {
        BareIcon(KiteIcons.Palette, "Dashboard theme", tint = pal.accent.c(), onClick = onTheme)
        // "Off" grey is too dark over the map: a white icon with a grey dot instead.
        val (obdColor, obdText) = obdIcon()
        BareIcon(KiteIcons.Bluetooth, obdText, tint = if (obdColor == DashColors.off) MapInk else obdColor, dot = if (obdColor == DashColors.off) Color.Gray else obdColor, onClick = onObd)
        val (gpsColor, gpsText) = gpsIcon()
        BareIcon(Icons.Filled.LocationOn, gpsText, tint = if (gpsColor == DashColors.off) MapInk else gpsColor, dot = if (gpsColor == DashColors.off) Color.Gray else gpsColor, onClick = onGps)
    }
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
    ObdManager.state == ObdState.FAILED -> DashColors.bad to "OBD: not connected"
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
        Tab.entries.filter { it.onPhoneBar }.forEach { t ->
            NavigationBarItem(
                selected = t == tab,
                onClick = { if (t != tab) onTab(t) },
                enabled = !(moving && t.lockedWhileMoving),
                icon = { TabIcon(t, verdict) },
                // Six places: a little smaller, so "Expenses" fits a 360 dp phone.
                label = { Text(t.label, fontSize = 11.sp, maxLines = 1, softWrap = false) },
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
        Tab.FILES -> Icon(KiteIcons.Folder, contentDescription = null)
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
        Tab.MAP -> Icon(Icons.Filled.LocationOn, contentDescription = null)
    }
}
