package app.kite.probe.drive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.camera.CameraEvents
import app.kite.probe.camera.CameraSizes
import app.kite.probe.camera.createSession
import app.kite.probe.camera.openCamera
import app.kite.probe.core.CameraTurn
import app.kite.probe.log.AppLog
import app.kite.probe.log.LogErrors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one owner of the car camera (docs/DRIVE-PLAN.md section 3). The camera
 * draws into one texture; each frame is then copied to every surface that asked
 * for it: the recorder's encoder, a view on screen, or both. A view can come
 * and go without the recording stopping. The camera is open only while someone
 * is asking.
 */
object CameraHub {
    enum class State { OFF, OPENING, LIVE, WAITING }

    var state by mutableStateOf(State.OFF)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    /** Times the camera was taken away while it was wanted. */
    @Volatile var timesLost = 0
        private set

    /** One surface that gets the frames. */
    class Target internal constructor(
        internal val surface: Surface,
        internal val recording: Boolean,
        internal val gaps: FrameGaps?,
    ) {
        internal var egl: EGLSurface = EGL14.EGL_NO_SURFACE
        internal var width = 0
        internal var height = 0
        internal var failed = false
    }

    /** Which camera and at what size; [upright] is the size the copies have, [undo] a wrong turn to take back. */
    data class Choice(val id: String, val capture: Size, val upright: Size, val undo: Int = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + LogErrors)
    private val glThread by lazy { HandlerThread("kite-frames").also { it.start() } }
    private val gl by lazy { Handler(glThread.looper) }
    private val camThread by lazy { HandlerThread("kite-hub-camera").also { it.start() } }
    private val cam by lazy { Handler(camThread.looper) }

    private val lock = Any()
    private var wanted = 0
    private var held = 0
    private var job: Job? = null
    @Volatile private var lost: String? = null
    @Volatile private var open = false

    /** The camera Kite would use now, or null with no camera at all. */
    fun choose(context: Context): Choice? = runCatching {
        DriveSettings.load(context)
        val cm = context.getSystemService(CameraManager::class.java)
        val ids = cm.cameraIdList.toList()
        if (ids.isEmpty()) return null
        val id = DriveSettings.cameraId?.takeIf { it in ids }
            ?: "2".takeIf { it in ids }
            ?: ids.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: ids.first()
        val offered = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val size = offered.firstOrNull { it.width == 1280 && it.height == 720 }
            ?: CameraSizes.forTexture(cm, id, 1280, 960)
            ?: return null
        // A sensor mounted sideways (most phones) gives upright pictures with the sides swapped.
        val orientation = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val undo = CameraTurn.toUndo(orientation, naturalLandscape(context))
        val turned = orientation % 180 != 0 && undo == 0
        Choice(id, size, if (turned) Size(size.height, size.width) else size, undo)
    }.getOrNull()

    private fun naturalLandscape(context: Context): Boolean {
        val rotation = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        val turned = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val portraitNow = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return portraitNow == turned
    }

    /**
     * Starts sending frames to [surface]. [recording] marks the encoder: its frames
     * carry the camera's time, and [gaps] counts pauses in them.
     */
    fun attach(context: Context, surface: Surface, recording: Boolean, gaps: FrameGaps? = null): Target {
        val app = context.applicationContext
        val target = Target(surface, recording, gaps)
        gl.post { runCatching { Gl.add(target) }.onFailure { AppLog.i("hub", "Surface refused: ${it.message}") } }
        synchronized(lock) {
            wanted++
            if (job == null) job = scope.launch { run(app) }
        }
        return target
    }

    /** Stops sending to [target]; returns when its surface is free to be released. */
    fun detach(target: Target) {
        val done = CountDownLatch(1)
        gl.post {
            runCatching { Gl.remove(target) }
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        synchronized(lock) { wanted-- }
    }

    /** Lets a camera test use the cameras by itself: the hub closes, and opens again afterwards. */
    suspend fun <T> borrow(block: suspend () -> T): T {
        synchronized(lock) { held++ }
        try {
            var waited = 0
            while (open && waited < 50) {
                delay(100)
                waited++
            }
            return block()
        } finally {
            synchronized(lock) { held-- }
        }
    }

    private suspend fun run(context: Context) {
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var id = ""
        fun close() {
            if (device != null) AppLog.i("hub", "Closing camera $id")
            runCatching { session?.close() }
            runCatching { device?.close() }
            session = null
            device = null
            open = false
        }
        try {
            while (true) {
                synchronized(lock) {
                    if (wanted <= 0) {
                        job = null
                        return
                    }
                }
                if (held > 0) {
                    state = State.WAITING
                    delay(300)
                    continue
                }
                lost = null
                try {
                    state = State.OPENING
                    check(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { "The camera is not allowed yet." }
                    val choice = choose(context) ?: error("This device has no camera.")
                    id = choice.id
                    val input = onGl { Gl.input(choice) }
                    val cm = context.getSystemService(CameraManager::class.java)
                    open = true
                    AppLog.i("hub", "Opening camera $id, ${choice.capture}")
                    val dev = openCamera(context, cm, id, cam) { why -> lost = why }.also { device = it }
                    val s = createSession(dev, listOf(input), cam).also { session = it }
                    val request = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(input) }
                    s.setRepeatingRequest(request.build(), null, cam)
                    state = State.LIVE
                    problem = null
                    CameraEvents.log(context, id, "hub_live", "${choice.capture}" + if (choice.undo != 0) ", turned back ${choice.undo}°" else "")
                    while (lost == null && held == 0 && synchronized(lock) { wanted > 0 }) delay(200)
                } catch (e: Exception) {
                    problem = e.message ?: e.javaClass.simpleName
                    AppLog.i("hub", "Camera $id: $problem")
                }
                close()
                val why = lost
                if (why != null) {
                    timesLost++
                    problem = "The camera was taken ($why). Waiting to get it back."
                }
                if (synchronized(lock) { wanted > 0 } && held == 0) {
                    state = State.WAITING
                    onGl { Gl.breakGaps() }
                    delay(3_000)
                }
            }
        } finally {
            close()
            state = State.OFF
        }
    }

    private suspend fun <T> onGl(block: () -> T): T {
        val done = kotlinx.coroutines.CompletableDeferred<T>()
        gl.post { runCatching(block).fold(done::complete, done::completeExceptionally) }
        return done.await()
    }

    /** Everything on the frames thread: one EGL context, one camera texture, the list of targets. */
    private object Gl {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var config: EGLConfig? = null
        private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var aPos = 0
        private var aUv = 0
        private var uTex = 0
        private var texture = 0
        private var camera: SurfaceTexture? = null
        private var cameraSurface: Surface? = null
        private var upright = Size(1280, 720)
        private val targets = ArrayList<Target>()
        private val matrix = FloatArray(16)
        private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }
        /** Where the camera texture is read for each corner of [quad]. */
        private val corners: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(CameraTurn.corners(0)).position(0) }

