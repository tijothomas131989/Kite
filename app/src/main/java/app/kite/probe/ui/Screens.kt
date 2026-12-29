package app.kite.probe.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.AutoStart
import app.kite.probe.BuildConfig
import app.kite.probe.R
import app.kite.probe.camera.CameraRunner
import app.kite.probe.core.CodecNames
import app.kite.probe.core.Show
import app.kite.probe.domain.model.LampKind
import app.kite.probe.domain.model.ProfileDecision
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.export.Exporter
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.CrashLog
import app.kite.probe.log.SessionLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.presentation.home.KiteHome
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.presentation.settings.choiceName
import app.kite.probe.presentation.settings.profileName
import app.kite.probe.report.Codec
import app.kite.probe.report.Status
import app.kite.probe.stress.StressRunner
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Screen {
    DASHBOARD, SETTINGS, DEVICE, GRAPHICS, CAMERAS, SENSORS, LOCATION, OBD, CAR_PROFILE, CROSS_CHECK, STRESS, REPORT, THEMES, PAPERS, EXPENSES, HEALTH, LICENCES, PRIVACY, SCREEN_LAYOUT, OBD_HELPER, MAP, MAPS, BACKUP, PROFILE, FAMILY, FILES, REALITY, CAR_CHECK, RECORDING, SETUP, APPS, DIRECTIONS
}

/**
 * Routing: the car dashboard is home. A small back stack kept as
 * "DASHBOARD,SETTINGS,OBD" survives rotation and process death. Back pops one
 * screen; on the dashboard it leaves the app as usual.
 */
