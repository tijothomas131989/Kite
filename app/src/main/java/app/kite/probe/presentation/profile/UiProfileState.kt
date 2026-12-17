package app.kite.probe.presentation.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.kite.probe.di.AppContainer
import app.kite.probe.domain.model.ProfileDecision
import app.kite.probe.domain.model.ScreenFacts
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.log.AppLog

/** The app's wiring, for screens that build their ViewModels. Set in MainActivity. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

/** The current screen profile (phone, tablet, TV) and why. Set in MainActivity. */
val LocalUiProfile = staticCompositionLocalOf { ProfileDecision(UiProfile.PHONE, ScreenLayoutChoice.AUTO, "not decided yet") }

/** Decides the profile from the window size and the user's choice; decides again on rotation or resize. */
@Composable
fun rememberUiProfile(container: AppContainer, preview: app.kite.probe.domain.model.PreviewSize? = null): ProfileDecision {
    val config = LocalConfiguration.current
    val context = LocalContext.current
    val choice by container.settings.screenLayout.collectAsState()
    val decision = remember(config.screenWidthDp, config.screenHeightDp, config.orientation, choice, preview) {
        // A previewed size (plan step 1.9) stands in for the whole screen.
        if (preview != null) {
            val d = container.detectUiProfile(
                ScreenFacts(preview.widthDp, preview.heightDp, preview.television, hasTouchscreen = !preview.television, displayWidthDp = preview.widthDp, displayHeightDp = preview.heightDp),
                choice,
            )
            return@remember d.copy(reason = "preview of ${preview.label}: ${d.reason}")
        }
        val display = displaySizeDp(context)
        container.detectUiProfile(
            ScreenFacts(
                widthDp = config.screenWidthDp,
                heightDp = config.screenHeightDp,
                isTelevision = container.deviceFeatures.isTelevision,
                hasTouchscreen = container.deviceFeatures.hasTouchscreen,
                displayWidthDp = display?.first,
                displayHeightDp = display?.second,
            ),
            choice,
        )
    }
    LaunchedEffect(decision) { AppLog.i("ui", "Screen profile ${decision.profile} (choice ${decision.choice}): ${decision.reason}") }
    return decision
}

/** The whole display in dp, bars included, in the current orientation; null if Android does not say. */
@Suppress("DEPRECATION")
private fun displaySizeDp(context: android.content.Context): Pair<Int, Int>? = runCatching {
    val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return null
    val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return null
    val m = android.util.DisplayMetrics()
    display.getRealMetrics(m)
    if (m.density <= 0f || m.widthPixels <= 0) null
    else Math.round(m.widthPixels / m.density) to Math.round(m.heightPixels / m.density)
}.getOrNull()
