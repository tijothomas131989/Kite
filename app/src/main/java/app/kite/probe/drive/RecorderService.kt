package app.kite.probe.drive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaExtractor
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.MainActivity
import app.kite.probe.R
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.AppLog
import app.kite.probe.log.LogErrors
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Records the car camera in pieces of about a minute to the pendrive, with the
 * GPS and OBD data beside them (docs/DRIVE-PLAN.md section 6). It runs as a
 * foreground service, so it goes on while other screens or apps are used. No
 * sound is recorded.
 */
class RecorderService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + LogErrors)
    private var job: Job? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    // The type is declared in src/main's manifest. Lint reads only the Play variant's own manifest
    // file, so it does not see it; CI checks the built APK instead.
    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DriveSettings.load(this)
        if (intent?.action == ACTION_STOP) {
            DriveController.stoppedByUser = true
            stopAsked = true
            if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        val minutes = intent?.getIntExtra(EXTRA_MINUTES, 0) ?: 0
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            problem = "The camera is not allowed yet."
            stopSelf()
            return START_NOT_STICKY
        }
        val location = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        try {
            val n = notification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                if (location) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startForeground(NOTIFY, n, type)
            } else {
                startForeground(NOTIFY, n)
            }
        } catch (e: Exception) {
            // Android refuses when Kite is not on screen: say so instead of failing quietly.
            problem = "Android would not let recording start by itself. Open Kite to start it."
            AppLog.i("record", "Foreground refused: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_STICKY
        stopAsked = false
        recording = true
        if (location) main.post { GpsMonitor.start(applicationContext) }
        job = scope.launch {
            var result = ""
            try {
                result = record(minutes)
            } catch (e: Exception) {
                result = "Failed: ${e.message ?: e.javaClass.simpleName}"
                problem = result
                AppLog.i("record", result)
            } finally {
                recording = false
                sinceMs = 0L
                if (minutes > 0) onTestDone?.let { done -> main.post { done(minutes, result) } }
                stopSelf()
            }
        }
        // Android may end the service (a pendrive pulled out can do that): start again then.
        return START_STICKY
    }

    override fun onDestroy() {
        stopAsked = true
        super.onDestroy()
    }

    /** One video file being written. */
    private class Piece(val file: File?, val uri: Uri?, val pfd: ParcelFileDescriptor)

    /** One recorder with its place on the hub. */
    private class Take(val recorder: MediaRecorder, val target: CameraHub.Target)

    private val pieces = ArrayList<Piece>()
    private val finished = ArrayList<Piece>()
    private var pieceCount = 0
    private var bytes = 0L
    @Volatile private var folder: Uri? = null
    @Volatile private var recorderError: String? = null
    private var label = "360"

    private fun inside(): File = File(getExternalFilesDir(null) ?: filesDir, "Recordings/${LocalDate.now()}").also { it.mkdirs() }

    @Synchronized
    private fun nextPiece(): Piece {
        val name = RecordingNames.video(LocalTime.now(), label)
        val tree = DriveSettings.treeUri
        if (folder != null && tree != null) {
            // The date may have changed since the last piece.
            runCatching {
                val day = PendriveStore.dayFolder(this, Uri.parse(tree), LocalDate.now())
                val (uri, pfd) = PendriveStore.create(this, day, name, "video/mp4")
                folder = day
                return Piece(null, uri, pfd).also { pieces += it }
            }.onFailure {
                AppLog.i("record", "Pendrive not writable: ${it.message}")
                folder = null
            }
        }
        val f = File(inside(), name)
        return Piece(f, null, ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE)).also { pieces += it }
    }

    /** Closes finished pieces, so a power cut can only harm the one being written. */
    @Synchronized
    private fun closeOld(keep: Int) {
        while (pieces.size > keep) {
            val p = pieces.removeAt(0)
            val size = runCatching { p.pfd.statSize }.getOrDefault(0L)
            runCatching { p.pfd.fileDescriptor.sync() }
            runCatching { p.pfd.close() }
            if (size > 0L) {
                bytes += size
                pieceCount++
                if (finished.size < KEEP_CHECKED) finished += p
            } else {
                // Nothing was written: leave no empty file behind.
                p.file?.delete()
                p.uri?.let { PendriveStore.delete(this, it) }
            }
        }
    }

    private fun open(size: Size, gaps: FrameGaps): Take {
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setOutputFile(nextPiece().pfd.fileDescriptor)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(size.width, size.height)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(BIT_RATE)
            rec.setMaxFileSize(PIECE_BYTES)
            rec.setOnInfoListener { r, what, _ ->
                runCatching {
                    when (what) {
                        MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING -> r.setNextOutputFile(nextPiece().pfd.fileDescriptor)
                        MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED -> closeOld(keep = 1)
                    }
                }.onFailure { recorderError = "next file: ${it.message}" }
            }
            rec.setOnErrorListener { _, what, extra -> recorderError = "recorder error $what/$extra" }
            rec.prepare()
            val surface = rec.surface
            rec.start()
            return Take(rec, CameraHub.attach(this, surface, recording = true, gaps = gaps))
        } catch (e: Exception) {
            runCatching { rec.release() }
            closeOld(keep = 0)
            throw e
        }
    }

    private fun close(t: Take) {
        CameraHub.detach(t.target)
        runCatching { t.recorder.stop() }
        runCatching { t.recorder.release() }
        closeOld(keep = 0)
    }

    private fun pendriveFolder(): Uri? {
        val tree = DriveSettings.treeUri ?: return null
        return runCatching { PendriveStore.dayFolder(this, Uri.parse(tree), LocalDate.now()) }.getOrNull()
    }

    private suspend fun record(minutes: Int): String {
        val choice = CameraHub.choose(this) ?: return "This device has no camera Kite can record."
        label = if (DriveSettings.cameraIsQuad || DriveSettings.cameraId == null) "360" else "cam${choice.id}"
        val size = choice.upright
        val started = LocalDateTime.now()
        val begin = SystemClock.elapsedRealtime()
        sinceMs = begin
        folder = pendriveFolder()
        var onDrive = folder != null
        val trip = TripLog(this, folder, inside(), started)
        val gaps = FrameGaps()
        val power = getSystemService(PowerManager::class.java)
        val lostBefore = CameraHub.timesLost
        var lostSeconds = 0L
        var hottest = 0
        var take: Take? = null
        var failures = 0
        var second = 0
        var ended = "Stopped."
        var proof = ""
        fun note(text: String) {
            AppLog.i("record", text)
            trip.event(text)
        }
        note("Recording started: camera ${choice.id}, ${size.width}x${size.height}, on ${if (onDrive) "the pendrive" else "the unit"}")
        try {
            while (!stopAsked) {
                if (minutes > 0 && SystemClock.elapsedRealtime() - begin >= minutes * 60_000L) {
                    ended = "Time was up."
                    break
                }
                if (take == null) {
                    try {
                        recorderError = null
                        take = open(size, gaps)
                        failures = 0
                    } catch (e: Exception) {
                        failures++
                        note("Could not start the recorder: ${e.message}")
                        if (failures >= 5) {
                            ended = "Stopped: the recorder would not start (${e.message})."
                            break
                        }
                        delay(3_000)
                        continue
                    }
                }
                delay(1_000)
                second++
                trip.sample()
                if (CameraHub.state != CameraHub.State.LIVE) lostSeconds++
                problem = CameraHub.problem ?: if (onDrive || DriveSettings.treeUri == null) null else "No pendrive: recording inside the unit."
                where = if (folder != null) "pendrive" else "unit"
                recorderError?.let { why ->
                    note("The recorder stopped: $why. Starting again.")
                    take?.let(::close)
                    take = null
                    gaps.breakHere()
                    folder = pendriveFolder()
                    onDrive = folder != null
                }
                if (second % 10 != 0) continue
                if (Build.VERSION.SDK_INT >= 29) {
                    val heat = power.currentThermalStatus
                    hottest = maxOf(hottest, heat)
                    if (heat >= PowerManager.THERMAL_STATUS_SEVERE) {
                        ended = "Stopped: the unit got too hot."
                        break
                    }
                }
                // Pendrive gone, or back.
                val now = pendriveFolder()
                if ((now != null) != (folder != null)) {
                    note(if (now != null) "Pendrive back: recording to it again" else "Pendrive gone: recording inside the unit")
                    take?.let(::close)
                    take = null
                    gaps.breakHere()
                    folder = now
                    onDrive = now != null
                }
                val free = synchronized(this) { pieces.lastOrNull()?.pfd }?.let(PendriveStore::freeBytes)
                if (free != null) freeGb = free / 1e9
                if (folder != null) {
                    if (free != null && free < LOW_BYTES) {
                        val tree = DriveSettings.treeUri
                        if (DriveSettings.deleteOldest && tree != null) {
                            val gone = runCatching {
                                PendriveStore.makeRoom(this, Uri.parse(tree), LocalDate.now(), RecordingNames.time(started.toLocalTime()), free, LOW_BYTES * 2)
                            }.getOrDefault(0)
                            note("Pendrive nearly full: $gone old file(s) deleted")
                            if (gone == 0 && free < STOP_BYTES) {
                                ended = "Stopped: the pendrive is full."
                                break
                            }
                        } else if (free < STOP_BYTES) {
                            ended = "Stopped: the pendrive is full."
                            break
                        }
                    }
                } else {
                    trimInside()
                    if (StatFs(filesDir.path).availableBytes < LOW_BYTES) {
                        ended = "Stopped: the unit's storage is nearly full."
                        break
                    }
                }
            }
        } finally {
            take?.let(::close)
            // A test recording is read back: the proof that nothing is missing.
            if (minutes > 0) proof = checkFiles()
            if (proof.isNotEmpty()) note(proof)
            note("Recording ended. $ended")
        }
        val summary = RecordSummary(
            size = "${size.width}x${size.height}",
            seconds = (SystemClock.elapsedRealtime() - begin) / 1000,
            frames = gaps.frames,
            gaps = gaps.gaps,
            longestGapMs = gaps.longestNs / 1_000_000,
            pieces = pieceCount,
            bytes = bytes,
            lost = CameraHub.timesLost - lostBefore,
            lostSeconds = lostSeconds,
            hottest = hottest,
            where = if (onDrive) "the pendrive" else "the unit",
            ended = ended,
        ).line() + if (proof.isNotEmpty()) " $proof" else ""
        trip.close(choice.id, "${size.width}x${size.height}", summary)
        lastSummary = summary
        return summary
    }

    /** Without a pendrive, recordings inside the unit are kept to [INSIDE_BYTES], oldest deleted. */
    private fun trimInside() {
        val root = File(getExternalFilesDir(null) ?: filesDir, "Recordings")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "mp4" }.sortedBy { it.lastModified() }.toList()
        var total = files.sumOf { it.length() }
        for (f in files.dropLast(1)) {
            if (total <= INSIDE_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    /** Reads the frame times back out of the first pieces: proof for the helper's report. */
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
                AppLog.i("record", "Unreadable file: ${e.message}")
            } finally {
                extractor.release()
            }
        }
        return "Files read back: $checked, unreadable: $unreadable, frames in them: $frames, longest pause inside a file: ${longestUs / 1000} ms."
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 8, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 9, Intent(this, RecorderService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_app)
            .setContentTitle("Kite is recording")
            .setContentText("The camera, place and car data are being saved on this device.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val EXTRA_MINUTES = "minutes"
        private const val ACTION_STOP = "app.kite.probe.drive.STOP"
        private const val CHANNEL = "recording"
        private const val NOTIFY = 41
        private const val BIT_RATE = 8_000_000

        /** About a minute at [BIT_RATE]. */
        private const val PIECE_BYTES = 60L * 1_000_000
        private const val LOW_BYTES = 1_500L * 1_000_000
        private const val STOP_BYTES = 300L * 1_000_000
        private const val INSIDE_BYTES = 1_000L * 1_000_000
        private const val KEEP_CHECKED = 40

        var recording by mutableStateOf(false)
            private set
        /** When this recording began ([SystemClock.elapsedRealtime]); 0 when not recording. */
        var sinceMs by mutableStateOf(0L)
            private set
        var where by mutableStateOf("")
            private set
        var freeGb by mutableStateOf<Double?>(null)
            private set
        var problem by mutableStateOf<String?>(null)
            private set
        var lastSummary by mutableStateOf<String?>(null)
            private set

        /** Told the result of a timed test recording. */
        var onTestDone: ((Int, String) -> Unit)? = null

        @Volatile private var stopAsked = false

        /** Starts recording; with [minutes] above 0, a test of that length. */
        fun start(context: Context, minutes: Int = 0) {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                problem = "The camera is not allowed yet."
                return
            }
            val i = Intent(context, RecorderService::class.java).putExtra(EXTRA_MINUTES, minutes)
            runCatching { context.startForegroundService(i) }.onFailure {
                problem = "Recording could not start: ${it.message}"
                AppLog.i("record", "Service refused: ${it.message}")
            }
        }

        fun stop() {
            stopAsked = true
        }
    }
}
