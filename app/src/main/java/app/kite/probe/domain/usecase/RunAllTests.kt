package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarTestRun
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.model.StepResult
import app.kite.probe.domain.model.StepState
import app.kite.probe.domain.repository.CarTestActions
import app.kite.probe.domain.repository.CarTestStore
import app.kite.probe.domain.repository.DiagnosticsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The Car check's one button: every automatic test, one after another, then the
 * report. Each step is saved before it starts. When the app is closed during a
 * step, the next start marks that step and goes on with the rest, so a test that
 * closes the app is named and is not tried twice.
 */
class RunAllTests(
    private val actions: CarTestActions,
    private val store: CarTestStore,
    private val recorder: DiagnosticsRepository,
    private val scope: CoroutineScope,
) {
    private val _run = MutableStateFlow(CarTestRun())
    val run: StateFlow<CarTestRun> = _run

    /** What the running step is doing now. */
    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress

    /** True after a crash in the middle of a run: the app should open Car check and call [resume]. */
    private val _resumeWanted = MutableStateFlow(false)
    val resumeWanted: StateFlow<Boolean> = _resumeWanted

    private var job: Job? = null

    init {
        val saved = store.load()
        if (saved != null) {
            _run.value = saved
            if (saved.active) afterInterruption(saved)
        }
    }

    private fun afterInterruption(saved: CarTestRun) {
        val crashed = recorder.previousEnd == RunEnd.CRASH || recorder.previousEnd == RunEnd.UNEXPECTED
        val steps = saved.steps.mapValues { (_, r) ->
            when {
                r.state != StepState.RUNNING -> r
                crashed -> StepResult(StepState.CRASHED, "Kite closed during this test. See Settings, Diagnostics.")
                else -> StepResult(StepState.SKIPPED, "Interrupted: the device was switched off or Kite was closed.")
            }
        }
        // Only a crash goes on by itself; after a switch-off the user presses Run again.
        set(saved.copy(steps = steps, active = crashed))
        _resumeWanted.value = crashed
        if (!crashed) restoreHome()
    }

    /** Never back to a view that closed the app in this run. */
    private fun restoreHome() = actions.restoreHome(
        _run.value.steps.filterValues { it.state == StepState.CRASHED }.keys.mapNotNullTo(HashSet()) { it.view },
    )

    /** Starts a fresh run. */
    fun start(choices: ReportChoices) {
        if (job?.isActive == true) return
        set(CarTestRun(active = true, choices = choices))
        go()
    }

    /** Goes on with the steps still waiting. */
    fun resume() {
        _resumeWanted.value = false
        if (job?.isActive == true || !_run.value.active) return
        go()
    }

    fun cancel() {
        job?.cancel()
        _resumeWanted.value = false
        val r = _run.value
        set(r.copy(active = false, steps = r.steps.mapValues { (_, s) -> if (s.state == StepState.RUNNING) StepResult(StepState.SKIPPED, "Stopped.") else s }))
        _progress.value = ""
        restoreHome()
    }

    private fun go() {
        job = scope.launch {
            var inViews = false
            for (step in CarTestStep.entries) {
                if (_run.value.result(step).state != StepState.WAITING) continue
                if (inViews && step.view == null) {
                    restoreHome()
                    inViews = false
                }
                if (actions.moving()) {
                    _progress.value = "Stopped: the car is moving. Run again when parked."
                    break
                }
                inViews = inViews || step.view != null
                record(step, StepResult(StepState.RUNNING))
                _progress.value = step.label
                val marker = "check:${step.name}"
                recorder.stepStarted(marker)
                val result = try {
                    actions.run(step, _run.value.choices) { _progress.value = it }
                } catch (e: CancellationException) {
                    recorder.stepDone(marker)
                    throw e
                } catch (e: Exception) {
                    StepResult(StepState.FAILED, e.message ?: e.javaClass.simpleName)
                }
                recorder.stepDone(marker)
                recorder.note("check", "${step.label}: ${result.state} ${result.note}")
                record(step, result)
            }
            if (inViews) restoreHome()
            if (_run.value.result(CarTestStep.REPORT).state != StepState.WAITING) _progress.value = ""
            set(_run.value.copy(active = false))
        }
    }

    private fun record(step: CarTestStep, result: StepResult) = set(_run.value.copy(steps = _run.value.steps + (step to result)))

    private fun set(r: CarTestRun) {
        _run.value = r
        store.save(r)
    }
}
