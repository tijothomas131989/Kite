package app.kite.probe.check

/*
 * The plain rules of the car check (docs/DRIVE-PLAN.md, Stage 0): no Android
 * here, so they are unit tested.
 */

/** What happened to the unit between "I am switching the car off" and now. */
object PowerCheck {
    /** [sleptMs] is time spent asleep since the unit last started (elapsed real time minus up time). */
    data class Mark(val bootCount: Int, val sleptMs: Long, val wallMs: Long)

    fun verdict(before: Mark, now: Mark): String {
        val away = ((now.wallMs - before.wallMs) / 1000).coerceAtLeast(0)
        return when {
            now.bootCount != before.bootCount -> "The unit restarted (away $away s)"
            now.sleptMs - before.sleptMs > 5_000 -> "The unit slept ${(now.sleptMs - before.sleptMs) / 1000} s and woke (away $away s)"
            else -> "The unit stayed awake (away $away s)"
        }
    }
}

/** car_check.txt: the nine questions of the plan, each with what was found. */
object CheckSummary {
    /** Key in the saved answers, then the question. */
    val QUESTIONS = listOf(
        "record" to "1. Can Kite record the 4-view camera without gaps?",
        "taken" to "2. What happens when the car's 360 app or reverse takes the camera?",
        "maker" to "3. Does the car's own app record by itself?",
        "cameras" to "4. What are the cameras, and can they record together?",
        "pendrive" to "5. Can Kite write a Kite folder on the pendrive?",
        "home" to "6. Can Kite be the home screen, also after a restart?",
        "power" to "7. Ignition off and on: restart or sleep?",
        "voice" to "8. Is there an offline speaking voice?",
        "long" to "9. 30 minutes of recording with the map open: heat, gaps, memory?",
    )

    fun text(answers: Map<String, String>, header: String): String = buildString {
        append("Kite car check\n").append(header).append("\n\n")
        for ((key, question) in QUESTIONS) {
            append(question).append('\n')
            append(answers[key]?.takeIf { it.isNotBlank() }?.trim()?.lines()?.joinToString("\n") { "   $it" } ?: "   not done").append("\n\n")
        }
    }
}
