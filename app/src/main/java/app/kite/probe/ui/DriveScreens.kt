package app.kite.probe.ui

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.check.CameraTest
import app.kite.probe.drive.CameraHub
import app.kite.probe.drive.DriveController
import app.kite.probe.drive.DriveSettings
import app.kite.probe.drive.HomeMode
import app.kite.probe.drive.PendriveStore
import app.kite.probe.drive.RecorderService
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The activity behind a composable's context. */
tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

fun isTv(context: Context): Boolean =
    context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

fun hasCameraHardware(context: Context): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

/** "12:04" since [sinceMs] ([SystemClock.elapsedRealtime]), ticking. */
@Composable
fun recordingClock(): String {
    val text by produceState("0:00", RecorderService.sinceMs) {
        while (true) {
            val s = if (RecorderService.sinceMs > 0) (SystemClock.elapsedRealtime() - RecorderService.sinceMs) / 1000 else 0
            value = if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
            delay(1_000)
        }
    }
    return text
}

/** One line on what the recorder is doing, in words (never colour alone). */
@Composable
fun RecordingLine() {
    if (RecorderService.recording) {
        val free = RecorderService.freeGb?.let { String.format(Locale.ROOT, ", %.0f GB free", it) }.orEmpty()
        PlainText("● Recording ${recordingClock()} to the ${RecorderService.where.ifEmpty { "device" }}$free")
    } else {
        PlainText("Not recording.", muted = true)
    }
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text, Modifier.weight(1f), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

private const val PRIVACY_NOTE =
    "Recordings show people, number plates and where you drove. They stay on this device and your pendrive; Kite sends nothing anywhere. No sound is recorded."

/** Settings → Recording: what is recorded, where, and when it starts. */
@Composable
fun RecordingScreen(onBack: () -> Unit, onSetup: () -> Unit) {
    val context = LocalContext.current
    DriveSettings.load(context)
    val moving = Drive.isMoving()
    Page(title = "Recording", onBack = onBack) {
        item {
            RecordingLine()
            RecorderService.problem?.let { PlainText(it) }
            if (RecorderService.recording) {
                BigButton("Stop recording") { DriveController.stop() }
            } else {
                BigButton("Record now", enabled = hasCameraHardware(context)) {
                    DriveController.stoppedByUser = false
                    RecorderService.start(context)
                }
            }
            SwitchRow("Record by itself when Kite opens (car unit)", DriveSettings.carMode, enabled = !moving) { DriveSettings.updateCarMode(it) }
            PlainText("With this on, recording starts when the unit starts (with Kite as the home screen) or wakes, and ends when the screen goes off.", muted = true)
        }
        item {
            SectionTitle("Where it is saved")
            PendriveChoice(enabled = !moving)
            SwitchRow("When the pendrive is full, delete the oldest recordings", DriveSettings.deleteOldest, enabled = !moving) { DriveSettings.updateDeleteOldest(it) }
            PlainText("Only Kite's own files under Kite/Recordings are ever deleted.", muted = true)
        }
        item {
            SectionTitle("Camera")
            CameraChoice(enabled = !moving && !RecorderService.recording)
        }
        item {
            SectionTitle("Good to know")
            PlainText(PRIVACY_NOTE, muted = true)
            RecorderService.lastSummary?.let { PlainText("Last recording: $it", muted = true) }
            OutlinedButton(onClick = onSetup, enabled = !moving) { Text("Run setup again") }
        }
    }
}

@Composable
private fun PendriveChoice(enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        result = "Writing to the drive…"
        scope.launch {
            result = withContext(Dispatchers.IO) {
                runCatching {
                    PendriveStore.keep(context, uri)
                    "Ready. " + PendriveStore.test(context, uri)
                }.getOrElse { "Kite cannot write there: ${it.message}" }
            }
        }
    }
    PlainText(
        if (DriveSettings.treeUri == null) "No pendrive folder chosen: recordings stay inside the device (about the last 1 GB)."
        else "A folder is chosen. Recordings go to Kite/Recordings/date inside it.",
    )
    BigButton(if (DriveSettings.treeUri == null) "Choose the pendrive" else "Choose another folder", enabled = enabled) {
        pick.launchSafely(context, null, "choosing a folder")
    }
    result?.let { PlainText(it, muted = true) }
}

@Composable
private fun CameraChoice(enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    val camera = DriveSettings.cameraId
    PlainText(
        when {
            !hasCameraHardware(context) -> "This device has no camera."
            camera == null -> "Not looked for yet. Kite will try the usual one."
            DriveSettings.cameraIsQuad -> "Camera $camera gives the four views (360)."
            else -> "Camera $camera is used. It did not show the four views."
        },
    )
    if (hasCameraHardware(context)) {
        val ok = Perms.granted(context, Perms.CAMERA)
        BigButton("Find the 360 camera (about a minute)", enabled = enabled && ok && busy == null) {
            busy = "Looking…"
            scope.launch {
                try {
                    CameraTest.run(context) { busy = it }
                } catch (e: Exception) {
                    AppLog.i("drive", "Camera search failed: ${e.message}")
                }
                busy = null
            }
        }
        if (!ok) PlainText("Allow the camera first.", muted = true)
    }
    busy?.let { PlainText(it, muted = true) }
    CameraHub.problem?.let { PlainText(it, muted = true) }
}

