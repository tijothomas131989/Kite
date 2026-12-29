package app.kite.probe.presentation

import androidx.compose.ui.unit.dp
import app.kite.probe.domain.model.CarNow
import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HeadingSource
import app.kite.probe.domain.model.HomeInputs
import app.kite.probe.domain.model.ObdLinkState
import app.kite.probe.domain.model.Tone
import app.kite.probe.domain.repository.HomeSource
import app.kite.probe.presentation.home.HomeViewModel
import app.kite.probe.presentation.home.SWITCHER_WIDTH
import app.kite.probe.presentation.home.homeSizes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private class FakeHome(first: HomeInputs) : HomeSource {
        val flow = MutableStateFlow(first)
        override val inputs = flow
    }

    private val start = HomeInputs(
        now = LocalDateTime.of(2026, 12, 15, 9, 5), car = null, obd = ObdLinkState.OFF, demo = false,
        gpsOn = true, gpsFix = false, satellites = null, bluetoothOn = false, deviceTempC = null,
        papersOverdue = 0, papersSoon = 0, papersSet = 0, redlineRpm = 6000, moving = false,
    )

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun beforeTheCarAnswers() {
        val s = HomeViewModel(FakeHome(start)).state.value
        assertTrue(s.ready)
        assertEquals("09:05", s.time)
        assertEquals("Tue 15 Dec", s.day)
        assertEquals(Tone.SEARCHING, s.gps.tone)
        assertEquals("OBD off", s.obd.label)
        assertEquals("BT off", s.bluetooth?.label)
        assertNull(s.voltage)
        assertEquals("—", s.speedText)
        assertEquals(listOf("Fuel", "Coolant", "Trip", "Range", "ODO"), s.readings.map { it.label })
        assertEquals(0, s.warnings)
    }

    @Test fun liveCarFillsTheDials() {
        val home = FakeHome(start)
        val vm = HomeViewModel(home)
        home.flow.value = start.copy(
            obd = ObdLinkState.LIVE, gpsFix = true, satellites = 9, demo = true, deviceTempC = 47.0, moving = true,
            car = CarNow(
                speedObd = 64.4, speedGps = 63.0, rpm = 2100.0, coolantC = 88.0, fuelPct = 62.0,
                voltage = 14.0, engineRunning = true, checkEngineOn = false, tripKm = 23.44, rangeKm = 310.2, odometerKm = 48213.0,
            ),
        )
        val s = vm.state.value
        assertEquals("64", s.speedText)
        assertEquals("OBD", s.speedFrom)
        assertEquals("2100", s.rpmText)
        assertEquals("GPS 9", s.gps.label)
        assertEquals("OBD demo", s.obd.label)
        assertTrue(s.demo)
        assertTrue(s.moving)
        assertEquals("14.0 V", s.voltage?.label)
        assertEquals(Tone.BAD, s.deviceTemp?.tone)
        assertEquals(1, s.warnings) // only the hot device
        val r = s.readings.associateBy { it.label }
        assertEquals("62 %", r["Fuel"]?.value)
        assertEquals("88 °C", r["Coolant"]?.value)
        assertEquals("23.4 km", r["Trip"]?.value)
        assertEquals("310 km", r["Range"]?.value)
        assertEquals("48 213 km", r["ODO"]?.value)
    }

    @Test fun coldEngineIsBlueAndLowFuelIsAmber() {
        val s = HomeViewModel.build(start.copy(car = CarNow(coolantC = 40.0, fuelPct = 9.0)))
        val r = s.readings.associateBy { it.label }
        assertEquals(Tone.SEARCHING, r["Coolant"]?.tone)
        assertEquals(Tone.WARN, r["Fuel"]?.tone)
        assertFalse(s.engineRunning)
    }

    /** Plan 3.3: every car and tablet size fits with no scrolling (Home is full screen; page dots taken off). */
    @Test fun everyScreenSizeFits() {
        val screens = listOf(853 to 480, 961 to 541, 1024 to 600, 1280 to 720, 1280 to 800, 960 to 540)
        // TV: 48 × 27 dp safe margins (plan 3.11).
        val content = screens.map { (w, h) -> w to h - 28 } + (960 - 96 to 540 - 54 - 28)
        for ((w, h) in content) {
            val width = w.dp
            val height = h.dp
            val z = homeSizes(width, height)
            val used = z.status + z.gauge + z.gap * 3
            assertTrue("$w×$h: height $used > $height", used <= height)
            val middle = width - z.rail - SWITCHER_WIDTH - z.gauge * 2 - z.gap * 3
            assertTrue("$w×$h: two dials leave $middle for the middle", middle >= 150.dp)
            assertTrue("$w×$h: dial ${z.gauge} too small", z.gauge >= 180.dp)
            // The eight cards in the left column stay big enough to touch.
            val card = (height - z.status - z.gap * 3) / 8
            assertTrue("$w×$h: a card is only $card high", card >= 48.dp)
        }
    }

    @Test fun headingChip() {
        val gps = HomeViewModel.build(start.copy(heading = Heading(44.6f, HeadingSource.GPS)))
        assertEquals("NE 45°", gps.heading?.label)
        assertEquals(Tone.OK, gps.heading?.tone)
        val guess = HomeViewModel.build(start.copy(heading = Heading(359.7f, HeadingSource.LAST)))
        assertEquals("N 0°", guess.heading?.label)
        assertEquals(Tone.SEARCHING, guess.heading?.tone)
        assertNull(HomeViewModel.build(start).heading)
    }
}
