package app.kite.probe.ui

import android.Manifest
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.AutoStart
import app.kite.probe.BuildConfig
import app.kite.probe.R
import app.kite.probe.domain.usecase.DemoCar
import app.kite.probe.export.Exporter
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The app's display name ("Kite" in both builds since D46). Set at start. */
object AppBrand {
    var name: String = "Kite"
}

/** Public addresses (D41). The owner agreed to show this email. */
object AppLinks {
    const val PRIVACY_URL = "https://tijothomas131989.github.io/Kite/privacy.html"
    const val FEEDBACK_EMAIL = "tijothomas13@gmail.com"
}

/** Whether the welcome and consent screen has been answered. */
object WelcomeStore {
    private const val PREFS = "ui"
    private const val KEY = "welcomed_v1"
    var done by mutableStateOf(false)
        private set

    /** Set when the welcome ends with "Continue": the OBD connect wizard opens once (plan 2.6). */
    var openObdWizard = false

    fun load(context: Context) {
        done = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun finish(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
        done = true
    }

    /** Debug screenshots only: show the welcome screen again. */
    fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        done = false
    }
}

/** What each permission is for, shown before Android asks (D41). */
private val reasons = listOf(
    "Location (precise)" to "Speed and trip distance from GPS, and where each recording was made. Off screen only while Kite is recording, with a notice.",
    "Nearby devices (Bluetooth)" to "Find, pair and connect your OBD-II adapter, and link your phone to your car screen. The app only reads from the car.",
    "Camera" to "The car's camera views, and recording them to your pendrive if you switch recording on.",
    "Notifications" to "Reminders before your PUC, insurance and other papers are due.",
)

private fun welcomePermissions(): Array<String> = buildList {
    addAll(Perms.LOCATION)
    addAll(Perms.BLUETOOTH)
    addAll(Perms.CAMERA)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/**
 * First start: what the app does, that data stays on the device, and why each
 * permission is asked, before Android asks. Every permission is optional.
 * Nothing is asked while the car moves (rule 4).
 */
@Composable
fun WelcomeScreen() {
    val context = LocalContext.current
    val moving = Drive.isMoving()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AppLog.i("perm", "Welcome answers: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${if (it.value) "yes" else "no"}" })
        WelcomeStore.openObdWizard = !ObdManager.hasSavedAdapter(context)
        WelcomeStore.finish(context)
        AutoStart.run(context)
    }
    Box0 {
        LazyColumn(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp)) {
                    Image(painterResource(R.drawable.app_logo), contentDescription = null, modifier = Modifier.size(64.dp))
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(stringResource(R.string.app_name), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text("Your car's dashboard, papers and health", fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Your data stays on this device", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (BuildConfig.FIELD_TEST) {
                                "No account and no internet. Nothing is sent to us or anyone else. Data leaves only when you share or export it, " +
                                    "or link your phone to your car screen."
                            } else {
                                "No account. Nothing about you or your car is sent to us or anyone else. Data leaves only when you share or " +
                                    "export it, or link your phone to your car screen. The internet is used only when you download maps on Wi-Fi."
                            },
                            fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                SectionTitle("What Android will ask, and why")
            }
            reasons.forEach { (name, why) ->
                item {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(why, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                PlainText("Every permission is optional. You can say no and allow it later from the screen that needs it.", muted = true)
                if (moving) PlainText("The car is moving. Park first, then continue.")
                BigButton("Continue", enabled = !moving) { launcher.launch(welcomePermissions()) }
                if (DemoCar.OFFERED) {
                    OutlinedButton(
                        onClick = {
                            WelcomeStore.finish(context)
                            AutoStart.run(context)
                            ObdManager.connectDemo(context)
                        },
                        enabled = !moving,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) { Text("Try the demo car first (no permissions)") }
                }
                TextButton(onClick = { openLink(context, AppLinks.PRIVACY_URL) }) { Text("Privacy policy") }
            }
        }
    }
}

/** Full-screen background in the theme, kept clear of the status and navigation bars (edge-to-edge). */
@Composable
private fun Box0(content: @Composable () -> Unit) {
    androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) { content() }
    }
}

/** Opens the email app with the version and device filled in. No internet permission needed. */
fun sendFeedback(context: Context) {
    val body = "\n\n---\n${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
        "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}"
    val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        .putExtra(Intent.EXTRA_EMAIL, arrayOf(AppLinks.FEEDBACK_EMAIL))
        .putExtra(Intent.EXTRA_SUBJECT, "${context.getString(R.string.app_name)} feedback")
        .putExtra(Intent.EXTRA_TEXT, body)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(i)
    } catch (e: ActivityNotFoundException) {
        AppLog.i("feedback", "No email app")
    }
}

