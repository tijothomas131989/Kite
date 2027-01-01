package app.kite.probe.data.carcheck

import android.content.Context
import app.kite.probe.domain.model.CarTestRun
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ReportChoices
import app.kite.probe.domain.model.StepResult
import app.kite.probe.domain.model.StepState
import app.kite.probe.domain.repository.CarTestStore

/** The last "Run all" in preferences, written at once: the car may lose power at any time. */
class PrefsCarTestStore(context: Context) : CarTestStore {
    private val prefs = context.applicationContext.getSharedPreferences("car_tests", Context.MODE_PRIVATE)

    override fun load(): CarTestRun? {
        if (!prefs.contains("active")) return null
        val steps = CarTestStep.entries.mapNotNull { step ->
            val saved = prefs.getString(step.name, null) ?: return@mapNotNull null
            val state = StepState.entries.firstOrNull { it.name == saved.substringBefore('|') } ?: return@mapNotNull null
            step to StepResult(state, saved.substringAfter('|', ""))
        }.toMap()
        val choices = ReportChoices(
            prefs.getBoolean("reduceLocation", true), prefs.getBoolean("omitVin", true),
            prefs.getBoolean("omitMedia", false), prefs.getBoolean("allRuns", false),
        )
        return CarTestRun(steps, prefs.getBoolean("active", false), choices)
    }

    override fun save(run: CarTestRun) {
        val e = prefs.edit().clear()
        e.putBoolean("active", run.active)
        e.putBoolean("reduceLocation", run.choices.reduceLocation)
        e.putBoolean("omitVin", run.choices.omitVin)
        e.putBoolean("omitMedia", run.choices.omitMedia)
        e.putBoolean("allRuns", run.choices.allRuns)
        for ((step, r) in run.steps) e.putString(step.name, "${r.state.name}|${r.note}")
        e.commit()
    }
}
