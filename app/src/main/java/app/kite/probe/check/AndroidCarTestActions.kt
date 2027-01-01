package app.kite.probe.check

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import app.kite.probe.BuildConfig
import app.kite.probe.camera.CameraRunner
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.StepResult
import app.kite.probe.domain.model.StepState
import app.kite.probe.domain.repository.CarTestActions
import app.kite.probe.drive.CameraHub
import app.kite.probe.drive.DriveSettings
import app.kite.probe.drive.PendriveStore
import app.kite.probe.drive.RecorderService
import app.kite.probe.export.Exporter
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.MapStore
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.report.ReportOptions
import app.kite.probe.trip.Drive
import app.kite.probe.ui.ProbeRunner
import app.kite.probe.ui.RealityGl
import app.kite.probe.ui.hasCameraHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** "Run all" on a real device: the same tests the test pages run, one at a time. */
class AndroidCarTestActions(private val app: Context) : CarTestActions {
    private val prefs = app.getSharedPreferences("car_tests_home", Context.MODE_PRIVATE)

    override fun moving(): Boolean = Drive.isMoving()

    override suspend fun run(step: CarTestStep, choices: ReportChoices, progress: (String) -> Unit): StepResult = when {
        step.view != null -> homeView(step, step.view, progress)
        else -> when (step) {
            CarTestStep.DEVICE -> waitFor(60, { ProbeRunner.runDevice(app) }, { ProbeRunner.deviceRunning }) { ProbeRunner.device != null }
            CarTestStep.GRAPHICS -> graphics()
            CarTestStep.SENSORS -> waitFor(90, { ProbeRunner.runSensors(app, thenRateTest = true) }, { ProbeRunner.sensorsRunning || ProbeRunner.rateTestRunning }) { ProbeRunner.sensors != null }
            CarTestStep.LOCATION -> location(progress)
            CarTestStep.CAMERAS -> cameras(progress)
            CarTestStep.OBD -> obd(progress)
            CarTestStep.PENDRIVE -> pendrive()
            CarTestStep.REPORT -> report(choices, progress)
            else -> StepResult(StepState.SKIPPED)
        }
    }

    /** Starts a check that runs by itself and waits until it is over. */
    private suspend fun waitFor(seconds: Int, start: () -> Unit, running: () -> Boolean, got: () -> Boolean): StepResult {
        withContext(Dispatchers.Main) { start() }
        val ended = withTimeoutOrNull(seconds * 1000L) {
            do delay(500) while (running())
        } != null
        return when {
            !ended -> StepResult(StepState.FAILED, "Not finished after $seconds s.")
            got() -> StepResult(StepState.DONE)
            else -> StepResult(StepState.FAILED, "Nothing was read.")
        }
    }

