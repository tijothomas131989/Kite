package app.kite.probe

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import app.kite.probe.location.GpsMonitor
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.Drive
import app.kite.probe.ui.ProbeApp
import app.kite.probe.ui.ProbeRunner

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Car side: load the car profile and saved cross-checks, start the
        // dashboard loop, and GPS if already allowed (asked on the Location screen).
        Drive.ensureStarted(this)
        CrossCheckStore.load(this)
        if (GpsMonitor.hasPermission(this)) GpsMonitor.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ProbeApp(BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT))
            }
        }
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
