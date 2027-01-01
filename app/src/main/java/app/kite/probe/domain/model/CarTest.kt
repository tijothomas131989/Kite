package app.kite.probe.domain.model

/**
 * The tests "Run all" goes through, in this order. [view] is the Home view a
 * step shows on screen, so a view that closes the app is named.
 */
enum class CarTestStep(val label: String, val view: String? = null) {
    DEVICE("Device"),
    GRAPHICS("Graphics and codecs"),
    SENSORS("Sensors and inputs"),
    LOCATION("Location"),
    CAMERAS("Cameras and 360° camera"),
    VIEW_FISHEYE("Home view: Fisheye", "CAMERAS"),
    VIEW_CORRECTED("Home view: Corrected", "STRAIGHT"),
    VIEW_BOWL("Home view: Bowl", "BOWL"),
    VIEW_MAP("Home view: 3D map", "MAP"),
    OBD("OBD adapter"),
    PENDRIVE("Pendrive"),
    REPORT("Build the report"),
}

enum class StepState { WAITING, RUNNING, DONE, SKIPPED, FAILED, CRASHED }

data class StepResult(val state: StepState, val note: String = "")

/** One "Run all": what each step gave. [active] while it is going. */
data class CarTestRun(
    val steps: Map<CarTestStep, StepResult> = emptyMap(),
    val active: Boolean = false,
    val choices: ReportChoices = ReportChoices(),
) {
    fun result(step: CarTestStep): StepResult = steps[step] ?: StepResult(StepState.WAITING)
}

/** What goes into a report. Location precision and VIN are protected unless switched off (rule 5). */
data class ReportChoices(
    val reduceLocation: Boolean = true,
    val omitVin: Boolean = true,
    val omitMedia: Boolean = false,
    val allRuns: Boolean = false,
)
