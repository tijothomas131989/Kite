package app.kite.probe.domain.model

/**
 * The swipe pages on car units, tablets and TV (plan 1.4, 3.5), left to right.
 * [parkedOnly] pages show "Park to use this page" while the car moves (rule 4).
 */
enum class KitePage(val title: String, val parkedOnly: Boolean) {
    MAP("Map", false),
    HOME("Home", false),
    HEALTH("Car health", true),
    FILES("Files", true),
    SETTINGS("Settings", true),
    EXPENSES("Expenses", true),
    ;

    /** The page beside this one: [step] -1 is left, +1 right. Null at the ends (no wrap). */
    fun beside(step: Int): KitePage? = entries.getOrNull(ordinal + step)

    companion object {
        /** Kite opens here. */
        val START = HOME
    }
}