    private suspend fun graphics(): StepResult {
        val read = waitFor(90, { ProbeRunner.runGraphics(app) }, { ProbeRunner.graphicsRunning }) { ProbeRunner.graphics != null }
        // Opening codecs until they fail is a field-test tool.
        if (read.state != StepState.DONE || !BuildConfig.FIELD_TEST) return read
        return waitFor(240, { ProbeRunner.runCodecTest() }, { ProbeRunner.codecTestRunning }) { true }
    }

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun location(progress: (String) -> Unit): StepResult {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) return StepResult(StepState.SKIPPED, "Location is not allowed.")
        withContext(Dispatchers.Main) { GpsMonitor.start(app) }
        val asked = SystemClock.elapsedRealtime()
        for (left in 60 downTo 1) {
            if (GpsMonitor.fix != null) break
            progress("Location: waiting for GPS, $left s. Open sky helps.")
            delay(1_000)
        }
        val fix = GpsMonitor.fix ?: return StepResult(StepState.FAILED, "No GPS fix in 60 s. ${GpsMonitor.problem.orEmpty()}".trim())
        val accuracy = GpsMonitor.accuracyMedian()?.let { ", about ${it.toInt()} m" }.orEmpty()
        return StepResult(StepState.DONE, "Fix after ${(SystemClock.elapsedRealtime() - asked) / 1000} s$accuracy.")
    }

    private suspend fun cameras(progress: (String) -> Unit): StepResult {
        if (!hasCameraHardware(app)) return StepResult(StepState.SKIPPED, "No camera.")
        if (!granted(Manifest.permission.CAMERA)) return StepResult(StepState.SKIPPED, "The camera is not allowed.")
        if (RecorderService.recording) return StepResult(StepState.SKIPPED, "Recording: stop it first.")
        CameraTest.run(app) { progress(it) }
        // The list of cameras for the report's camera part.
        withContext(Dispatchers.Main) { CameraRunner.refresh(app) }
        withTimeoutOrNull(30_000) { do delay(500) while (CameraRunner.running) }
        return StepResult(StepState.DONE, CarCheck.answers["cameras"]?.lineSequence()?.firstOrNull { it.startsWith("4-view camera") }.orEmpty())
    }

    private suspend fun homeView(step: CarTestStep, view: String, progress: (String) -> Unit): StepResult {
        if (view == "MAP") {
            withContext(Dispatchers.Main) { MapStore.ensureLoaded(app) }
            val loaded = withTimeoutOrNull(20_000) { while (MapStore.pack == null) delay(500) } != null
            if (!loaded) return StepResult(StepState.SKIPPED, "No map downloaded.")
        } else {
            if (!hasCameraHardware(app) || !RealityGl.supported(app)) return StepResult(StepState.SKIPPED, "This device cannot show camera views.")
            if (!granted(Manifest.permission.CAMERA)) return StepResult(StepState.SKIPPED, "The camera is not allowed.")
        }
        if (!prefs.contains(BEFORE)) prefs.edit().putString(BEFORE, DriveSettings.homeView ?: "").commit()
        withContext(Dispatchers.Main) { DriveSettings.updateHomeView(view) }
        for (left in VIEW_SECONDS downTo 1) {
            if (moving()) return StepResult(StepState.SKIPPED, "The car moved.")
            progress("${step.label}, $left s")
            delay(1_000)
        }
        val camera = if (view == "MAP") null else CameraHub.problem
        return if (camera == null) StepResult(StepState.DONE, "Shown for $VIEW_SECONDS s.") else StepResult(StepState.FAILED, camera)
    }

    override fun restoreHome(broken: Set<String>) {
        if (!prefs.contains(BEFORE)) return
        val before = prefs.getString(BEFORE, "").orEmpty()
        prefs.edit().remove(BEFORE).apply()
        // Nothing chosen before means "the default": My car is the safe stand-in.
        DriveSettings.updateHomeView(if (before.isEmpty() || before in broken) "CAR" else before)
    }

    private suspend fun obd(progress: (String) -> Unit): StepResult {
        if (ObdManager.isDemo) return StepResult(StepState.SKIPPED, "Demo car: not a real result.")
        if (ObdManager.state == ObdState.OFF) {
            if (!ObdManager.hasSavedAdapter(app)) return StepResult(StepState.SKIPPED, "No adapter set up.")
            withContext(Dispatchers.Main) { ObdManager.autoConnect(app) }
        }
        for (left in 30 downTo 1) {
            if (ObdManager.state == ObdState.RUNNING && ObdManager.lastRows.any { it.samples > 0 }) return StepResult(StepState.DONE, "Readings from the car.")
            if (ObdManager.state == ObdState.FAILED) break
            progress("OBD adapter: connecting, $left s")
            delay(1_000)
        }
        return StepResult(StepState.FAILED, "No readings. Ignition on and adapter plugged in?")
    }

    private suspend fun pendrive(): StepResult {
        val tree = DriveSettings.treeUri ?: return StepResult(StepState.SKIPPED, "No pendrive chosen (step by hand).")
        val (ok, text) = withContext(Dispatchers.IO) {
            val uri = Uri.parse(tree)
            runCatching { true to PendriveStore.test(app, uri) + " " + PendriveStore.volumes(app) }.getOrElse { false to "No: ${it.message}" }
        }
        CarCheck.answer(app, "pendrive", text)
        return StepResult(if (ok) StepState.DONE else StepState.FAILED, text.lineSequence().first().take(120))
    }

    private suspend fun report(choices: ReportChoices, progress: (String) -> Unit): StepResult {
        progress("Building the report…")
        CarCheck.write(app)
        val result = withContext(Dispatchers.IO) {
            Exporter.export(app, ReportOptions(choices.reduceLocation, choices.omitVin, choices.omitMedia, choices.allRuns))
        }
        return StepResult(StepState.DONE, result.zip.name)
    }

    private companion object {
        const val VIEW_SECONDS = 20
        const val BEFORE = "before"
    }
}