/**
 * Deletes everything this app stored: logs, recordings, photos, papers,
 * expenses, settings, the profile and photo, backup and reminder records,
 * and the report copies in Documents/Kite. Backup files the user saved
 * elsewhere are theirs and stay. Android then
 * closes the app.
 */
suspend fun deleteAllData(context: Context) {
    withContext(Dispatchers.IO) {
        ObdManager.disconnect()
        runCatching { Exporter.deleteDocumentCopies(context) }
        val am = context.getSystemService(ActivityManager::class.java)
        if (am?.clearApplicationUserData() != true) {
            // Fallback: remove our own folders and settings by hand.
            context.filesDir.deleteRecursively()
            context.cacheDir.deleteRecursively()
            context.getExternalFilesDir(null)?.deleteRecursively()
            java.io.File(context.applicationInfo.dataDir, "shared_prefs").deleteRecursively()
        }
    }
}

/** "Delete all my data" with a confirmation. */
@Composable
fun DeleteAllDataRow(enabled: Boolean) {
    val context = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { ask = true }, enabled = enabled && !deleting, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(if (deleting) "Deleting…" else "Delete all my data", color = DashColors.bad)
    }
    if (deleting) LaunchedEffect(Unit) { deleteAllData(context) }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Delete all data?") },
            text = { Text("This deletes your papers dates, expenses, car settings, cars you added, your profile and photo, reminders, recordings, logs and report copies in Documents/Kite. Backup files you saved elsewhere are not touched. It cannot be undone. The app closes afterwards.") },
            confirmButton = {
                TextButton(onClick = {
                    ask = false
                    deleting = true
                }) { Text("Delete", color = DashColors.bad) }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
        )
    }
}

/** Open-source licences of everything inside the app (D41). */
@Composable
fun LicencesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var apache by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        apache = withContext(Dispatchers.IO) {
            runCatching { context.resources.openRawResource(R.raw.apache_2_0).bufferedReader().use { it.readText() } }.getOrNull()
        }
    }
    Page(title = "Open-source licences", onBack = onBack) {
        item {
            PlainText("${context.getString(R.string.app_name)} is built with these open-source parts. Thank you to their authors.", muted = true)
            libraries.forEach { (name, licence) -> KeyValue(name, licence) }
            SectionTitle("Map data")
            KeyValue("Roads, buildings, water, land use and places: © OpenStreetMap contributors", "ODbL 1.0")
            PlainText(
                "OpenStreetMap data is available under the Open Database License (openstreetmap.org/copyright). " +
                    "Kite's map files are made from it and are offered under the same licence.",
                muted = true,
            )
            KeyValue(
                "Ground height and hill shading: produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus " +
                    "Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved",
                "Copernicus WorldDEM-30 licence",
            )
            PlainText(
                "The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability " +
                    "for any use of the Copernicus WorldDEM-30.",
                muted = true,
            )
            KeyValue(
                "Satellite pictures (downloaded map layer): contains modified Copernicus Sentinel data 2023–2025",
                "Copernicus Sentinel data, free and open (Sentinel Data Legal Notice)",
            )
            KeyValue(
                "World outline (built in): Made with Natural Earth, countries in India's point of view",
                "Public domain",
            )
            KeyValue(
                "Land cover (downloaded map layer): © ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data " +
                    "(2021) processed by ESA WorldCover consortium",
                "CC BY 4.0",
            )
            KeyValue(
                "Country and state names (My profile): Unicode CLDR 49, © 1991–2026 Unicode, Inc.",
                "Unicode License v3",
            )
            PlainText("No 3D engine, analytics or advertising code is included.", muted = true)
            SectionTitle("Apache License 2.0")
        }
        item {
            Text(apache ?: "…", fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
}

private val libraries = listOf(
    "AndroidX: Activity, Core, Lifecycle, Compose UI, Foundation, Animation, Runtime and other support parts (Google)" to "Apache 2.0",
    "Material 3 and Material icons for Compose (Google), including three icon shapes copied into the app" to "Apache 2.0",
    "Guava ListenableFuture (Google)" to "Apache 2.0",
    "Kotlin standard library and JetBrains annotations (JetBrains)" to "Apache 2.0",
    "kotlinx.serialization and kotlinx.coroutines (JetBrains)" to "Apache 2.0",
    "LiteRT, on-device model runtime (Google)" to "Apache 2.0",
    "Kite depth model for the reality view, taught by Depth Anything V2 Small (Depth Anything authors; github.com/DepthAnything/Depth-Anything-V2)" to "Apache 2.0",
    "MobileNetV2 with ImageNet weights, the base of the depth model (Google, via Keras)" to "Apache 2.0",
    "App icon, gauges, fault-code texts and all other artwork and text" to "own work",
)
