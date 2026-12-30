package app.kite.probe.domain.repository

import app.kite.probe.domain.model.CarTestRun
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.StepResult

/** Keeps the run on disk, so it goes on after a crash. */
interface CarTestStore {
    fun load(): CarTestRun?

    /** On the storage before this returns. */
    fun save(run: CarTestRun)
}

/** Does the real testing on the device. */
interface CarTestActions {
    suspend fun run(step: CarTestStep, choices: ReportChoices, progress: (String) -> Unit): StepResult

    fun moving(): Boolean

    /** Puts back the Home view chosen before the view steps, unless it is one of [broken]. */
    fun restoreHome(broken: Set<String>)
}