@Composable
fun ProbeApp(buildLabel: String) {
    var stack by rememberSaveable { mutableStateOf(Screen.DASHBOARD.name) }
    val screen = runCatching { Screen.valueOf(stack.substringAfterLast(',')) }.getOrDefault(Screen.DASHBOARD)
    val open = { s: Screen -> stack = "$stack,${s.name}" }
    val back = { stack = stack.substringBeforeLast(',', Screen.DASHBOARD.name) }
    // Debug screenshots (D41): CI asks for a screen with an intent extra.
    LaunchedEffect(ScreenshotHook.requestedStack) {
        ScreenshotHook.requestedStack?.let { stack = it; ScreenshotHook.requestedStack = null }
    }
    // First start: explain the app and each permission before Android asks (D41).
    if (!WelcomeStore.done) {
        WelcomeScreen()
        return
    }
    StartupPermissions()
    val appContext = LocalContext.current
    // First start: after the welcome, set up once (permissions, pendrive, home screen, OBD).
    LaunchedEffect(Unit) {
        app.kite.probe.drive.DriveSettings.load(appContext)
        if (!app.kite.probe.drive.DriveSettings.setupDone && !app.kite.probe.trip.Drive.isMoving() && screen == Screen.DASHBOARD) {
            WelcomeStore.openObdWizard = false
            open(Screen.SETUP)
        }
    }
    // The status bar OBD icon opens the wizard until an adapter is set up, then the OBD screen.
    val openObd = {
        val none = ObdManager.state == ObdState.OFF && !ObdManager.isDemo && !ObdManager.hasSavedAdapter(appContext)
        open(if (none) Screen.OBD_HELPER else Screen.OBD)
    }
    // Keep the screen on while cameras record: Android takes the camera away
    // when the screen locks (the phone report lost camera 0 after 200 s).
    val view = LocalView.current
    val keepOn = StressRunner.running || CameraRunner.running
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    val tab = Tab.of(screen)
    val selectTab = { t: Tab -> stack = if (t == Tab.DASH) Screen.DASHBOARD.name else "${Screen.DASHBOARD.name},${t.screen.name}" }
    // An SMS shared into Kite opens the Expenses form, filled in.
    LaunchedEffect(ExpensesStore.sharedText) {
        if (ExpensesStore.sharedText != null && screen != Screen.EXPENSES) selectTab(Tab.EXPENSES)
    }
    BackHandler(enabled = screen != Screen.DASHBOARD) { back() }
    if (tab != null) {
        AppShell(
            tab = tab,
            onTab = selectTab,
            onTheme = { open(Screen.THEMES) },
            onObd = openObd,
            onGps = { open(Screen.LOCATION) },
        ) { page ->
            val wide = LocalUiProfile.current.profile != UiProfile.PHONE
            when (page) {
                // One Home for every screen (plan 3.10): no scroll on wide screens, one column on phones.
                Tab.DASH -> KiteHome(
                    requestedCard = ScreenshotHook.requestedCard,
                    onRequestTaken = { ScreenshotHook.requestedCard = null },
                    onTheme = { open(Screen.THEMES) },
                    onObd = openObd,
                    onGps = { open(Screen.LOCATION) },
                    onLamp = { lamp ->
                        when (lamp) {
                            LampKind.PAPERS -> selectTab(Tab.PAPERS)
                            LampKind.SERVICE -> open(Screen.CAR_PROFILE)
                            else -> selectTab(Tab.HEALTH)
                        }
                    },
                    onMap = { selectTab(Tab.MAP) },
                    onMaps = { open(Screen.MAPS) },
                    onReality = { open(Screen.REALITY) },
                    onApps = { open(Screen.APPS) },
                    onRecording = { open(Screen.RECORDING) },
                    onDirections = { open(Screen.DIRECTIONS) },
                    card = { c, full, onMore ->
                        HomeCardView(
                            c, full, onMore,
                            onCarSettings = { open(Screen.CAR_PROFILE) },
                            onCameras = { open(Screen.CAMERAS) },
                            onHealth = { selectTab(Tab.HEALTH) },
                        )
                    },
                )
                Tab.PAPERS -> PapersScreen(back)
                Tab.EXPENSES -> ExpensesScreen(back)
                // Swipe pages: Papers live inside Car health (plan 1.4, 3.6).
                Tab.HEALTH -> if (wide) {
                    CarHealthPage(toPapers = tab == Tab.PAPERS) { open(Screen.OBD) }
                } else {
                    HealthScreen(back) { open(Screen.OBD) }
                }
                Tab.MORE -> SettingsScreen(buildLabel, back, open)
                // Papers, health reports and recordings in one place (D86).
                Tab.FILES -> FilesScreen(back, onReality = { open(Screen.REALITY) })
                // The offline trip view (plan 3.9).
                Tab.MAP -> MapPage(onMaps = { open(Screen.MAPS) }) { MapStatusIcons(onTheme = { open(Screen.THEMES) }, onObd = openObd, onGps = { open(Screen.LOCATION) }) }
            }
        }
        return
    }
    when (screen) {
        Screen.DEVICE -> DeviceScreen(back)
        Screen.GRAPHICS -> GraphicsScreen(back)
        // The recorder owns the camera while it runs.
        Screen.CAMERAS -> if (app.kite.probe.drive.RecorderService.recording) CameraBusy("Cameras", back) else CamerasScreen(back)
        Screen.SENSORS -> SensorsScreen(back)
        Screen.LOCATION -> LocationScreen(back)
        Screen.OBD -> app.kite.probe.presentation.obd.ObdScreen(back, onHelper = { open(Screen.OBD_HELPER) }) { stack = Screen.DASHBOARD.name }
        Screen.CAR_PROFILE -> CarProfileScreen(back)
        Screen.CROSS_CHECK -> CrossCheckScreen(back)
        Screen.STRESS -> if (app.kite.probe.drive.RecorderService.recording) CameraBusy("Stress test", back) else StressScreen(back)
        Screen.CAR_CHECK -> CarCheckScreen(back) { open(Screen.REPORT) }
        Screen.RECORDING -> RecordingScreen(back) { open(Screen.SETUP) }
        Screen.SETUP -> SetupScreen(onDone = back, onObd = { open(Screen.OBD_HELPER) })
        Screen.APPS -> AllAppsScreen(back) { selectTab(Tab.MORE) }
        Screen.DIRECTIONS -> Page(title = "Go to", onBack = back) {
            item { DirectionsContent(onStarted = { stack = Screen.DASHBOARD.name }, onBack = back) }
        }
        Screen.REPORT -> ReportScreen(back)
        Screen.THEMES -> ThemesScreen(back)
        Screen.LICENCES -> LicencesScreen(back)
        Screen.MAPS -> MapsScreen(back)
        Screen.BACKUP -> BackupScreen(back)
        Screen.PROFILE -> ProfileScreen(back)
        Screen.FAMILY -> FamilyScreen(back, onBackup = { open(Screen.BACKUP) }, onReport = { open(Screen.REPORT) })
        Screen.PRIVACY -> PrivacyScreen(back)
        Screen.REALITY -> RealityScreen(back)
        Screen.SCREEN_LAYOUT -> app.kite.probe.presentation.settings.ScreenLayoutScreen(back)
        Screen.OBD_HELPER -> app.kite.probe.presentation.obd.ObdHelperScreen(back, onDashboard = { stack = Screen.DASHBOARD.name }, moving = { app.kite.probe.trip.Drive.isMoving() })
        // Tabs are drawn by the shell above.
        Screen.DASHBOARD, Screen.SETTINGS, Screen.PAPERS, Screen.EXPENSES, Screen.HEALTH, Screen.MAP, Screen.FILES -> Unit
    }
}

