package app.kite.probe.domain.model

/** Which screen layout Kite draws (D47). */
enum class UiProfile { PHONE, TABLET, TV }

/** The user's choice in Settings → Screen layout. AUTO lets Kite decide. */
enum class ScreenLayoutChoice { AUTO, PHONE, TABLET, TV }

/**
 * What Kite knows about the screen when it decides the layout.
 * Sizes are in dp, for the app's own window (system bars already taken off).
 */
data class ScreenFacts(
    /** The app window, without the status and navigation bars. */
    val widthDp: Int,
    val heightDp: Int,
    val isTelevision: Boolean,
    val hasTouchscreen: Boolean,
    /** The whole display, bars included (field report 1: the bars made an 853×480 dp head unit look like a phone). */
    val displayWidthDp: Int? = null,
    val displayHeightDp: Int? = null,
)

/** The layout Kite picked, and why, in plain words for the log and the field report. */
data class ProfileDecision(val profile: UiProfile, val choice: ScreenLayoutChoice, val reason: String)
