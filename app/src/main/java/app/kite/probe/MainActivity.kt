package app.kite.probe

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.kite.probe.domain.model.PreviewSizes
import app.kite.probe.presentation.profile.PreviewFrame
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.presentation.profile.rememberUiProfile
import app.kite.probe.log.AppLog
import app.kite.probe.trip.ExpensesStore
import app.kite.probe.ui.KiteTheme
import app.kite.probe.ui.ProbeApp
import app.kite.probe.ui.ProbeRunner
import app.kite.probe.ui.ScreenshotHook

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        takeShared(intent)
        takeOpen(intent)
        ScreenshotHook.take(this, intent)
        val container = (application as KiteApp).container
        setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                // Screen-size preview (plan step 1.9): test builds only.
                val previewId by container.settings.previewSize.collectAsState()
                val preview = if (BuildConfig.FIELD_TEST || BuildConfig.DEBUG) PreviewSizes.byId(previewId) else null
                KiteTheme {
                    PreviewFrame(preview, onExit = { container.settings.setPreviewSize(null) }) {
                        CompositionLocalProvider(LocalUiProfile provides rememberUiProfile(container, preview)) {
                            ProbeApp()
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
        takeOpen(intent)
        ScreenshotHook.take(this, intent)
    }

    /** A reminder notification opens its page (plan 4.6). Only known pages. */
    private fun takeOpen(intent: Intent?) {
        // Kite as the home screen: note when the unit opens it by itself after starting (car check, question 6).
        if (intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
            val up = android.os.SystemClock.elapsedRealtime() / 1000
            if (up < 300) app.kite.probe.check.CarCheck.home(this, "Kite came up by itself after a restart (unit up $up s).")
        }
        val page = intent?.getStringExtra(app.kite.probe.trip.Reminders.OPEN) ?: return
        if (page == "PAPERS") {
            ScreenshotHook.requestedStack = "DASHBOARD,PAPERS"
            AppLog.i("papers", "Opened from a reminder")
        }
        intent.removeExtra(app.kite.probe.trip.Reminders.OPEN)
    }

    /** A FASTag or fuel SMS shared from the messages app goes to the Expenses form (D38). */
    private fun takeShared(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let {
                ExpensesStore.sharedText = it.take(2000)
                AppLog.i("expenses", "Text shared into Kite")
            }
        }
    }

    // Logged so a report explains gaps: Android stops cameras (and may slow
    // sensors) while the app is off screen.
    override fun onStart() {
        super.onStart()
        AppLog.i("app", "On screen")
        // The car is on: with car mode, recording starts by itself.
        app.kite.probe.drive.DriveController.visible = true
        app.kite.probe.drive.DriveController.carOn(this, "Kite opened")
        // The family link (D157): the car screen listens, a linked phone sends what changed.
        app.kite.probe.family.CarLink.load(this, (application as KiteApp).container.carData)
        app.kite.probe.family.CarLink.onOpen(this)
        app.kite.probe.check.CarCheck.savePower(this)
    }

    override fun onStop() {
        app.kite.probe.drive.DriveController.visible = false
        AppLog.i("app", "Left the screen (another app, home, or screen off)")
        app.kite.probe.drive.DriveSettings.viewSettled()
        super.onStop()
    }

    /**
     * Records each distinct button for the live input test, then lets the app
     * handle it as usual. Volume, media and steering-wheel keys arrive here.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.repeatCount == 0) {
            val device = event.device?.name ?: "unknown device"
            ProbeRunner.onKey("${KeyEvent.keyCodeToString(keyCode)} ($device)")
        }
        return super.onKeyDown(keyCode, event)
    }
}
