package app.kite.probe.domain

import app.kite.probe.domain.model.ScreenFacts
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.domain.usecase.DetectUiProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectUiProfileTest {
    private val detect = DetectUiProfile()

    private fun auto(w: Int, h: Int, tv: Boolean = false, touch: Boolean = true) =
        detect(ScreenFacts(w, h, tv, touch)).profile

    @Test fun phonePortraitAndLandscape() {
        assertEquals(UiProfile.PHONE, auto(411, 891))
        assertEquals(UiProfile.PHONE, auto(891, 411))
        assertEquals(UiProfile.PHONE, auto(360, 640))
    }

    @Test fun carHeadUnit1280x720AtEveryCommonDensity() {
        // 1280×720 px at 160, 213 and 240 dpi, as the X30 may report it.
        assertEquals(UiProfile.TABLET, auto(1280, 720))
        assertEquals(UiProfile.TABLET, auto(961, 541))
        assertEquals(UiProfile.TABLET, auto(853, 480))
    }

    @Test fun fieldReport1HeadUnitUsesTheWholeDisplayNotTheWindow() {
        // FlyAudio MT6768 unit: 1280×720 px at 240 dpi = 853×480 dp; the bars leave a window of about 853×432 dp.
        assertEquals(UiProfile.PHONE, auto(853, 432))
        val d = detect(ScreenFacts(853, 432, isTelevision = false, hasTouchscreen = true, displayWidthDp = 853, displayHeightDp = 480))
        assertEquals(UiProfile.TABLET, d.profile)
        assertTrue(d.reason, d.reason.contains("display 853×480 dp"))
        // A phone stays a phone when the display size is known too.
        assertEquals(UiProfile.PHONE, detect(ScreenFacts(411, 840, false, true, 411, 891)).profile)
    }

    @Test fun headUnit1024x600AndTablets() {
        assertEquals(UiProfile.TABLET, auto(1024, 600))
        assertEquals(UiProfile.TABLET, auto(1280, 800))
        assertEquals(UiProfile.TABLET, auto(800, 1280))
        assertEquals(UiProfile.TABLET, auto(600, 960))
    }

    @Test fun tvFromSystemOrNoTouchscreen() {
        assertEquals(UiProfile.TV, auto(960, 540, tv = true))
        assertEquals(UiProfile.TV, auto(1280, 720, touch = false))
    }

    @Test fun handChoiceWins() {
        val facts = ScreenFacts(411, 891, isTelevision = false, hasTouchscreen = true)
        assertEquals(UiProfile.TABLET, detect(facts, ScreenLayoutChoice.TABLET).profile)
        assertEquals(UiProfile.TV, detect(facts, ScreenLayoutChoice.TV).profile)
        val tv = ScreenFacts(960, 540, isTelevision = true, hasTouchscreen = false)
        assertEquals(UiProfile.PHONE, detect(tv, ScreenLayoutChoice.PHONE).profile)
    }

    @Test fun reasonNamesTheSize() {
        val d = detect(ScreenFacts(853, 480, isTelevision = false, hasTouchscreen = true))
        assertTrue(d.reason, d.reason.contains("853×480 dp"))
    }
}