/**
 * Starts GPS, OBD and the checks with whatever permissions were given. It never
 * asks: the welcome screen explains and asks once, and each screen asks again
 * with its reason, only when the car stands still (D41, rule 4).
 */
@Composable
private fun StartupPermissions() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AutoStart.run(context) }
}

@Composable
private fun CameraBusy(title: String, onBack: () -> Unit) {
    Page(title = title, onBack = onBack) {
        item {
            PlainText("Kite is recording, so the camera is in use. Stop the recording first.")
            BigButton("Stop recording") { app.kite.probe.drive.DriveController.stop() }
        }
    }
}

/** One row of the checklist. [note] replaces the status chip for screens that are tools, not tests. */
private fun layoutNote(d: ProfileDecision): String =
    if (d.choice == ScreenLayoutChoice.AUTO) "Auto: ${profileName(d.profile)}" else choiceName(d.choice)

private class Check(val title: String, val screen: Screen?, val status: Status?, val running: Boolean, val note: String? = null, val icon: ImageVector? = null)

private fun locationStatus(): Status? = when {
    GpsMonitor.fix != null -> Status.OK
    GpsMonitor.problem != null -> Status.FAILED
    GpsMonitor.running -> Status.PARTIAL
    else -> null
}

private fun familyNote(): String {
    val n = app.kite.probe.family.FamilyStore.members.size
    return if (n == 0) "send car data, photos, backups" else "$n member${if (n == 1) "" else "s"}"
}

private fun mapsNote(): String {
    val d = app.kite.probe.location.MapDownloads
    return when {
        d.running != null -> "downloading…"
        d.queue.isNotEmpty() && d.enabled -> "${d.queue.size} waiting for Wi-Fi"
        app.kite.probe.location.MapStore.imported -> "from a file"
        d.installed.isNotEmpty() -> "${d.installed.size} district${if (d.installed.size == 1) "" else "s"} downloaded"
        d.enabled -> "download on Wi-Fi"
        else -> "download a district"
    }
}

private fun obdNote(): String? = when {
    ObdManager.isDemo -> "demo car, not a real result"
    ObdManager.state == ObdState.OFF -> "not connected"
    else -> null
}

