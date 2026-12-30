package app.kite.probe.presentation.carcheck

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.BuildConfig
import app.kite.probe.camera.CameraRunner
import app.kite.probe.check.CarCheck
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.StepState
import app.kite.probe.drive.DriveSettings
import app.kite.probe.drive.RecorderService
import app.kite.probe.location.GpsMonitor
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.report.Status
import app.kite.probe.stress.StressRunner
import app.kite.probe.trip.Drive
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.DashColors
import app.kite.probe.ui.Page
import app.kite.probe.ui.Perms
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.ProbeRunner
import app.kite.probe.ui.Screen
import app.kite.probe.ui.SectionTitle
import app.kite.probe.ui.StatusChip
import kotlinx.coroutines.delay

/**
 * Settings → Car check: one button that runs every automatic test and builds
 * the report, the pages of each test, and the steps a helper does by hand.
 */
@Composable
fun CarCheckScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val context = LocalContext.current
    val tests = LocalAppContainer.current.carTests
    val vm: CarCheckViewModel = viewModel { CarCheckViewModel(tests) }
    val run by vm.run.collectAsState()
    val progress by vm.progress.collectAsState()
    val resumeWanted by vm.resumeWanted.collectAsState()
    val moving = Drive.isMoving()
    // Privacy: location precision and VIN are protected unless switched off (CLAUDE.md rule 5).
    var reduceLocation by rememberSaveable { mutableStateOf(true) }
    var omitVin by rememberSaveable { mutableStateOf(true) }
    var omitMedia by rememberSaveable { mutableStateOf(false) }
    var allRuns by rememberSaveable { mutableStateOf(false) }
    val choices = ReportChoices(reduceLocation, omitVin, omitMedia, allRuns)

    LaunchedEffect(Unit) {
        CarCheck.load(context)
        DriveSettings.load(context)
    }
    // The app was closed in the middle of a run: go on, after a moment to read the page.
    LaunchedEffect(resumeWanted) {
        if (resumeWanted) {
            delay(5_000)
            vm.resume()
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.start(choices) }

    Page(title = "Car check", onBack = onBack) {
        item {
            PlainText("Park the car, engine on. One button runs every test and builds the report. Nothing is sent by itself.")
            if (moving) PlainText("The car is moving. Park first.")
            if (resumeWanted) PlainText("Kite closed during a test. Going on with the next one in a few seconds.")
            if (run.active) {
                BigButton("Stop the tests") { vm.cancel() }
            } else {
                BigButton("Run all tests and build report", enabled = !moving && !RecorderService.recording) {
                    permissions.launch(Perms.CAMERA + Perms.LOCATION + Perms.BLUETOOTH)
                }
            }
            if (progress.isNotEmpty()) PlainText(progress)
            Toggle("Reduce location precision (about 110 m)", reduceLocation) { reduceLocation = it }
            Toggle("Leave out the VIN", omitVin) { omitVin = it }
            Toggle("Leave out photos and clips", omitMedia) { omitMedia = it }
            Toggle("Include every app run's logs", allRuns) { allRuns = it }
        }
        if (run.steps.isNotEmpty()) {
            item {
                SectionTitle("Test steps")
                for (step in CarTestStep.entries) {
                    val r = run.result(step)
                    StepRow(step.label, r.state, r.note)
                }
            }
        }
        item { ReportShare(choices, run.active) }
        item {
            SectionTitle("Test details")
            val r = ProbeRunner
            DetailRow("Device", r.device?.status, r.deviceRunning) { onOpen(Screen.DEVICE) }
            DetailRow("Graphics and codecs", r.graphics?.status, r.graphicsRunning) { onOpen(Screen.GRAPHICS) }
            DetailRow("Cameras", CameraRunner.section?.status, CameraRunner.running) { onOpen(Screen.CAMERAS) }
            DetailRow("Sensors and inputs", r.sensorsAndInputsStatus, r.sensorsRunning || r.rateTestRunning) { onOpen(Screen.SENSORS) }
            DetailRow("Location", locationStatus(), false) { onOpen(Screen.LOCATION) }
            if (BuildConfig.FIELD_TEST) DetailRow("Stress test", StressRunner.result?.status, StressRunner.running) { onOpen(Screen.STRESS) }
        }
        item { HandSteps(!moving && !run.active) }
        item { Stored() }
    }
}

private fun locationStatus(): Status? = when {
    GpsMonitor.fix != null -> Status.OK
    GpsMonitor.problem != null -> Status.FAILED
    GpsMonitor.running -> Status.PARTIAL
    else -> null
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 17.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun StepRow(label: String, state: StepState, note: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 16.sp, modifier = Modifier.weight(1f))
            val (word, color) = when (state) {
                StepState.WAITING -> "waiting" to MaterialTheme.colorScheme.onSurfaceVariant
                StepState.RUNNING -> "running…" to MaterialTheme.colorScheme.primary
                StepState.DONE -> "done" to DashColors.ok
                StepState.SKIPPED -> "skipped" to MaterialTheme.colorScheme.onSurfaceVariant
                StepState.FAILED -> "failed" to DashColors.warn
                StepState.CRASHED -> "crashed" to DashColors.bad
            }
            Text(word, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = color)
        }
        if (note.isNotEmpty()) Text(note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DetailRow(title: String, status: Status?, running: Boolean, onClick: () -> Unit) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(vertical = 6.dp),
        ) {
            Text("$title  ›", fontSize = 17.sp)
            StatusChip(status, running)
        }
        HorizontalDivider()
    }
}
