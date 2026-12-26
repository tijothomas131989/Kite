package app.kite.probe.camera

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.MainActivity
import app.kite.probe.R
import app.kite.probe.core.CameraAccess
import app.kite.probe.log.AppLog
import app.kite.probe.report.ScreenCaptureResult
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * The screen capture test (D40). If the car cameras are closed to apps, Kite
 * can still record the screen while the maker's 360 app shows them. Android
 * asks the user each time. Kite counts the frames the screen gives for
 * [SECONDS] seconds and keeps one frame as a still. Nothing leaves the device.
 */
object ScreenCapture {
    const val WARMUP_SECONDS = 4
    const val SECONDS = 15

    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var result by mutableStateOf<ScreenCaptureResult?>(null)
        private set

    private val main = MainScope() + app.kite.probe.log.LogErrors
    @Volatile private var frames = 0L
    @Volatile private var counting = false
    @Volatile private var snapWanted = false
    @Volatile private var snapLuma: Double? = null
    @Volatile private var snapFile: String? = null
    @Volatile private var stopped = false

    fun intent(context: Context): Intent {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        return if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
    }

    /** Starts the foreground service with the user's answer. Call from the activity, then open the camera app. */
    fun start(context: Context, resultCode: Int, data: Intent, appPackage: String?) {
        if (running) return
        running = true
        status = "Starting…"
        val i = Intent(context, ScreenCaptureService::class.java)
            .putExtra(EXTRA_CODE, resultCode)
            .putExtra(EXTRA_DATA, data)
            .putExtra(EXTRA_APP, appPackage)
        context.startForegroundService(i)
    }

