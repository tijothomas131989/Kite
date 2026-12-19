package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.ProfileDecision
import app.kite.probe.domain.model.ScreenFacts
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.model.UiProfile
import kotlin.math.max
import kotlin.math.min

/**
 * Picks phone, tablet or TV layout (D47).
 *
 * 1. A choice made by hand in Settings wins.
 * 2. TV if the system says it is a TV, or there is no touchscreen.
 * 3. Tablet if the shorter side is at least 480 dp and the longer side at least 800 dp,
 *    in either orientation. This covers car head units: a 1280×720 screen is
 *    1280×720, 960×540 or 853×480 dp depending on its density.
 * 4. Otherwise phone.
 *
 * Sizes are the whole display when known (bars included), else the window:
 * on the car unit of field report 1 (853×480 dp) the window is only about
 * 853×432 dp, which would wrongly look like a phone.
 */
class DetectUiProfile {
    operator fun invoke(facts: ScreenFacts, choice: ScreenLayoutChoice = ScreenLayoutChoice.AUTO): ProfileDecision {
        val size = "${facts.widthDp}×${facts.heightDp} dp"
        when (choice) {
            ScreenLayoutChoice.PHONE -> return ProfileDecision(UiProfile.PHONE, choice, "set by hand in Settings ($size)")
            ScreenLayoutChoice.TABLET -> return ProfileDecision(UiProfile.TABLET, choice, "set by hand in Settings ($size)")
            ScreenLayoutChoice.TV -> return ProfileDecision(UiProfile.TV, choice, "set by hand in Settings ($size)")
            ScreenLayoutChoice.AUTO -> Unit
        }
        if (facts.isTelevision) return ProfileDecision(UiProfile.TV, choice, "the system reports a TV ($size)")
        if (!facts.hasTouchscreen) return ProfileDecision(UiProfile.TV, choice, "no touchscreen ($size)")
        val w = facts.displayWidthDp ?: facts.widthDp
        val h = facts.displayHeightDp ?: facts.heightDp
        val short = min(w, h)
        val long = max(w, h)
        val measured = if (facts.displayWidthDp != null) "display ${w}×$h dp, window $size" else "window $size"
        return if (short >= TABLET_MIN_SHORT_DP && long >= TABLET_MIN_LONG_DP) {
            ProfileDecision(UiProfile.TABLET, choice, "$measured: short side ≥ $TABLET_MIN_SHORT_DP dp and long side ≥ $TABLET_MIN_LONG_DP dp")
        } else {
            ProfileDecision(UiProfile.PHONE, choice, "$measured: smaller than a tablet ($TABLET_MIN_SHORT_DP × $TABLET_MIN_LONG_DP dp)")
        }
    }

    companion object {
        const val TABLET_MIN_SHORT_DP = 480
        const val TABLET_MIN_LONG_DP = 800
    }
}