        private const val RECORDABLE = 0x3142

        private fun setup() {
            if (display != EGL14.EGL_NO_DISPLAY) return
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(d, v, 0, v, 1)) { "eglInitialize failed" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            val wanted = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                RECORDABLE, 1,
                EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(d, wanted, 0, configs, 0, 1, n, 0) && n[0] > 0) { "no EGL config for recording" }
            config = configs[0]
            context = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL context" }
            idle = EGL14.eglCreatePbufferSurface(d, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            display = d
            check(EGL14.eglMakeCurrent(d, idle, idle, context)) { "eglMakeCurrent failed" }

            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
            GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
            GLES20.glLinkProgram(program)
            aPos = GLES20.glGetAttribLocation(program, "aPos")
            aUv = GLES20.glGetAttribLocation(program, "aUv")
            uTex = GLES20.glGetUniformLocation(program, "uMatrix")

            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            texture = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        private fun shader(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: ${GLES20.glGetShaderInfoLog(s)}" }
            return s
        }

        /** The surface the camera draws into, at the camera's size. */
        fun input(choice: Choice): Surface {
            setup()
            upright = choice.upright
            corners.position(0)
            corners.put(CameraTurn.corners(choice.undo)).position(0)
            var st = camera
            if (st == null) {
                st = SurfaceTexture(texture)
                st.setOnFrameAvailableListener({ frame(it) }, gl)
                camera = st
                cameraSurface = Surface(st)
            }
            st.setDefaultBufferSize(choice.capture.width, choice.capture.height)
            return cameraSurface!!
        }

        fun add(t: Target) {
            setup()
            t.egl = EGL14.eglCreateWindowSurface(display, config, t.surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(t.egl != EGL14.EGL_NO_SURFACE) { "no window surface (${EGL14.eglGetError()})" }
            val size = IntArray(1)
            EGL14.eglQuerySurface(display, t.egl, EGL14.EGL_WIDTH, size, 0)
            t.width = size[0]
            EGL14.eglQuerySurface(display, t.egl, EGL14.EGL_HEIGHT, size, 0)
            t.height = size[0]
            // A view that is slow to take frames must never hold the recording up.
            if (!t.recording && EGL14.eglMakeCurrent(display, t.egl, t.egl, context)) EGL14.eglSwapInterval(display, 0)
            targets += t
        }

        fun remove(t: Target) {
            targets.remove(t)
            if (t.egl != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, idle, idle, context)
                EGL14.eglDestroySurface(display, t.egl)
                t.egl = EGL14.EGL_NO_SURFACE
            }
        }

        fun breakGaps() = targets.forEach { it.gaps?.breakHere() }

        private fun frame(st: SurfaceTexture) {
            if (!EGL14.eglMakeCurrent(display, idle, idle, context)) return
            runCatching { st.updateTexImage() }.onFailure { return }
            st.getTransformMatrix(matrix)
            val time = st.timestamp.takeIf { it > 0 } ?: System.nanoTime()
            // The encoder first: it is what must not wait.
            for (pass in 0..1) {
                for (i in targets.indices) {
                    val t = targets[i]
                    if (t.recording != (pass == 0) || t.failed) continue
                    if (!EGL14.eglMakeCurrent(display, t.egl, t.egl, context)) continue
                    draw(t)
                    if (t.recording) EGLExt.eglPresentationTimeANDROID(display, t.egl, time)
                    if (EGL14.eglSwapBuffers(display, t.egl)) {
                        t.gaps?.add(time)
                    } else {
                        t.failed = true
                        AppLog.i("hub", "A surface stopped taking frames (${EGL14.eglGetError()})")
                    }
                }
            }
        }

        private fun draw(t: Target) {
            GLES20.glViewport(0, 0, t.width, t.height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniformMatrix4fv(uTex, 1, false, matrix, 0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, quad)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 8, corners)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        private const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            uniform mat4 uMatrix;
            varying vec2 vUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vUv = (uMatrix * vec4(aUv, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uFrame;
            varying vec2 vUv;
            void main() {
                gl_FragColor = texture2D(uFrame, vUv);
            }
        """
    }
}
