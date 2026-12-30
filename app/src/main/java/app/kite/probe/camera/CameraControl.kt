package app.kite.probe.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.util.Range
import android.util.Size
import android.view.Surface
import app.kite.probe.log.AppLog
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileDescriptor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** camera_events.log: every open, close, error and capture, per camera. */
object CameraEvents {
    private var csv: CsvWriter? = null

    @Synchronized
    fun log(context: Context, cameraId: String, event: String, detail: String = "") {
        val w = csv ?: SessionLog.csv(context, "camera_events.log", "camera_id,event,detail").also { csv = it }
        w.row(cameraId, event, detail)
        if (event != "frame") AppLog.i("camera", "$cameraId $event $detail")
    }
}

class CameraException(message: String) : Exception(message)

object CameraSizes {
    /** Largest size of [format] not bigger than [maxW] x [maxH] (either orientation). */
    fun pick(cm: CameraManager, id: String, format: Int, maxW: Int, maxH: Int): Size? {
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = runCatching { map.getOutputSizes(format) }.getOrNull() ?: return null
        return sizes.filter { maxOf(it.width, it.height) <= maxOf(maxW, maxH) && minOf(it.width, it.height) <= minOf(maxW, maxH) }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
    }

    fun forTexture(cm: CameraManager, id: String, maxW: Int, maxH: Int): Size? {
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return null
        return sizes.filter { it.width <= maxW && it.height <= maxH }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
    }

    /** For MediaRecorder: a size the camera offers for MediaRecorder, up to [maxW] x [maxH]. */
    fun forRecorder(cm: CameraManager, id: String, maxW: Int, maxH: Int): Size? {
        val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(MediaRecorder::class.java) ?: return null
        return sizes.filter { it.width <= maxW && it.height <= maxH }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
    }
}

/** Opens a camera device on [handler], suspending until it is open or fails. */
@SuppressLint("MissingPermission")
/**
 * Opens camera [id], suspending until it is open. [onLost] is called if the
 * camera is taken away later (another app, an error, or the app leaving the
 * screen), so a recording can say why it stopped.
 */
suspend fun openCamera(
    context: Context,
    cm: CameraManager,
    id: String,
    handler: Handler,
    onLost: ((String) -> Unit)? = null,
): CameraDevice =
    suspendCancellableCoroutine { cont ->
        // The last line before a driver crash says which camera and how much memory was free.
        CameraEvents.log(context, id, "opening", app.kite.probe.log.MemoryInfo.line(context))
        try {
            cm.openCamera(
                id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        CameraEvents.log(context, id, "opened")
                        if (cont.isActive) cont.resume(camera) else camera.close()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        CameraEvents.log(context, id, "disconnected")
                        camera.close()
                        if (cont.isActive) cont.resumeWithException(CameraException("camera $id disconnected (in use by another app?)")) else onLost?.invoke("disconnected")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        val why = when (error) {
                            CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "in use"
                            CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "too many cameras open at once"
                            CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "disabled by policy"
                            CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "device error"
                            CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "camera service error"
                            else -> "error $error"
                        }
                        CameraEvents.log(context, id, "error", why)
                        camera.close()
                        if (cont.isActive) cont.resumeWithException(CameraException("camera $id: $why")) else onLost?.invoke(why)
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            CameraEvents.log(context, id, "open_failed", "${e.javaClass.simpleName}: ${e.message}")
            if (cont.isActive) cont.resumeWithException(e)
        }
    }

/** Creates a capture session on [surfaces], suspending until configured. */
@Suppress("DEPRECATION")
suspend fun createSession(device: CameraDevice, surfaces: List<Surface>, handler: Handler): CameraCaptureSession =
    suspendCancellableCoroutine { cont ->
        try {
            device.createCaptureSession(
                surfaces,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cont.isActive) cont.resume(session)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (cont.isActive) cont.resumeWithException(CameraException("camera ${device.id}: the stream setup was refused"))
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            if (cont.isActive) cont.resumeWithException(e)
        }
    }

/**
 * Live preview of one camera into a SurfaceTexture, with a JPEG still on
 * demand. One per screen; close it when the preview goes away.
 */
class PreviewCamera(private val context: Context, val id: String) {
    private val cm = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("kite-cam-$id").also { it.start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null

    var previewSize: Size? = null
        private set
    val sensorOrientation: Int = runCatching { cm.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0 }.getOrDefault(0)

    fun choosePreviewSize(): Size? = CameraSizes.forTexture(cm, id, 1280, 720).also { previewSize = it }

    private var sink: ImageReader? = null

    suspend fun start(texture: SurfaceTexture) {
        val size = previewSize ?: choosePreviewSize() ?: throw CameraException("camera $id offers no preview size")
        texture.setDefaultBufferSize(size.width, size.height)
        startOn(Surface(texture).also { previewSurface = it }, size)
    }

    /** Runs the camera without a screen (frames go to a small reader that drops them), for stills. */
    suspend fun startHeadless() {
        val size = CameraSizes.pick(cm, id, ImageFormat.YUV_420_888, 640, 480) ?: throw CameraException("camera $id offers no small stream")
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, handler)
        sink = r
        startOn(r.surface, size)
    }

    private suspend fun startOn(surface: Surface, size: Size) {
        val still = CameraSizes.pick(cm, id, ImageFormat.JPEG, 1920, 1080)
        val r = still?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.JPEG, 2) }
        reader = r
        val dev = openCamera(context, cm, id, handler).also { device = it }
        val s = createSession(dev, listOfNotNull(surface, r?.surface), handler).also { session = it }
        val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }
        s.setRepeatingRequest(req.build(), null, handler)
        CameraEvents.log(context, id, "preview", "${size.width}x${size.height}, still ${still?.let { "${it.width}x${it.height}" } ?: "none"}")
    }

    /** Saves one JPEG to [file]. Returns null on success, else the reason. */
    suspend fun takeStill(file: File): String? {
        val dev = device ?: return "camera not open"
        val s = session ?: return "camera not open"
        val r = reader ?: return "this camera offers no JPEG stills"
        val outcome = withTimeoutOrNull(5_000) { captureStill(dev, s, r, file) } ?: return "no picture within 5 s"
        return outcome.takeIf { it != SAVED }
    }

    /** Returns [SAVED] or the reason it failed. */
    private suspend fun captureStill(dev: CameraDevice, s: CameraCaptureSession, r: ImageReader, file: File): String =
        suspendCancellableCoroutine { cont ->
            r.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage()
                val result = try {
                    if (img == null) {
                        "no image"
                    } else {
                        val buf = img.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        file.parentFile?.mkdirs()
                        file.writeBytes(bytes)
                        CameraEvents.log(context, id, "still", "${file.name} ${bytes.size} bytes")
                        SAVED
                    }
                } catch (e: Exception) {
                    "could not save: ${e.message}"
                } finally {
                    img?.close()
                }
                if (cont.isActive) cont.resume(result)
            }, handler)
            try {
                val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(r.surface)
                    set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
                    set(CaptureRequest.JPEG_QUALITY, 90.toByte())
                }
                s.capture(req.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                        CameraEvents.log(context, id, "still_failed", "reason ${failure.reason}")
                        if (cont.isActive) cont.resume("capture failed (reason ${failure.reason})")
                    }
                }, handler)
            } catch (e: Exception) {
                if (cont.isActive) cont.resume("capture failed: ${e.message}")
            }
        }

    private companion object {
        const val SAVED = "saved"
    }

    fun close() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        runCatching { previewSurface?.release() }
        runCatching { sink?.close() }
        session = null
        device = null
        reader = null
        thread.quitSafely()
        CameraEvents.log(context, id, "closed")
    }
}

