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

/** A screen size to preview on another device (plan step 1.9; test builds only). Sizes in dp. */
data class PreviewSize(val id: String, val label: String, val widthDp: Int, val heightDp: Int, val television: Boolean = false)

object PreviewSizes {
    val ALL = listOf(
        PreviewSize("car853", "Car unit 1280×720 at 240 dpi (853×480 dp, field report 1)", 853, 480),
        PreviewSize("car960", "Car unit 1280×720 at 213 dpi (961×541 dp)", 961, 541),
        PreviewSize("car1024", "Car unit 1024×600 (1024×600 dp)", 1024, 600),
        PreviewSize("car1280", "Car unit 1280×720 at 160 dpi (1280×720 dp)", 1280, 720),
        PreviewSize("tab1280", "Tablet 1280×800 (1280×800 dp)", 1280, 800),
        PreviewSize("tv1080", "TV 1920×1080 (960×540 dp)", 960, 540, television = true),
    )

    fun byId(id: String?): PreviewSize? = ALL.firstOrNull { it.id == id }
}
