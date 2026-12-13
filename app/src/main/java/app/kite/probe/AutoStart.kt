package app.kite.probe

import android.content.Context
import app.kite.probe.camera.CameraRunner
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.ui.ProbeRunner

/**
 * Everything that starts on its own once the permissions are answered: the
 * tablet checks (device, graphics, sensors with the rate test), GPS, and the
 * OBD adapter. Safe to call again: each part skips itself if already running.
 * Camera details are read at start; opening a camera (preview, stills, clips)
 * and the stress test need a tap, as does the codec concurrency test (D20, D27).
 */
object AutoStart {
    private var checksStarted = false

    fun run(context: Context) {
        if (!checksStarted) {
            checksStarted = true
            AppLog.i("auto", "Running the tablet checks")
            ProbeRunner.runAll(context, withRateTest = BuildConfig.FIELD_TEST)
            CameraRunner.refresh(context)
        }
        if (GpsMonitor.hasPermission(context)) GpsMonitor.start(context)
        ObdManager.autoConnect(context)
    }
}
