package app.kite.probe.drive

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.kite.probe.log.AppLog

/**
 * "The car is on": Kite was opened (as the home screen that is at start-up), or
 * the screen woke. "The car is off": the screen went dark and stayed dark.
 * Only with car mode switched on does anything start by itself.
 */
object DriveController {
    /** Stop was pressed: do not start again until the car has been off. */
    @Volatile var stoppedByUser = false

    /** True while a Kite screen is in front. */
    @Volatile var visible = false

    private val main = Handler(Looper.getMainLooper())
    private var watching = false

    fun watch(context: Context) {
        if (watching) return
        watching = true
        val app = context.applicationContext
        DriveSettings.load(app)
        val off = Runnable {
            AppLog.i("drive", "Screen off: recording ends")
            stoppedByUser = false
            if (DriveSettings.carMode) RecorderService.stop()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                main.removeCallbacks(off)
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    main.postDelayed(off, RecordingPolicy.SCREEN_OFF_GRACE_MS)
                } else {
                    carOn(app, "screen on")
                }
            }
        }
        // Screen broadcasts come from the system only; no other app can send them.
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        app.registerReceiver(receiver, filter)
    }

    /** The Stop button. */
    fun stop() {
        stoppedByUser = true
        RecorderService.stop()
    }

    fun carOn(context: Context, why: String) {
        DriveSettings.load(context)
        val camera = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        // Android 14 and newer only let a camera service start while Kite is on screen.
        if (Build.VERSION.SDK_INT >= 34 && !visible) return
        if (RecordingPolicy.autoStart(DriveSettings.carMode, camera, stoppedByUser, RecorderService.recording)) {
            AppLog.i("drive", "Recording starts by itself ($why)")
            RecorderService.start(context)
        }
    }
}