@Composable
fun SettingsScreen(buildLabel: String, onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    val crashes = remember { CrashLog.earlierCrashes(context) }
    var storedMb by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { storedMb = withContext(Dispatchers.IO) { Exporter.storedBytes(context) / 1_000_000 } }
    val car = listOf(
        Check("My profile", Screen.PROFILE, null, false, note = app.kite.probe.profile.ProfileStore.profile.name.ifBlank { "not filled in" }, icon = Icons.Filled.Person),
        Check("Connect to family", Screen.FAMILY, null, false, note = familyNote(), icon = Icons.Filled.Favorite),
        Check("Dashboard theme", Screen.THEMES, null, false, note = ThemeStore.current.name, icon = KiteIcons.Palette),
        Check("Screen layout", Screen.SCREEN_LAYOUT, null, false, note = layoutNote(LocalUiProfile.current), icon = KiteIcons.Grid),
        Check("Car settings", Screen.CAR_PROFILE, null, false, note = Drive.profile.name, icon = KiteIcons.Car),
        Check("Recording", Screen.RECORDING, null, app.kite.probe.drive.RecorderService.recording, note = if (app.kite.probe.drive.RecorderService.recording) "recording" else "camera to pendrive", icon = KiteIcons.Camera),
        Check("Set up Kite", Screen.SETUP, null, false, note = "permissions, home screen", icon = KiteIcons.Grid),
        Check("Maps", Screen.MAPS, null, false, note = mapsNote(), icon = Icons.Filled.Place),
        Check("OBD-II adapter", Screen.OBD, obdStatus(), ObdManager.state == ObdState.CONNECTING || ObdManager.state == ObdState.STARTING || ObdManager.state == ObdState.RETRYING, note = obdNote(), icon = KiteIcons.Bluetooth),
        Check("Cross-check with the car", Screen.CROSS_CHECK, null, false, note = "${CrossCheckStore.entries.size} saved", icon = Icons.Filled.CheckCircle),
        Check("Backup and restore", Screen.BACKUP, null, false, note = app.kite.probe.backup.Backups.lastBackup?.let { "last ${backupTime(it)}" } ?: "no backup yet", icon = KiteIcons.Download),
    )
    val checks = listOfNotNull(
        Check("Device", Screen.DEVICE, r.device?.status, r.deviceRunning, icon = Icons.Filled.Info),
        Check("Graphics and codecs", Screen.GRAPHICS, r.graphics?.status, r.graphicsRunning, icon = KiteIcons.Memory),
        Check("Cameras", Screen.CAMERAS, CameraRunner.section?.status, CameraRunner.running, icon = KiteIcons.Camera),
        Check("Sensors and inputs", Screen.SENSORS, r.sensorsAndInputsStatus, r.sensorsRunning || r.rateTestRunning, icon = KiteIcons.Speed),
        Check("Location", Screen.LOCATION, locationStatus(), false, icon = KiteIcons.MyLocation),
        Check("Car check", Screen.CAR_CHECK, null, false, note = "for the helper", icon = KiteIcons.Car),
        Check("Stress test", Screen.STRESS, StressRunner.result?.status, StressRunner.running, icon = Icons.Filled.Warning).takeIf { BuildConfig.FIELD_TEST },
        Check("Report and logs", Screen.REPORT, null, false, note = storedMb?.let { "export · $it MB stored" } ?: "export", icon = Icons.Filled.Share),
    )
    // Swipe pages (plan 3.7): the page is "Settings", with key numbers under the header.
    val wide = LocalUiProfile.current.profile != UiProfile.PHONE
    if (wide) {
        SettingsGridPage(buildLabel, onBack, onOpen, car, checks, crashes.size, crashes.firstOrNull()?.name)
        return
    }
    Page(title = "More", onBack = onBack) {
        item {
            // The app's logo and name are in the top bar (owner, 18 Dec 2026); the version is under About.
            if (SessionLog.paused) {
                PlainText("Logging is paused: less than 2 GB free. Export the report, then delete earlier runs.")
            }
            if (crashes.isNotEmpty()) {
                PlainText("The app crashed ${crashes.size}× before (latest ${crashes.first().name}). The report includes it.")
            }
            SectionTitle("Car")
        }
        items(car) { check -> CheckRow(check) { check.screen?.let(onOpen) } }
        item {
            SectionTitle("Device checks")
            PlainText("These run by themselves at start. Cameras and the stress test start when you open them.", muted = true)
        }
        items(checks) { check -> CheckRow(check) { check.screen?.let(onOpen) } }
        item {
            BigButton("Run the tablet checks again", enabled = !r.deviceRunning && !r.graphicsRunning && !r.sensorsRunning) {
                r.runAll(context, withRateTest = BuildConfig.FIELD_TEST)
            }
            AppSection(onOpen, buildLabel)
        }
    }
}

/**
 * Settings on tablet and TV (D80, owner 18 Dec 2026): every section is a grid of
 * medium cards, five to a row and about three rows to a screen, everything
 * centred: icon, name and the current setting or status. Phones keep the list.
 */
