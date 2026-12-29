package app.kite.probe.ui

import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.kite.probe.check.CameraTest
import app.kite.probe.check.CarCheck
import app.kite.probe.check.HomeTest
import app.kite.probe.check.PenDrive
import app.kite.probe.check.RecordCheckService
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The car check (docs/DRIVE-PLAN.md, Stage 0; field-test build only). The
 * helper does the steps from the top, in a parked car, then sends the report.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarCheckScreen(onBack: () -> Unit, onReport: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val moving = Drive.isMoving()
    var busy by remember { mutableStateOf<String?>(null) }
    var home by remember { mutableStateOf(false) }
    var homeOffered by remember { mutableStateOf(false) }
    var showApps by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        CarCheck.load(context)
        // The unit may only sleep, with this page still open: keep looking.
        while (true) {
            CarCheck.savePower(context)
            delay(5_000)
        }
    }
    LaunchedEffect(refresh) {
        home = HomeTest.isHome(context)
        homeOffered = HomeTest.enabled(context)
    }

    var cameraOk by remember { mutableStateOf(Perms.granted(context, Perms.CAMERA)) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { cameraOk = Perms.granted(context, Perms.CAMERA) }
    val drive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        CarCheck.setTree(context, uri.toString())
        busy = "Writing to the drive…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { PenDrive.test(context, uri) }.getOrElse { "No: ${it.message}" } }
            CarCheck.answer(context, "pendrive", result)
            busy = null
        }
    }
    val makerFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { PenDrive.makerVideos(context, uri) }.getOrElse { "Could not read it: ${it.message}" } }
            CarCheck.answer(context, "maker", listOfNotNull(CarCheck.answers["maker"]?.lineSequence()?.firstOrNull { it.startsWith("Answer:") }, found).joinToString("\n"))
        }
    }
    val homeQuestion = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh++
        HomeTest.report(context, if (HomeTest.isHome(context)) "Kite is the home screen." else "Kite is not the home screen after asking.")
    }

    // The speaking voice (question 8).
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) { onDispose { tts?.shutdown() } }
    val speak = {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            val t = engine
            if (status != TextToSpeech.SUCCESS || t == null) {
                CarCheck.answer(context, "voice", "No speaking engine (status $status).")
            } else {
                val voice = runCatching { t.voice }.getOrNull()
                CarCheck.event(context, "voice", "engine ${t.defaultEngine}, voice ${voice?.name}, needs internet ${voice?.isNetworkConnectionRequired}")
                val said = t.speak("Turn left in two hundred metres", TextToSpeech.QUEUE_FLUSH, null, "kite-check")
                CarCheck.answer(
                    context, "voice",
                    "Engine ${t.defaultEngine ?: "none"}, voice ${voice?.name ?: "none"}, needs internet: ${voice?.isNetworkConnectionRequired ?: "?"}, " +
                        if (said == TextToSpeech.SUCCESS) "spoke a sentence." else "could not speak.",
                )
            }
        }
        tts?.shutdown()
        tts = engine
    }
    val heard = { yes: Boolean ->
        val first = CarCheck.answers["voice"].orEmpty().lineSequence().firstOrNull().orEmpty()
        CarCheck.answer(context, "voice", "$first\nHeard by the helper: ${if (yes) "yes" else "no"}")
    }
    val done = { key: String -> CarCheck.answers[key] ?: "Not done yet." }
    val free = !moving && busy == null && !RecordCheckService.running

    Page(title = "Car check", onBack = onBack) {
        item {
            PlainText("For the helper. Park the car, engine on. Do the steps from the top, then send the report. Nothing is sent by itself.")
            if (moving) PlainText("The car is moving. Park first.")
            busy?.let { PlainText(it) }
        }
        item {
            SectionTitle("1. Cameras (about 1 minute)")
            if (!cameraOk) {
                BigButton("Allow the camera") { camera.launch(Perms.CAMERA) }
            }
            BigButton("Test the cameras", enabled = free && cameraOk) {
                busy = "Testing the cameras…"
                scope.launch {
                    try {
                        CameraTest.run(context) { busy = it }
                    } catch (e: Exception) {
                        CarCheck.answer(context, "cameras", "Failed: ${e.message}")
                    } finally {
                        busy = null
                    }
                }
            }
            PlainText(done("cameras"), muted = true)
        }
        item {
            SectionTitle("2. Pendrive")
            PlainText("Put the pendrive in. Choose the pendrive's top folder.", muted = true)
            BigButton("Choose the pendrive", enabled = free) { drive.launchSafely(context, null, "choosing a folder") }
            PlainText(done("pendrive"), muted = true)
        }
        item {
            SectionTitle("3. Record for 10 minutes")
            PlainText("While it records: press the car's 360 button for a few seconds, then close it. Then, foot firmly on the brake, reverse gear for a few seconds and back to park.", muted = true)
            if (RecordCheckService.running) {
                PlainText(RecordCheckService.progress)
                BigButton("Stop recording") { RecordCheckService.stop() }
            } else {
                BigButton("Record 10 minutes", enabled = free && CarCheck.quadId != null) { RecordCheckService.start(context, 10) }
            }
            PlainText(done("record"), muted = true)
        }
        item {
            SectionTitle("4. The 360 button and reverse")
            PlainText("What did the screen do?", muted = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (a in listOf("360 and reverse worked normally", "360 or reverse showed black or nothing", "I did not try")) {
                    OutlinedButton(onClick = { CarCheck.answer(context, "taken", "Helper: $a. See the recording's 'camera taken' count.") }) { Text(a) }
                }
            }
            PlainText(done("taken"), muted = true)
        }
        item {
            SectionTitle("5. The car's own recorder")
            PlainText("Does the car's own app record videos by itself?", muted = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (a in listOf("Yes", "No", "I don't know")) {
                    OutlinedButton(onClick = { CarCheck.answer(context, "maker", "Answer: $a") }) { Text(a) }
                }
                OutlinedButton(onClick = { makerFolder.launchSafely(context, null, "choosing a folder") }) { Text("Show Kite its video folder") }
            }
            PlainText(done("maker"), muted = true)
        }
        item {
            SectionTitle("6. Home screen")
            if (!homeOffered) {
                BigButton("Try Kite as the home screen", enabled = free) {
                    HomeTest.set(context, true)
                    refresh++
                    runCatching { homeQuestion.launch(HomeTest.chooser(context)) }.onFailure { HomeTest.report(context, "No home app question: ${it.message}") }
                }
                PlainText("Choose Kite if the unit asks. Then switch the car off and on once (step 7 checks that too).", muted = true)
            } else {
                PlainText(if (home) "Kite is the home screen now." else "Kite is offered; the unit still opens its own home screen.")
                if (!home) BigButton("Ask again") { runCatching { homeQuestion.launch(HomeTest.chooser(context)) } }
                BigButton("Give back the old home screen") {
                    HomeTest.set(context, false)
                    refresh++
                }
                OutlinedButton(onClick = { showApps = !showApps }) { Text(if (showApps) "Hide apps" else "All apps") }
                if (showApps) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((label, intent) in remember { HomeTest.apps(context) }) {
                            OutlinedButton(onClick = { safeStart(context, intent, label) }) { Text(label) }
                        }
                    }
                }
            }
            PlainText(done("home"), muted = true)
        }
        item {
            SectionTitle("7. Car off and on")
            PlainText("Press the button, switch the car off, wait 1 minute, switch it on, and open this page again.", muted = true)
            BigButton("I am switching the car off now", enabled = free) { CarCheck.markPowerOff(context) }
            PlainText(done("power"), muted = true)
        }
        item {
            SectionTitle("8. Speaking voice")
            BigButton("Play a sentence", enabled = busy == null) { speak() }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { heard(true) }) { Text("I heard it") }
                OutlinedButton(onClick = { heard(false) }) { Text("I heard nothing") }
            }
            PlainText(done("voice"), muted = true)
        }
        item {
            SectionTitle("9. Long test (30 minutes)")
            PlainText("Start it, then go to the Map page and leave it open. Engine on, car parked.", muted = true)
            if (!RecordCheckService.running) {
                BigButton("Record 30 minutes", enabled = free && CarCheck.quadId != null) { RecordCheckService.start(context, 30) }
            }
            PlainText(done("long"), muted = true)
        }
        item {
            SectionTitle("Send the report")
            BigButton("Open Report and logs", enabled = !RecordCheckService.running) { onReport() }
        }
    }
}
