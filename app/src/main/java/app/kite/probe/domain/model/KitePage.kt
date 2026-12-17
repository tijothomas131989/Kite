package app.kite.probe.domain.model

/**
 * The swipe pages on car units, tablets and TV (plan 1.4, 3.5), left to right.
 * [parkedOnly] pages show "Park to use this page" while the car moves (rule 4).
 */
enum class KitePage(val title: String, val parkedOnly: Boolean) {
    MAP("Map", false),
    HOME("Home", false),
    HEALTH("Car health", true),
    SETTINGS("Settings", true),
    EXPENSES("Expenses", true),
    ;

    companion object {
        /** Kite opens here. */
        val START = HOME
    }
}
