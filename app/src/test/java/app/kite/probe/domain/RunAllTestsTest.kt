package app.kite.probe.domain

import app.kite.probe.domain.model.CarTestRun
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.model.StepResult
import app.kite.probe.domain.model.StepState
import app.kite.probe.domain.repository.CarTestActions
import app.kite.probe.domain.repository.CarTestStore
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.domain.usecase.RunAllTests
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunAllTestsTest {
    private class Store(var saved: CarTestRun? = null) : CarTestStore {
        override fun load() = saved
        override fun save(run: CarTestRun) {
            saved = run
        }
    }

    private class Actions(var moving: Boolean = false, val fail: CarTestStep? = null) : CarTestActions {
        val ran = ArrayList<CarTestStep>()
        var restored = 0
        var avoided: Set<String> = emptySet()
        override suspend fun run(step: CarTestStep, choices: ReportChoices, progress: (String) -> Unit): StepResult {
            ran += step
            if (step == fail) error("broken")
            return StepResult(StepState.DONE)
        }
        override fun moving() = moving
        override fun restoreHome(broken: Set<String>) {
            restored++
            avoided = broken
        }
    }

    private class Recorder(override val previousEnd: RunEnd = RunEnd.NONE) : DiagnosticsRepository {
        override val previousSteps: Set<String> = emptySet()
        override fun note(tag: String, message: String) = Unit
        override fun screen(name: String) = Unit
        override fun view(name: String) = Unit
        override fun stepStarted(step: String) = Unit
        override fun stepDone(step: String) = Unit
        override fun problems(): List<Problem> = emptyList()
        override fun storedBytes() = 0L
        override fun exportFiles(): List<Pair<String, File>> = emptyList()
        override fun journal(lines: Int): List<String> = emptyList()
        override fun about() = "test"
        override fun writeReport(out: java.io.OutputStream, summary: String) = Unit
        override fun deleteAll() = Unit
    }

    private fun runner(actions: Actions, store: Store, end: RunEnd = RunEnd.NONE) =
        RunAllTests(actions, store, Recorder(end), CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun runsEveryStepInOrderAndGoesOnAfterAFailure() {
        val actions = Actions(fail = CarTestStep.CAMERAS)
        val store = Store()
        val r = runner(actions, store)
        r.start(ReportChoices())
        assertEquals(CarTestStep.entries.toList(), actions.ran)
        assertEquals(StepState.FAILED, r.run.value.result(CarTestStep.CAMERAS).state)
        assertEquals(StepState.DONE, r.run.value.result(CarTestStep.REPORT).state)
        assertFalse(store.saved!!.active)
        assertEquals(1, actions.restored)
    }

    @Test
    fun aStepThatClosedTheAppIsMarkedAndNotTriedAgain() {
        val interrupted = CarTestRun(
            steps = CarTestStep.entries.takeWhile { it != CarTestStep.VIEW_BOWL }.associateWith { StepResult(StepState.DONE) } +
                (CarTestStep.VIEW_BOWL to StepResult(StepState.RUNNING)),
            active = true,
        )
        val actions = Actions()
        val r = runner(actions, Store(interrupted), RunEnd.UNEXPECTED)
        assertTrue(r.resumeWanted.value)
        assertEquals(StepState.CRASHED, r.run.value.result(CarTestStep.VIEW_BOWL).state)
        r.resume()
        assertEquals(listOf(CarTestStep.VIEW_MAP, CarTestStep.OBD, CarTestStep.PENDRIVE, CarTestStep.REPORT), actions.ran)
        assertEquals(setOf("BOWL"), actions.avoided)
    }

    @Test
    fun switchingTheCarOffDoesNotCountAsACrash() {
        val interrupted = CarTestRun(steps = mapOf(CarTestStep.DEVICE to StepResult(StepState.RUNNING)), active = true)
        val r = runner(Actions(), Store(interrupted), RunEnd.POWER_OFF)
        assertFalse(r.resumeWanted.value)
        assertFalse(r.run.value.active)
        assertEquals(StepState.SKIPPED, r.run.value.result(CarTestStep.DEVICE).state)
    }

    @Test
    fun nothingRunsWhileTheCarMoves() {
        val actions = Actions(moving = true)
        val r = runner(actions, Store())
        r.start(ReportChoices())
        assertTrue(actions.ran.isEmpty())
        assertFalse(r.run.value.active)
    }
}
