package app.kite.probe

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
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
        ScreenshotHook.take(this, intent)
        val container = (application as KiteApp).container
        setContent {
            CompositionLocalProvider(LocalAppContainer provides container) {
                CompositionLocalProvider(LocalUiProfile provides rememberUiProfile(container)) {
                    KiteTheme {
                        ProbeApp(BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT))
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
        ScreenshotHook.take(this, intent)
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
    }

    override fun onStop() {
        AppLog.i("app", "Left the screen (another app, home, or screen off)")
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
