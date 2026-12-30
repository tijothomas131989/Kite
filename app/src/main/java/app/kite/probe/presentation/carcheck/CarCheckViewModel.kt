package app.kite.probe.presentation.carcheck

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.CarTestRun
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.usecase.RunAllTests
import kotlinx.coroutines.flow.StateFlow

/**
 * The Car check page's state. The run itself lives for the whole app
 * ([RunAllTests]): it goes on while Home views are shown on screen.
 */
class CarCheckViewModel(private val tests: RunAllTests) : ViewModel() {
    val run: StateFlow<CarTestRun> = tests.run
    val progress: StateFlow<String> = tests.progress
    val resumeWanted: StateFlow<Boolean> = tests.resumeWanted

    fun start(choices: ReportChoices) = tests.start(choices)

    fun resume() = tests.resume()

    fun cancel() = tests.cancel()
}