/** Every permission Kite can use on this device that is not given yet. */
private fun missingPermissions(context: Context): Array<String> = buildList {
    addAll(Perms.LOCATION)
    addAll(Perms.BLUETOOTH)
    if (hasCameraHardware(context)) addAll(Perms.CAMERA)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()

/**
 * First open: everything Kite needs, asked once, each step skippable. Android
 * lets no app give itself permissions, so each is one tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(onDone: () -> Unit, onObd: () -> Unit) {
    val context = LocalContext.current
    DriveSettings.load(context)
    val moving = Drive.isMoving()
    val tv = isTv(context)
    var missing by remember { mutableStateOf(missingPermissions(context).size) }
    var homeOffered by remember { mutableStateOf(HomeMode.isOffered(context)) }
    var refresh by remember { mutableStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AppLog.i("perm", "Setup answers: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${if (it.value) "yes" else "no"}" })
        missing = missingPermissions(context).size
        app.kite.probe.AutoStart.run(context)
    }
    LaunchedEffect(Unit) {
        // Ask straight away on the first open, never while moving.
        val wanted = missingPermissions(context)
        if (!DriveSettings.setupDone && !moving && wanted.isNotEmpty()) ask.launch(wanted)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            missing = missingPermissions(context).size
            homeOffered = HomeMode.isOffered(context)
            refresh++
        }
    }
    val done = {
        DriveSettings.finishSetup()
        onDone()
    }
    Page(title = "Set up Kite", onBack = done) {
        item {
            PlainText("Each step is optional and can be changed later in Settings.")
            if (moving) PlainText("The car is moving. Park first.")
            SectionTitle("1. Permissions")
            if (missing == 0) {
                PlainText("✓ All given.")
            } else {
                PlainText("$missing not given yet.", muted = true)
                BigButton("Allow", enabled = !moving) { ask.launch(missingPermissions(context)) }
                OutlinedButton(
                    onClick = {
                        safeStart(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")), "the app's settings")
                    },
                ) { Text("If Android no longer asks, open the app's settings") }
            }
        }
        item {
            SectionTitle("2. OBD adapter (car data)")
            OutlinedButton(onClick = onObd, enabled = !moving) { Text("Connect an OBD adapter") }
        }
        if (hasCameraHardware(context)) {
            item {
                SectionTitle("3. Pendrive for recordings")
                PendriveChoice(enabled = !moving)
            }
            item {
                SectionTitle("4. The 360 camera")
                CameraChoice(enabled = !moving && !RecorderService.recording)
            }
            item {
                SectionTitle("5. Keep recording")
                val power = context.getSystemService(PowerManager::class.java)
                // Read again with each refresh, so it updates after coming back from settings.
                val free = refresh >= 0 && power.isIgnoringBatteryOptimizations(context.packageName)
                if (free) {
                    PlainText("✓ Android will not stop Kite to save battery.")
                } else {
                    PlainText("So Android does not stop a recording: find Kite in the list and choose not to optimise it.", muted = true)
                    OutlinedButton(onClick = { safeStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), "battery settings") }, enabled = !moving) {
                        Text("Open battery settings")
                    }
                }
            }
        }
        if (!tv) {
            item {
                SectionTitle("6. Start with the car (car units)")
                PlainText("Make Kite the home screen, so it opens when the unit starts. Your other apps stay under All apps.", muted = true)
                if (!homeOffered) {
                    BigButton("Use Kite as the home screen", enabled = !moving) {
                        HomeMode.turnOn(context.activity() ?: context)
                        homeOffered = true
                    }
                } else {
                    PlainText(if (HomeMode.isHome(context)) "✓ Kite is the home screen." else "Kite is offered; choose it when Android asks.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!HomeMode.isHome(context)) OutlinedButton(onClick = { HomeMode.ask(context.activity() ?: context) }) { Text("Choose Kite") }
                        OutlinedButton(onClick = { HomeMode.turnOff(context.activity() ?: context); homeOffered = false }) { Text("Give back the old home screen") }
                    }
                }
                if (hasCameraHardware(context)) {
                    SwitchRow("Record by itself when Kite opens", DriveSettings.carMode, enabled = !moving) { DriveSettings.updateCarMode(it) }
                    PlainText(PRIVACY_NOTE, muted = true)
                }
            }
        }
        item {
            BigButton("Done") { done() }
        }
    }
}

/** The other apps on the unit, so Kite as home screen never locks anyone out of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AllAppsScreen(onBack: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val apps = remember { HomeMode.apps(context) }
    Page(title = "All apps", onBack = onBack) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (a in apps) {
                    OutlinedButton(onClick = { safeStart(context, a.intent, a.label) }, modifier = Modifier.heightIn(min = 52.dp)) { Text(a.label, fontSize = 16.sp) }
                }
            }
        }
        item {
            Column(Modifier.padding(top = 12.dp)) {
                OutlinedButton(onClick = onSettings) { Text("Kite settings") }
            }
        }
    }
}
