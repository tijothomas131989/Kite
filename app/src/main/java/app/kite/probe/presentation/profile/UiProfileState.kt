package app.kite.probe.presentation.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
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
fun rememberUiProfile(container: AppContainer): ProfileDecision {
    val config = LocalConfiguration.current
    val choice by container.settings.screenLayout.collectAsState()
    val decision = remember(config.screenWidthDp, config.screenHeightDp, choice) {
        container.detectUiProfile(
            ScreenFacts(
                widthDp = config.screenWidthDp,
                heightDp = config.screenHeightDp,
                isTelevision = container.deviceFeatures.isTelevision,
                hasTouchscreen = container.deviceFeatures.hasTouchscreen,
            ),
            choice,
        )
    }
    LaunchedEffect(decision) { AppLog.i("ui", "Screen profile ${decision.profile} (choice ${decision.choice}): ${decision.reason}") }
    return decision
}