/** Where a recording goes: a file in app storage, or a document picked on a USB drive. */
class RecordTarget(val label: String, val fd: FileDescriptor?, val file: File?, private val pfd: ParcelFileDescriptor? = null) {
    /** Bytes written so far. */
    fun size(): Long = when {
        file != null -> file.length()
        fd != null -> runCatching { android.system.Os.fstat(fd).st_size }.getOrDefault(0L)
        else -> 0L
    }

    fun close() {
        runCatching { pfd?.close() }
    }
}

/**
 * Records one camera to H.264 with MediaRecorder (no audio). Counts frames
 * the camera delivers and the ones it reports as failed. Used for the 10 s
 * test clip and by the stress test.
 */
class RecordingCamera(private val context: Context, val id: String, private val target: RecordTarget, private val maxW: Int, private val maxH: Int) {
    private val cm = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("kite-rec-$id").also { it.start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var recorder: MediaRecorder? = null

    @Volatile var frames = 0L
        private set
    @Volatile var failedFrames = 0L
        private set
    var size: Size? = null
        private set
    var fps = 30
        private set
    private var startNs = 0L
    private var recording = false

    /** Why the camera was taken away mid-recording, if it was. */
    @Volatile private var lost: String? = null

    private fun lostText(why: String): String {
        val hint = if (why == "disabled by policy") " (Android takes the camera away when the app leaves the screen or the screen locks)" else ""
        return "camera lost after ${elapsedSec().toInt()} s: $why$hint"
    }

    @Suppress("DEPRECATION")
    suspend fun start() {
        val s = CameraSizes.forRecorder(cm, id, maxW, maxH) ?: throw CameraException("camera $id offers no video size")
        size = s
        val ranges = cm.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val range: Range<Int>? = ranges.filter { it.upper <= 30 }.maxWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower }))
        fps = range?.upper ?: 30
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        recorder = rec
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        when {
            target.file != null -> rec.setOutputFile(target.file.absolutePath)
            target.fd != null -> rec.setOutputFile(target.fd)
            else -> throw CameraException("no place to write")
        }
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        rec.setVideoSize(s.width, s.height)
        rec.setVideoFrameRate(fps)
        rec.setVideoEncodingBitRate(if (s.width * s.height >= 1920 * 1080) 8_000_000 else 4_000_000)
        rec.prepare()
        val surface = rec.surface
        val dev = openCamera(context, cm, id, handler) { why -> lost = lostText(why) }.also { device = it }
        val ses = createSession(dev, listOf(surface), handler).also { session = it }
        val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(surface)
            if (range != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }
        ses.setRepeatingRequest(req.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                frames++
            }

            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                failedFrames++
            }
        }, handler)
        rec.start()
        recording = true
        startNs = System.nanoTime()
        CameraEvents.log(context, id, "recording", "${s.width}x${s.height} @$fps to ${target.label}")
    }

    fun elapsedSec(): Double = if (startNs == 0L) 0.0 else (System.nanoTime() - startNs) / 1e9

    fun bytesWritten(): Long = target.size()

    /** Stops and closes everything. Returns null if the file is good, else why not. */
    fun stop(): String? {
        var problem: String? = null
        runCatching { session?.stopRepeating() }
        if (recording) {
            try {
                recorder?.stop()
            } catch (e: Exception) {
                problem = "recorder stop failed (${e.javaClass.simpleName}): the file may be empty"
            }
            recording = false
        }
        runCatching { recorder?.release() }
        runCatching { session?.close() }
        runCatching { device?.close() }
        target.close()
        thread.quitSafely()
        val result = lost ?: problem
        CameraEvents.log(context, id, "stopped", "$frames frames, $failedFrames failed, ${bytesWritten()} bytes" + (result?.let { ", $it" } ?: ""))
        return result
    }
}