@Composable
private fun SettingsGridPage(
    buildLabel: String,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
    car: List<Check>,
    checks: List<Check>,
    crashCount: Int,
    latestCrash: String?,
) {
    val context = LocalContext.current
    val r = ProbeRunner
    val moving = Drive.isMoving()
    var askDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    fun card(c: Check) = SettingCard(
        if (c.screen == Screen.CROSS_CHECK) "Cross-check" else c.title, c.note, c.icon, c.status, c.running, enabled = c.screen != null,
        valueColor = if (c.title == "Backup and restore" && app.kite.probe.backup.Backups.lastBackup == null) DashColors.warn
        else if (c.screen == Screen.OBD && ObdManager.isDemo) DashColors.warn else null,
    ) { c.screen?.let(onOpen) }
    val carCards = car.map(::card).toMutableList().apply {
        // The pairing helper sits next to the OBD card.
        add(indexOfFirst { it.title == "OBD-II adapter" } + 1, SettingCard("OBD setup helper", "find, pair and test", Icons.Filled.Search) { onOpen(Screen.OBD_HELPER) })
    }
    val checkCards = checks.map(::card) + SettingCard(
        "Run the checks again", if (r.deviceRunning || r.graphicsRunning || r.sensorsRunning) "running…" else "all tablet checks", Icons.Filled.Refresh,
        enabled = !r.deviceRunning && !r.graphicsRunning && !r.sensorsRunning,
    ) { r.runAll(context, withRateTest = BuildConfig.FIELD_TEST) }
    val appCards = listOf(
        SettingCard("Privacy policy", "works offline", Icons.Filled.Lock) { onOpen(Screen.PRIVACY) },
        SettingCard("Open-source licences", "who built the parts", Icons.AutoMirrored.Filled.List) { onOpen(Screen.LICENCES) },
        SettingCard("Send feedback", "by email", Icons.Filled.Email) { sendFeedback(context) },
        if (ObdManager.isDemo) {
            SettingCard("Demo car", "on · tap to stop", Icons.Filled.PlayArrow, enabled = !moving, valueColor = DashColors.warn) { ObdManager.disconnect() }
        } else {
            SettingCard("Demo car", "sample data, no car needed", Icons.Filled.PlayArrow, enabled = !moving) { ObdManager.connectDemo(context) }
        },
        SettingCard("Delete all my data", if (deleting) "deleting…" else "asks first", Icons.Filled.Delete, enabled = !moving && !deleting, danger = true) { askDelete = true },
    )
    Page(title = "Settings", onBack = onBack, maxWidth = 1400.dp) {
        item {
            if (SessionLog.paused) CenterNote("Logging is paused: less than 2 GB free. Export the report, then delete earlier runs.", muted = false)
            if (crashCount > 0) CenterNote("The app crashed $crashCount× before (latest $latestCrash). The report includes it.", muted = false)
            SectionTitle("Car", center = true)
            SettingsCardGrid(carCards)
            SectionTitle("Device checks", center = true)
            CenterNote("These run by themselves at start. Cameras and the stress test start when you open them.")
            SettingsCardGrid(checkCards)
            SectionTitle("App", center = true)
            SettingsCardGrid(appCards)
            SectionTitle("About", center = true)
            CenterNote(buildLabel)
            CenterNote(
                if (BuildConfig.FIELD_TEST) "Offline. Nothing leaves this device until you export it."
                else "Works offline. Nothing about you leaves this device until you export it; the internet is used only to download maps.",
            )
        }
    }
    if (deleting) LaunchedEffect(Unit) { deleteAllData(context) }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text("Delete all data?") },
            text = { Text("This deletes your papers dates, expenses, car settings, cars you added, your profile and photo, the family list, downloaded maps, reminders, recordings, logs and report copies in Documents/Kite. Backup files you saved elsewhere are not touched. It cannot be undone. The app closes afterwards.") },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = false
                    deleting = true
                }) { Text("Delete", color = DashColors.bad) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Privacy, licences, feedback, demo car and delete-all (D41). Nothing here is usable while moving. */
@Composable
private fun AppSection(onOpen: (Screen) -> Unit, buildLabel: String) {
    val context = LocalContext.current
    val moving = Drive.isMoving()
    SectionTitle("App")
    AppRow("Privacy policy", "works offline") { onOpen(Screen.PRIVACY) }
    AppRow("Open-source licences", null) { onOpen(Screen.LICENCES) }
    AppRow("Send feedback", "by email") { sendFeedback(context) }
    if (ObdManager.isDemo) {
        AppRow("Demo car", "on · tap to stop", enabled = !moving) { ObdManager.disconnect() }
    } else {
        AppRow("Demo car", "sample data, no car needed", enabled = !moving) { ObdManager.connectDemo(context) }
    }
    PlainText("Delete all data removes papers, files you added, expenses, car settings, cars you added, your profile and photo, the family list, downloaded maps, reminders, recordings, logs and report copies. Backup files you saved elsewhere stay.", muted = true)
    DeleteAllDataRow(enabled = !moving)
    SectionTitle("About")
    PlainText(buildLabel, muted = true)
    PlainText(
        if (BuildConfig.FIELD_TEST) "Offline. Nothing leaves this device until you export it."
        else "Works offline. Nothing about you leaves this device until you export it; the internet is used only to download maps.",
        muted = true,
    )
}

@Composable
private fun AppRow(title: String, note: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 6.dp),
        ) {
            Text(
                text = "$title  ›",
                fontSize = 17.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val right = if (enabled) note else "park first"
            if (right != null) {
                Text(right, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun CheckRow(check: Check, onClick: () -> Unit) {
    val enabled = check.screen != null
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 6.dp),
        ) {
            Text(
                text = if (enabled) "${check.title}  ›" else check.title,
                fontSize = 17.sp,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (enabled && check.note != null) {
                Text(check.note, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
            } else if (enabled) {
                StatusChip(check.status, check.running)
            } else {
                Text("not built yet", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        HorizontalDivider()
    }
}

@Composable
fun DeviceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    LaunchedEffect(Unit) { if (r.device == null) r.runDevice(context) }
    val d = r.device
    Page(title = "Device", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(d?.status, r.deviceRunning)
            }
            BigButton("Read again", enabled = !r.deviceRunning) { r.runDevice(context) }
        }
        if (d == null) return@Page
        item {
            SectionTitle("Tablet")
            KeyValue("Manufacturer", Show.value(d.manufacturer))
            KeyValue("Model", Show.value(d.model))
            KeyValue("Chip (SoC)", Show.value(d.soc))
            KeyValue("Board", Show.value(d.board))
            KeyValue("ABIs", Show.value(d.abis))
            KeyValue("64-bit ABIs", Show.value(d.abis64))
            KeyValue("32-bit ABIs", Show.value(d.abis32))

            SectionTitle("Operating system")
            KeyValue("Android", "${Show.value(d.android.release)} (API ${Show.value(d.android.sdk)})")
            KeyValue("Security patch", Show.value(d.android.securityPatch))
            KeyValue("Build", Show.value(d.os?.buildId))
            KeyValue("Build number", Show.value(d.os?.incremental))
            KeyValue("Build type", Show.value(d.os?.buildType))
            KeyValue("Kernel", Show.value(d.os?.kernel))
            KeyValue("Device / product", "${Show.value(d.os?.device)} / ${Show.value(d.os?.product)}")
            KeyValue("Hardware", Show.value(d.os?.hardware))
            KeyValue("Bootloader", Show.value(d.os?.bootloader))
            KeyValue("Media performance class", d.os?.mediaPerformanceClass?.let { if (it == 0) "none declared" else it.toString() } ?: Show.NOT_AVAILABLE)
            KeyValue("Fingerprint", Show.value(d.os?.fingerprint))

            SectionTitle("Processor and memory")
            KeyValue("CPU cores", Show.value(d.cpu.cores))
            KeyValue("CPU core types", Show.value(d.cpu.coreTypes))
            KeyValue("CPU max clock", if (d.cpu.maxFreqMhz.isEmpty()) Show.NOT_AVAILABLE else d.cpu.maxFreqMhz.joinToString(", ") + " MHz")
            KeyValue("RAM total", Show.mb(d.ramTotalMb))
            KeyValue("RAM available now", Show.mb(d.ramAvailableMb))
            KeyValue("App memory limit", d.memoryClassMb?.let { "$it MB" } ?: Show.NOT_AVAILABLE)
            KeyValue("Low-RAM device", Show.value(d.lowRamDevice))
            KeyValue("Storage total", Show.mb(d.storage.totalMb))
            KeyValue("Storage free", Show.mb(d.storage.freeMb))

            SectionTitle("Screen")
            KeyValue("Resolution", if (d.display.widthPx == null || d.display.heightPx == null) Show.NOT_AVAILABLE else "${d.display.widthPx} × ${d.display.heightPx} px")
            KeyValue("Density", d.display.densityDpi?.let { "$it dpi" } ?: Show.NOT_AVAILABLE)
            KeyValue("Refresh rates", if (d.display.refreshRates.isEmpty()) Show.NOT_AVAILABLE else d.display.refreshRates.joinToString(", ") + " Hz")

            SectionTitle("Power and ports")
            KeyValue("Battery", batteryText(d.battery.present, d.battery.percent, d.battery.charging))
            KeyValue("USB host", Show.value(d.usbHost))
            KeyValue("Thermal status", Show.value(d.thermalStatus))

            SectionTitle("CPU features")
            PlainText(Show.value(d.cpu.features), muted = true)
            SectionTitle("System features (${d.features.size})")
            PlainText(Show.value(d.features.map { it.removePrefix("android.hardware.").removePrefix("android.software.") }), muted = true)

            Notes(d.notes)
        }
    }
}

private fun batteryText(present: Boolean?, percent: Int?, charging: Boolean?): String = when {
    present == false -> "none (powered by the car)"
    percent == null -> Show.NOT_AVAILABLE
    charging == true -> "$percent %, charging"
    charging == false -> "$percent %, not charging"
    else -> "$percent %"
}

@Composable
fun GraphicsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val r = ProbeRunner
    LaunchedEffect(Unit) { if (r.graphics == null) r.runGraphics(context) }
    val g = r.graphics
    Page(title = "Graphics and codecs", onBack = onBack) {
        item {
            StatusChip(g?.status, r.graphicsRunning)
            BigButton("Read again", enabled = !r.graphicsRunning && !r.codecTestRunning) { r.runGraphics(context) }
        }
        if (g == null) return@Page
        item {
            SectionTitle("OpenGL ES")
            KeyValue("Version", Show.value(g.gles.version))
            KeyValue("Renderer (GPU)", Show.value(g.gles.renderer))
            KeyValue("Vendor", Show.value(g.gles.vendor))
            KeyValue("Declared maximum", Show.value(g.gles.maxSupported))

            SectionTitle("Vulkan")
            KeyValue("Version", Show.value(g.vulkan.version))
            KeyValue("Features", Show.value(g.vulkan.features))

            SectionTitle("Video codecs")
            val hwEnc = g.codecs.count { it.encoder && it.hardware == true }
            val hwDec = g.codecs.count { !it.encoder && it.hardware == true }
            PlainText("${g.codecs.size} video codecs: $hwEnc hardware encoders, $hwDec hardware decoders.")
            // The codec concurrency test is a field-test tool (D41).
            if (BuildConfig.FIELD_TEST) {
                PlainText(
                    "The concurrency test opens each hardware AVC, HEVC and AV1 codec again and again " +
                        "until it refuses (at most 16), then closes them all. It takes up to a minute.",
                    muted = true,
                )
                BigButton(
                    if (r.codecTestRunning) "Testing…" else "Test how many can run at once",
                    enabled = !r.codecTestRunning && !r.graphicsRunning,
                ) { r.runCodecTest() }
            }
            if (r.codecTestProgress.isNotEmpty()) PlainText(r.codecTestProgress)
        }
        items(g.codecs) { CodecCard(it) }
        item { Notes(g.notes) }
    }
}

@Composable
private fun CodecCard(c: Codec) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            val kind = if (c.encoder) "encoder" else "decoder"
            val hw = when (c.hardware) {
                true -> "hardware"
                false -> "software"
                null -> "hardware unknown"
            }
            Text("${CodecNames.shortMime(c.mime)} $kind · $hw", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(c.name, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val size = if (c.maxWidth == null || c.maxHeight == null) Show.NOT_AVAILABLE else "${c.maxWidth} × ${c.maxHeight}"
            Text("Max size $size, up to ${Show.value(c.maxFps)} fps", fontSize = 16.sp)
            Text("At 1080p: ${c.maxFps1080p?.let { "$it fps" } ?: "not supported or not reported"}", fontSize = 16.sp)
            Text("Instances it claims: ${Show.value(c.maxInstances)}", fontSize = 16.sp)
            if (c.instancesOpened != null) {
                Text(
                    "Instances opened: ${c.instancesOpened} at ${c.instancesTestSize} (${c.instancesStopReason})",
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