    internal fun run(service: Service, resultCode: Int, data: Intent, appPackage: String?, done: () -> Unit) {
        val app = service.applicationContext
        val mpm = service.getSystemService(MediaProjectionManager::class.java)
        val projection = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
        if (projection == null) {
            finish(app, fail("Android did not give screen capture."), done)
            return
        }
        val thread = HandlerThread("kite-capture").apply { start() }
        val handler = Handler(thread.looper)
        stopped = false
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopped = true
            }
        }, handler)

        val (w, h, dpi) = screenSize(app)
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        frames = 0
        counting = false
        snapWanted = false
        snapLuma = null
        snapFile = null
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (counting) frames++
                if (snapWanted) {
                    snapWanted = false
                    snapshot(app, img, w, h)
                }
            } finally {
                img.close()
            }
        }, handler)
        var display: VirtualDisplay? = null
        try {
            display = projection.createVirtualDisplay(
                "kite-capture", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler,
            )
        } catch (e: Exception) {
            AppLog.i("capture", "Virtual display failed: ${e.message}")
        }
        if (display == null) {
            cleanUp(null, reader, projection, thread)
            finish(app, fail("Could not start the capture display."), done)
            return
        }
        AppLog.i("capture", "Screen capture started at ${w}x$h, app to show: ${appPackage ?: "none chosen"}")

        main.launch {
            for (s in WARMUP_SECONDS downTo 1) {
                status = "Open the 360 view now. Measuring in $s s…"
                delay(1_000)
            }
            frames = 0
            counting = true
            val t0 = SystemClock.elapsedRealtimeNanos()
            var left = SECONDS
            while (left > 0 && !stopped) {
                if (left == SECONDS / 2) snapWanted = true
                status = "Measuring: $left s left (${frames} frames)"
                delay(1_000)
                left--
            }
            counting = false
            val seconds = (SystemClock.elapsedRealtimeNanos() - t0) / 1e9
            val n = frames
            cleanUp(display, reader, projection, thread)
            val fps = CameraAccess.fps(n, seconds)
            val r = ScreenCaptureResult(
                width = w, height = h, seconds = seconds, frames = n, fps = fps,
                meanLuma = snapLuma, appOpened = appPackage, stillFile = snapFile,
                problem = when {
                    stopped && seconds < SECONDS - 1 -> "Android stopped the capture early."
                    snapLuma != null && snapLuma!! <= 8.0 -> "The captured picture is black: the camera layer is protected or was not on screen."
                    fps != null && fps < 10.0 -> "Few frames: the screen hardly changed (was the camera view open?)."
                    else -> null
                },
            )
            AppLog.i("capture", "Screen capture: $n frames in ${CameraAccess.fmt(seconds)} s = ${CameraAccess.fmt(fps)} fps, brightness ${CameraAccess.fmt(snapLuma)}, problem: ${r.problem ?: "none"}")
            finish(app, r, done)
        }
    }

    /** The user said no, or the service had nothing to work with. */
    fun abort(context: Context, problem: String) {
        finish(context.applicationContext, fail(problem)) {}
    }

    private fun fail(problem: String) = ScreenCaptureResult(0, 0, 0.0, 0, null, null, null, null, problem)

    private fun finish(app: Context, r: ScreenCaptureResult, done: () -> Unit) {
        main.launch {
            result = r
            running = false
            status = null
            CameraRunner.onScreenCapture(r)
            notifyDone(app, r)
            done()
        }
    }

    private fun cleanUp(display: VirtualDisplay?, reader: ImageReader, projection: MediaProjection, thread: HandlerThread) {
        runCatching { display?.release() }
        runCatching { reader.close() }
        runCatching { projection.stop() }
        thread.quitSafely()
    }

    /** One frame as a JPEG in this run's media folder, and its brightness. Runs once per test. */
    private fun snapshot(app: Context, img: android.media.Image, w: Int, h: Int) {
        runCatching {
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            snapLuma = CameraAccess.meanLuma(bytes, w, h, rowStride)
            // The last row is often not padded: give the bitmap a full-size buffer.
            val padded = Bitmap.createBitmap(rowStride / pixelStride, h, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes.copyOf(rowStride * h)))
            val bmp = if (padded.width == w) padded else Bitmap.createBitmap(padded, 0, 0, w, h)
            val file = File(CameraRunner.mediaDir(app), "screen-capture.jpg")
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (bmp !== padded) bmp.recycle()
            padded.recycle()
            snapFile = "media/${file.name}"
        }.onFailure { AppLog.i("capture", "Snapshot failed: ${it.message}") }
    }

    private fun screenSize(context: Context): Triple<Int, Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val dpi = context.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Triple(b.width(), b.height(), dpi)
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            Triple(m.widthPixels, m.heightPixels, dpi)
        }
    }

    internal fun notification(context: Context, text: String): Notification {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Camera tests", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 7, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_app)
            .setContentTitle("Kite screen capture test")
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun notifyDone(context: Context, r: ScreenCaptureResult) {
        val text = r.problem ?: "Done: ${CameraAccess.fmt(r.fps)} frames a second. Open the app to see the result."
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.notify(NOTIFY_DONE, notification(context, text))
        }
    }

    internal const val EXTRA_CODE = "code"
    internal const val EXTRA_DATA = "data"
    internal const val EXTRA_APP = "app"
    internal const val NOTIFY_RUNNING = 4101
    private const val NOTIFY_DONE = 4102
    private const val CHANNEL = "camera_tests"
}

/**
 * Foreground service Android requires for screen capture. Runs only during the test.
 * Declared (with foregroundServiceType mediaProjection) in the field-test manifest only;
 * the Play build never starts it, so lint's Play check has no manifest entry to read.
 */
@SuppressLint("ForegroundServiceType")
class ScreenCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = ScreenCapture.notification(this, "Recording the screen for the camera test")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ScreenCapture.NOTIFY_RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(ScreenCapture.NOTIFY_RUNNING, n)
        }
        val code = intent?.getIntExtra(ScreenCapture.EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(ScreenCapture.EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(ScreenCapture.EXTRA_DATA)
        }
        if (data == null) {
            ScreenCapture.abort(this, "No answer from the screen capture question.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ScreenCapture.run(this, code, data, intent?.getStringExtra(ScreenCapture.EXTRA_APP)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
