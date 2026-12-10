package app.kite.probe

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import app.kite.probe.log.AppLog
import app.kite.probe.ui.ProbeApp
import app.kite.probe.ui.ProbeRunner

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ProbeApp(BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT))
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
