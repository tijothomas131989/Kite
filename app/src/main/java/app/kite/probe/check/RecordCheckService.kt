package app.kite.probe.check

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.media.MediaExtractor
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.MainActivity
import app.kite.probe.R
import app.kite.probe.camera.CameraEvents
import app.kite.probe.camera.CameraSizes
import app.kite.probe.camera.createSession
import app.kite.probe.camera.openCamera
import app.kite.probe.log.LogErrors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Questions 1, 2 and 9: records the 4-view camera for 10 or 30 minutes in
 * pieces of about a minute, as the recorder of Stage 2 will. A foreground
 * service, so it goes on while the car's own apps are on screen. When the
 * camera is taken away it waits and starts again, and counts the lost time.
 */
class RecordCheckService : Service() {
    private val scope = MainScope() + LogErrors
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val minutes = intent?.getIntExtra(EXTRA_MINUTES, 10) ?: 10
        val n = notification("Recording the camera for $minutes minutes")
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIFY, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) else startForeground(NOTIFY, n)
        } catch (e: Exception) {
            CarCheck.event(this, "record_service_refused", "${e.javaClass.simpleName}: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        running = true
        stopAsked = false
        job = scope.launch(Dispatchers.Default) {
            try {
                val result = record(minutes)
                CarCheck.answer(this@RecordCheckService, if (minutes >= 30) "long" else "record", result)
            } catch (e: Exception) {
                CarCheck.answer(this@RecordCheckService, if (minutes >= 30) "long" else "record", "Failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                running = false
                progress = ""
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAsked = true
        super.onDestroy()
    }

    /** One open camera with its recorder. */
    private inner class Take(
        val device: CameraDevice,
        val session: CameraCaptureSession,
        val recorder: MediaRecorder,
        val extra: ImageReader,
    )

    private class Piece(val file: File?, val uri: Uri?, val pfd: ParcelFileDescriptor)

    private val pieces = ArrayList<Piece>()
    private val finished = ArrayList<Piece>()
    private var pieceCount = 0
    private var bytesDone = 0L
    @Volatile private var lost: String? = null
    private val gaps = FrameGaps()
    private val thread = HandlerThread("kite-check-rec").also { it.start() }
    private val handler = Handler(thread.looper)

    private fun inside(): File = File(filesDir, "check-rec").also { it.mkdirs() }

    @Synchronized
    private fun nextPiece(folder: Uri?): Piece {
        val name = RecordingNames.video(LocalTime.now().format(TIME), "360")
        val piece = if (folder != null) {
            val (uri, pfd) = PenDrive.create(this, folder, name, "video/mp4")
            Piece(null, uri, pfd)
        } else {
            val f = File(inside(), name)
            Piece(f, null, ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE))
        }
        pieces += piece
        return piece
    }

    /** Closes finished pieces. Inside the unit only the last two are kept, to spare its storage. */
    @Synchronized
    private fun closeOld(keepOpen: Int) {
        while (pieces.size > keepOpen) {
            val p = pieces.removeAt(0)
            val size = runCatching { p.pfd.statSize }.getOrDefault(0L)
            runCatching { p.pfd.close() }
            if (size > 0L) {
                bytesDone += size
                pieceCount++
                finished += p
            } else {
                // Nothing was written: leave no empty file behind.
                p.file?.delete()
                p.uri?.let { runCatching { DocumentsContract.deleteDocument(contentResolver, it) } }
            }
        }
        inside().listFiles().orEmpty().sortedBy { it.lastModified() }.dropLast(2).forEach { it.delete() }
    }

    /** Reads the frame times back out of the recorded files: the proof that nothing is missing. */
    private fun checkFiles(): String {
        var checked = 0
        var unreadable = 0
        var frames = 0L
        var longestUs = 0L
        for (p in finished.toList()) {
            if (p.file != null && !p.file.exists()) continue
            val extractor = MediaExtractor()
            try {
                if (p.file != null) extractor.setDataSource(p.file.path) else extractor.setDataSource(this, p.uri ?: continue, null)
                extractor.selectTrack(0)
                var last = -1L
                while (true) {
                    val t = extractor.sampleTime
                    if (t < 0) break
                    frames++
                    if (last >= 0 && t - last > longestUs) longestUs = t - last
                    last = t
                    if (!extractor.advance()) break
                }
                checked++
            } catch (e: Exception) {
                unreadable++
                CarCheck.event(this, "record_file_unreadable", "${e.message}")
            } finally {
                extractor.release()
            }
        }
        return "Files read back: $checked, unreadable: $unreadable, frames in them: $frames, longest pause inside a file: ${longestUs / 1000} ms."
    }

    @SuppressLint("MissingPermission")
    private suspend fun open(cm: CameraManager, id: String, width: Int, height: Int, folder: Uri?): Take {
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        var device: CameraDevice? = null
        var reader: ImageReader? = null
        try {
            val dev = openCamera(this, cm, id, handler) { why -> lost = why }.also { device = it }
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setOutputFile(nextPiece(folder).pfd.fileDescriptor)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(width, height)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(BIT_RATE)
            rec.setMaxFileSize(PIECE_BYTES)
            rec.setOnInfoListener { r, what, _ ->
                runCatching {
                    when (what) {
                        MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING -> r.setNextOutputFile(nextPiece(folder).pfd.fileDescriptor)
                        MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED -> closeOld(keepOpen = 1)
                    }
                }.onFailure { CarCheck.event(this, "record_next_piece_failed", "${it.message}") }
            }
            rec.setOnErrorListener { _, what, extra -> lost = "recorder error $what/$extra" }
            rec.prepare()
            val surface = rec.surface
            // A second stream, as a view on the screen would take (question 9).
            val small = CameraSizes.pick(cm, id, ImageFormat.YUV_420_888, 640, 480)
            val extra = ImageReader.newInstance(small?.width ?: 640, small?.height ?: 480, ImageFormat.YUV_420_888, 2).also { reader = it }
            extra.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, handler)
            val surfaces = listOf(surface, extra.surface)
            val (session, both) = try {
                createSession(dev, surfaces, handler) to true
            } catch (e: Exception) {
                CarCheck.event(this, "record_two_streams_refused", "${e.message}")
                createSession(dev, listOf(surface), handler) to false
            }
            val request = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
                if (both) addTarget(extra.surface)
            }
            session.setRepeatingRequest(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    result.get(CaptureResult.SENSOR_TIMESTAMP)?.let(gaps::add)
                }
            }, handler)
            rec.start()
            return Take(dev, session, rec, extra)
        } catch (e: Exception) {
            runCatching { rec.release() }
            runCatching { device?.close() }
            runCatching { reader?.close() }
            closeOld(keepOpen = 0)
            throw e
        }
    }

    private fun close(t: Take) {
        runCatching { t.session.stopRepeating() }
        runCatching { t.recorder.stop() }
        runCatching { t.recorder.release() }
        runCatching { t.session.close() }
        runCatching { t.device.close() }
        runCatching { t.extra.close() }
        closeOld(keepOpen = 0)
    }

    private suspend fun record(minutes: Int): String {
        val cm = getSystemService(CameraManager::class.java)
        val id = CarCheck.quadId ?: return "Do step 1 (Cameras) first."
        val sizes = CameraTest.recordSizes(cm, id)
        val size = sizes.firstOrNull { it.width == 1280 && it.height == 720 } ?: sizes.firstOrNull() ?: return "Camera $id offers no video size."
        val folder = CarCheck.treeUri?.let { tree ->
            runCatching { PenDrive.dayFolder(this, Uri.parse(tree)) }.onFailure { CarCheck.event(this, "record_no_pendrive", "${it.message}") }.getOrNull()
        }
        val power = getSystemService(PowerManager::class.java)
        val activity = getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo()
        var taken = 0
        var lostMs = 0L
        var lostSince = 0L
        var hottest = 0
        var lowest = Long.MAX_VALUE
        var take: Take? = null
        var failures = 0
        var ended = "Time was up."
        var files = ""
        val start = SystemClock.elapsedRealtime()
        val end = start + minutes * 60_000L
        var second = 0
        lost = null
        try {
            while (SystemClock.elapsedRealtime() < end) {
                if (stopAsked) {
                    ended = "Stopped by hand."
                    break
                }
                if (take == null) {
                    try {
                        take = open(cm, id, size.width, size.height, folder)
                        failures = 0
                        if (lostSince != 0L) {
                            lostMs += SystemClock.elapsedRealtime() - lostSince
                            lostSince = 0L
                            CarCheck.event(this, "record_camera_back")
                        }
                    } catch (e: Exception) {
                        failures++
                        if (failures == 1) CarCheck.event(this, "record_cannot_open", "${e.message}")
                        // Never opened at all: something is wrong, not just busy.
                        if (second == 0 && failures >= 3) return "Could not record: ${e.message}"
                        if (lostSince == 0L) lostSince = SystemClock.elapsedRealtime()
                        delay(3_000)
                    }
                }
                delay(1_000)
                val why = lost
                if (why != null) {
                    lost = null
                    taken++
                    CarCheck.event(this, "record_camera_taken", "$why after ${(SystemClock.elapsedRealtime() - start) / 1000} s")
                    take?.let(::close)
                    take = null
                    gaps.breakHere()
                    lostSince = SystemClock.elapsedRealtime()
                    delay(2_000)
                }
                second++
                val elapsed = (SystemClock.elapsedRealtime() - start) / 1000
                progress = "Recording: ${elapsed / 60}:${"%02d".format(elapsed % 60)} of $minutes:00" + if (take == null) " (waiting for the camera)" else ""
                if (second % 10 == 0) {
                    val heat = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
                    activity.getMemoryInfo(memory)
                    hottest = maxOf(hottest, heat)
                    lowest = minOf(lowest, memory.availMem)
                    CarCheck.event(this, "record_sample", "frames ${gaps.frames}, gaps ${gaps.gaps}, heat $heat, free memory ${memory.availMem / 1_048_576} MB, ${zones()}")
                    if (heat >= PowerManager.THERMAL_STATUS_SEVERE) {
                        ended = "Stopped: the unit got too hot."
                        break
                    }
                    if (StatFs(filesDir.path).availableBytes < 500L * 1_048_576) {
                        ended = "Stopped: the unit's storage is nearly full."
                        break
                    }
                }
            }
        } finally {
            if (lostSince != 0L) lostMs += SystemClock.elapsedRealtime() - lostSince
            take?.let(::close)
            progress = "Reading the files back…"
            files = runCatching { checkFiles() }.getOrElse { "Files could not be read back: ${it.message}" }
            inside().deleteRecursively()
        }
        val result = RecordResult(
            size = "${size.width}x${size.height}",
            seconds = (SystemClock.elapsedRealtime() - start) / 1000,
            frames = gaps.frames,
            gaps = gaps.gaps,
            longestGapMs = gaps.longestNs / 1_000_000,
            pieces = pieceCount,
            bytes = bytesDone,
            lost = taken,
            lostSeconds = lostMs / 1000,
            hottest = hottest,
            where = if (folder != null) "the pendrive" else "the unit",
            ended = ended,
        ).line() + " " + files + if (lowest != Long.MAX_VALUE) " Least free memory ${lowest / 1_048_576} MB." else ""
        CameraEvents.log(this, id, "check_record", result)
        return result
    }

    /** The warmest sensor the unit lets an app read, in °C. */
    private fun zones(): String {
        val temps = File("/sys/class/thermal").listFiles().orEmpty().mapNotNull { z ->
            runCatching { File(z, "temp").readText().trim().toFloat() }.getOrNull()
        }.map { if (it > 1000) it / 1000 else it }.filter { it in 1f..150f }
        return temps.maxOrNull()?.let { "warmest %.0f C".format(it) } ?: "no temperature readable"
    }

    private fun notification(text: String): Notification {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(CHANNEL, "Car check", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 8, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_app)
            .setContentTitle("Kite car check")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val EXTRA_MINUTES = "minutes"
        private const val CHANNEL = "car_check"
        private const val NOTIFY = 41
        private const val BIT_RATE = 8_000_000

        /** About a minute at [BIT_RATE]. */
        private const val PIECE_BYTES = 60L * 1_000_000
        private val TIME = DateTimeFormatter.ofPattern("HHmmss")

        var running by mutableStateOf(false)
            private set
        var progress by mutableStateOf("")
            private set
        @Volatile private var stopAsked = false

        fun start(context: Context, minutes: Int) {
            val i = Intent(context, RecordCheckService::class.java).putExtra(EXTRA_MINUTES, minutes)
            runCatching { context.startForegroundService(i) }
                .onFailure { CarCheck.event(context, "record_service_refused", "${it.message}") }
        }

        fun stop() {
            stopAsked = true
        }
    }
}
