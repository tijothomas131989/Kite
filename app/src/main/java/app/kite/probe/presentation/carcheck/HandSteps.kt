package app.kite.probe.presentation.carcheck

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
import app.kite.probe.check.CarCheck
import app.kite.probe.drive.DriveController
import app.kite.probe.drive.HomeMode
import app.kite.probe.drive.PendriveStore
import app.kite.probe.drive.RecorderService
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.Perms
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.RecordingLine
import app.kite.probe.ui.SectionTitle
import app.kite.probe.ui.activity
import app.kite.probe.ui.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The steps of the car check a person has to do (docs/DRIVE-PLAN.md, Stage 0):
 * the helper does them in a parked car. [ready] is false while the car moves or
 * the automatic tests run.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HandSteps(ready: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var home by remember { mutableStateOf(false) }
    var homeOffered by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }

    // The unit may only sleep, with this page still open: keep looking.
    LaunchedEffect(Unit) {
        while (true) {
            CarCheck.savePower(context)
            refresh++
            delay(5_000)
        }
    }
    LaunchedEffect(refresh) {
        home = HomeMode.isHome(context)
        homeOffered = HomeMode.isOffered(context)
    }

    var cameraOk by remember { mutableStateOf(Perms.granted(context, Perms.CAMERA)) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { cameraOk = Perms.granted(context, Perms.CAMERA) }
    val drive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { PendriveStore.keep(context, uri) }
        busy = "Writing to the drive…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { PendriveStore.test(context, uri) + " " + PendriveStore.volumes(context) }.getOrElse { "No: ${it.message}" } }
            CarCheck.answer(context, "pendrive", result)
            busy = null
        }
    }
    val makerFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { PendriveStore.makerVideos(context, uri) }.getOrElse { "Could not read it: ${it.message}" } }
            CarCheck.answer(context, "maker", listOfNotNull(CarCheck.answers["maker"]?.lineSequence()?.firstOrNull { it.startsWith("Answer:") }, found).joinToString("\n"))
        }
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
    val free = ready && busy == null && !RecorderService.recording

    SectionTitle("Steps by hand (for the helper)")
    busy?.let { PlainText(it) }
    SectionTitle("1. Pendrive")
    PlainText("Put the pendrive in. Choose the pendrive's top folder.", muted = true)
    BigButton("Choose the pendrive", enabled = free) { drive.launchSafely(context, null, "choosing a folder") }
    PlainText(done("pendrive"), muted = true)
    SectionTitle("2. Record for 10 minutes")
    PlainText("While it records: press the car's 360 button for a few seconds, then close it. Then, foot firmly on the brake, reverse gear for a few seconds and back to park.", muted = true)
    if (!cameraOk) BigButton("Allow the camera") { camera.launch(Perms.CAMERA) }
    if (RecorderService.recording) {
        RecordingLine()
        BigButton("Stop recording") { DriveController.stop() }
    } else {
        BigButton("Record 10 minutes", enabled = free && cameraOk) { RecorderService.start(context, 10) }
    }
    RecorderService.problem?.let { PlainText(it) }
    PlainText(done("record"), muted = true)
    SectionTitle("3. The 360 button and reverse")
    PlainText("What did the screen do?", muted = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in listOf("360 and reverse worked normally", "360 or reverse showed black or nothing", "I did not try")) {
            OutlinedButton(onClick = { CarCheck.answer(context, "taken", "Helper: $a. See the recording's 'camera taken' count.") }) { Text(a) }
        }
    }
    PlainText(done("taken"), muted = true)
    SectionTitle("4. The car's own recorder")
    PlainText("Does the car's own app record videos by itself?", muted = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in listOf("Yes", "No", "I don't know")) {
            OutlinedButton(onClick = { CarCheck.answer(context, "maker", "Answer: $a") }) { Text(a) }
        }
        OutlinedButton(onClick = { makerFolder.launchSafely(context, null, "choosing a folder") }) { Text("Show Kite its video folder") }
    }
    PlainText(done("maker"), muted = true)
    SectionTitle("5. Home screen")
    if (!homeOffered) {
        BigButton("Try Kite as the home screen", enabled = free) {
            HomeMode.turnOn(context.activity() ?: context)
            CarCheck.home(context, "Kite offered as home screen.")
            refresh++
        }
        PlainText("Choose Kite if the unit asks. Then switch the car off and on once (step 6 checks that too).", muted = true)
    } else {
        PlainText(if (home) "Kite is the home screen now." else "Kite is offered; the unit still opens its own home screen.")
        if (!home) BigButton("Ask again") { HomeMode.ask(context.activity() ?: context) }
        BigButton("Give back the old home screen") {
            HomeMode.turnOff(context.activity() ?: context)
            CarCheck.home(context, "Old home screen given back. Kite was home: $home.")
            refresh++
        }
    }
    PlainText(done("home"), muted = true)
    SectionTitle("6. Car off and on")
    PlainText("Press the button, switch the car off, wait 1 minute, switch it on, and open this page again.", muted = true)
    BigButton("I am switching the car off now", enabled = free) { CarCheck.markPowerOff(context) }
    PlainText(done("power"), muted = true)
    SectionTitle("7. Speaking voice")
    BigButton("Play a sentence", enabled = busy == null) { speak() }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { heard(true) }) { Text("I heard it") }
        OutlinedButton(onClick = { heard(false) }) { Text("I heard nothing") }
    }
    PlainText(done("voice"), muted = true)
    SectionTitle("8. Long test (30 minutes)")
    PlainText("Start it, then go to the Map page and leave it open. Engine on, car parked.", muted = true)
    if (!RecorderService.recording) {
        BigButton("Record 30 minutes", enabled = free && cameraOk) { RecorderService.start(context, 30) }
    }
    PlainText(done("long"), muted = true)
}
