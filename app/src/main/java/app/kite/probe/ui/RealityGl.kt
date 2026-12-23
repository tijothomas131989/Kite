package app.kite.probe.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * The photoreal reality view (D88). A 360° quad video is played straight into a GPU texture and
 * turned, every frame, into a 3D world made of its own pixels:
 *
 * 1. Each screen pixel is a ray from a drone camera above and behind the car.
 * 2. The ray meets the bowl: flat ground near the car, then a wall further out ([QuadRig]).
 * 3. That point is looked up in the four fisheyes (the same sums as `QuadRig.project`); the
 *    camera that sees it most squarely and closest wins. Our own car body is masked out.
 * 4. Memory: the ground seen so far is laid into a mosaic, placed by the movement read from
 *    the video (D86), so the road under and behind the car stays filled in. The walls and sky
 *    seen so far are kept too, by direction, and fill what no camera sees now (D89).
 * 5. Colour: each camera's picture is brought to the same brightness and white balance before
 *    it is used, so night video and a dark camera match the others (D89).
 *
 * Nothing is uploaded or saved; it is all drawn on the device, live.
 */
object RealityGl {
    /** Set after a GL failure: the page shows the plain video instead. */
    var failed by mutableStateOf(false)
        private set

    /** Most of the screen's pixels drawn: 1, or less on CI emulators whose software GPU stalls (debug screenshots only). */
    @Volatile var maxQuality = 1f

    fun supported(context: Context): Boolean = !failed && WorldGl.supported(context)

    internal fun fail(why: String) {
        AppLog.i("reality", "GPU reality view off, showing the plain video: $why")
        Handler(Looper.getMainLooper()).post { failed = true }
    }
}

/** Where the car is now, from the footage track (metres, heading in degrees clockwise). */
class RealityPose {
    @Volatile var x = 0f
    @Volatile var y = 0f
    @Volatile var heading = 0f
    @Volatile var timeSec = 0f
    @Volatile var set = false
}

/** Plays the video and draws it as the drone view or as recorded; drag to fly round the car. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class RealityVideoView(
    context: Context,
    private val uri: Uri,
    private val pose: RealityPose,
    private val onPrepared: (Int) -> Unit,
    private val onError: (String) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    @Volatile var drone = true
        set(v) { field = v; thread?.requestRender() }
    @Volatile var orbitDeg = 0f
    @Volatile var zoom = DEFAULT_ZOOM
    @Volatile var carColor = 0xFF2A3A5C.toInt()
        set(v) { field = v; thread?.requestRender() }
    @Volatile private var mask: ByteArray? = null

    private var thread: RealityThread? = null
    private var player: MediaPlayer? = null
    private var lastPos = 0
    private val main = Handler(Looper.getMainLooper())

    init {
        surfaceTextureListener = this
        isOpaque = true
        contentDescription = "Reality view: the 360° video as a 3D world. Drag to look round the car."
        var lx = 0f; var ly = 0f
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> {
                    orbitDeg -= (e.x - lx) / width.coerceAtLeast(1) * 220f
                    zoom = (zoom + (e.y - ly) / height.coerceAtLeast(1) * 0.8f).coerceIn(0.3f, 0.86f)
                    lx = e.x; ly = e.y
                    thread?.requestRender()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            true
        }
    }

    fun setMask(m: ByteArray?) {
        mask = m
        thread?.mask = m
    }

    fun isPlaying(): Boolean = runCatching { player?.isPlaying }.getOrNull() ?: false
    fun position(): Int = runCatching { player?.currentPosition }.getOrNull() ?: lastPos
    fun play() { runCatching { player?.start() } }
    fun pause() { runCatching { player?.pause() } }

    fun seekTo(ms: Int, exact: Boolean = false) {
        lastPos = ms
        val mp = player ?: return
        runCatching { if (exact) mp.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) else mp.seekTo(ms) }
            .onFailure { runCatching { mp.seekTo(ms) } }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread = RealityThread(st, w, h, this, pose) { surface -> main.post { startPlayer(surface) } }
            .also { it.mask = mask; it.start() }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread?.resize(w, h)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        lastPos = position()
        runCatching { player?.release() }
        player = null
        thread?.finish()
        thread = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    private fun startPlayer(surface: Surface) {
        if (thread == null) return
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setSurface(surface)
            mp.setDataSource(context, uri)
            mp.isLooping = false
            mp.setOnPreparedListener {
                onPrepared(it.duration)
                runCatching { it.seekTo(lastPos.coerceAtLeast(1).toLong(), MediaPlayer.SEEK_CLOSEST) }
            }
            mp.setOnErrorListener { _, what, extra ->
                AppLog.i("reality", "Video player error $what/$extra")
                onError("This device cannot play this video ($what).")
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            AppLog.i("reality", "Video player failed: ${e.message}")
            onError("Kite could not open this video (${e.message ?: e.javaClass.simpleName}).")
        }
    }

    private fun scaled(px: Int) = (px * RENDER_SCALE).toInt().coerceAtLeast(16)

    companion object {
        /** Draw at a lower resolution; the view scales it up. Kind to budget GPUs. */
        const val RENDER_SCALE = 0.6f
        const val DEFAULT_ZOOM = 0.76f
    }
}

/** EGL thread: video texture in, drone view out. Draws when a video frame comes or the view moves. */
private class RealityThread(
    private val output: SurfaceTexture,
    private var width: Int,
    private var height: Int,
    private val view: RealityVideoView,
    private val pose: RealityPose,
    private val onVideoSurface: (Surface) -> Unit,
) : Thread("reality-gl") {
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var dirty = true
    private var resized = true
    private var exit = false
    private val frames = AtomicInteger(0)
    @Volatile var mask: ByteArray? = null
    private var maskUploaded: ByteArray? = null

    private var videoST: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private val texM = FloatArray(16)

    // GL objects.
    private var oes = 0
    private var frameTex = 0; private var frameFbo = 0
    private var maskTex = 0
    private val memTex = IntArray(2); private val memFbo = IntArray(2)
    private var cur = 0
    private var scratchTex = 0; private var scratchFbo = 0
    // Per-camera picture statistics (4×1) and the sky and wall memory, each in two that take turns.
    private val statTex = IntArray(2); private val statFbo = IntArray(2)
    private var curStat = 0
    private var statsReady = false
    private val envTex = IntArray(2); private val envFbo = IntArray(2)
    private var curEnv = 0
    private var skyTick = 0
    private var vbo = 0; private var vao = 0
    private lateinit var copyProg: Prog
    private lateinit var droneProg: Prog
    private lateinit var memProg: Prog
    private lateinit var rawProg: Prog
    private lateinit var statProg: Prog
    private lateinit var envProg: Prog

    // Memory mosaic: texel (i, j) is world (x0 + (i + 0.5) * RES, y0 + (j + 0.5) * RES).
    private var memX0 = 0f; private var memY0 = 0f
    private var memReady = false
    private var lastPoseTime = -1f

    // Rig uniforms, packed once.
    private val camA = FloatArray(16); private val camB = FloatArray(16)
    private val camD = FloatArray(12); private val camR = FloatArray(12); private val camU = FloatArray(12)

    init {
        QuadRig.CAMS.forEachIndexed { i, c ->
            camA[i * 4] = c.offX; camA[i * 4 + 1] = c.offY; camA[i * 4 + 2] = c.cx; camA[i * 4 + 3] = c.cy
            camB[i * 4] = c.f; camB[i * 4 + 1] = c.px; camB[i * 4 + 2] = c.py; camB[i * 4 + 3] = c.pz
            for (k in 0..2) { camD[i * 3 + k] = c.d[k]; camR[i * 3 + k] = c.r[k]; camU[i * 3 + k] = c.u[k] }
        }
    }

    fun requestRender() = lock.withLock { dirty = true; wake.signalAll() }
    fun resize(w: Int, h: Int) = lock.withLock { width = w; height = h; resized = true; dirty = true; wake.signalAll() }

    fun finish() {
        lock.withLock { exit = true; wake.signalAll() }
        try { join(2000) } catch (_: InterruptedException) { }
    }

    override fun run() {
        var display = EGL14.EGL_NO_DISPLAY
        var context = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize failed" }
            val config = chooseConfig(display)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3 context" }
            surface = EGL14.eglCreateWindowSurface(display, config, output, intArrayOf(EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE) { "no window surface" }
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed" }
            setup()
            val st = SurfaceTexture(oes)
            st.setOnFrameAvailableListener { frames.incrementAndGet(); requestRender() }
            videoST = st
            val s = Surface(st)
            videoSurface = s
            onVideoSurface(s)
            AppLog.i("reality", "GPU reality view ready: ${GLES30.glGetString(GLES30.GL_RENDERER)}")
            // Start a little low; it climbs to full when the GPU keeps up.
            var quality = minOf(0.7f, RealityGl.maxQuality)
            var applied = -1f
            var cost = 0f
            while (true) {
                var w = 0; var h = 0
                var sized = false
                lock.withLock {
                    while (!exit && !dirty) wake.await()
                    if (exit) return
                    dirty = false
                    sized = resized
                    resized = false
                    w = width; h = height
                }
                // Slow GPU: draw fewer pixels (down to 40 %), and come back up when there is room.
                if (cost > SLOW_MS && quality > MIN_QUALITY) quality = (quality * 0.85f).coerceAtLeast(MIN_QUALITY)
                else if (cost in 0.1f..FAST_MS && quality < RealityGl.maxQuality) quality = (quality * 1.05f).coerceAtMost(RealityGl.maxQuality)
                val qw = (w * quality).toInt().coerceAtLeast(16); val qh = (h * quality).toInt().coerceAtLeast(16)
                if (sized || kotlin.math.abs(quality - applied) > 0.04f) {
                    output.setDefaultBufferSize(qw, qh)
                    if (applied > 0f && kotlin.math.abs(quality - applied) > 0.04f) AppLog.i("reality", "Drawing at ${(quality * 100).toInt()} % (frame ${cost.toInt()} ms)")
                    applied = quality
                }
                val t0 = System.nanoTime()
                draw(qw, qh)
                // Wait for the GPU, so the time is real and work never piles up behind the screen.
                GLES30.glFinish()
                if (!EGL14.eglSwapBuffers(display, surface)) {
                    val e = EGL14.eglGetError()
                    if (e == EGL14.EGL_CONTEXT_LOST || e == EGL14.EGL_BAD_SURFACE || e == EGL14.EGL_BAD_NATIVE_WINDOW) return
                }
                val ms = (System.nanoTime() - t0) / 1e6f
                cost = if (cost <= 0f) ms else cost * 0.8f + ms * 0.2f
                // Leave the GPU and CPU some breathing room, so the rest of the device stays responsive.
                if (ms > FAST_MS) Thread.sleep((ms * 0.5f).toLong().coerceAtMost(120L))
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            RealityGl.fail("${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { videoSurface?.release() }
            runCatching { videoST?.release() }
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
        }
    }

    private fun setup() {
        oes = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        frameTex = colorTex(FRAME_W, FRAME_H); frameFbo = fbo(frameTex)
        for (i in 0..1) { memTex[i] = colorTex(MEM, MEM); memFbo[i] = fbo(memTex[i]) }
        scratchTex = colorTex(SCRATCH, SCRATCH); scratchFbo = fbo(scratchTex)
        for (i in 0..1) {
            statTex[i] = colorTex(4, 2, GLES30.GL_NEAREST); statFbo[i] = fbo(statTex[i])
            envTex[i] = colorTex(ENV_W, ENV_H); envFbo[i] = fbo(envTex[i])
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, envTex[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        }
        clearMem()

        maskTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        texParams(GLES30.GL_NEAREST)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, 1, 1, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(1))

        // One triangle that covers the screen.
        vao = gen { GLES30.glGenVertexArrays(1, it, 0) }
        GLES30.glBindVertexArray(vao)
        vbo = gen { GLES30.glGenBuffers(1, it, 0) }
        val tri = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
        val fb = ByteBuffer.allocateDirect(tri.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(tri).also { it.position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, tri.size * 4, fb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)

        copyProg = Prog(VS100, COPY_FS, es3 = false)
        rawProg = Prog(VS300, RAW_FS)
        droneProg = Prog(VS300, COMMON + DRONE_FS)
        memProg = Prog(VS300, COMMON + MEM_FS)
        statProg = Prog(VS300, COMMON + STAT_FS)
        envProg = Prog(VS300, COMMON + ENV_FS)
    }

    private fun draw(w: Int, h: Int) {
        // New video frame in: copy it into a plain 1280×720 texture (works on every GPU).
        var fresh = false
        if (frames.getAndSet(0) > 0) {
            videoST?.updateTexImage()
            videoST?.getTransformMatrix(texM)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameFbo)
            GLES30.glViewport(0, 0, FRAME_W, FRAME_H)
            copyProg.use()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            copyProg.int("uVideo", 0)
            copyProg.mat("uTex", texM)
            tri()
            fresh = true
        }
        val m = mask
        if (m != null && m !== maskUploaded && m.size == MASK_W * MASK_H) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            val buf = ByteBuffer.allocateDirect(m.size).put(m).also { it.position(0) }
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, MASK_W, MASK_H, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
            maskUploaded = m
        }

        val px = pose.x; val py = pose.y; val ph = pose.heading; val pt = pose.timeSec
        if (view.drone && fresh) {
            val jump = !memReady || jumped(pt)
            stats(if (jump || !statsReady) 1f else 0.12f)
            if (pose.set) {
                remember(px, py, ph, pt)
                // The sky and walls change slowly: every third frame is enough (kind to budget GPUs).
                if (jump || ++skyTick % 3 == 0) rememberSky(ph, jump)
            }
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClearColor(0.05f, 0.06f, 0.08f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (!view.drone) {
            raw(0, 0, w, h)
            return
        }
        drone(w, h, px, py, ph)
        // The cameras as recorded, small, bottom left.
        val pw = (w * 0.26f).toInt(); val phh = pw * 9 / 16
        val pad = (w * 0.012f).toInt()
        raw(pad, pad, pw, phh)
    }

    /** True when the video jumped (a seek), so the memories start again. */
    private fun jumped(now: Float) = now < lastPoseTime - 0.25f || now > lastPoseTime + 1.5f

    /** Each camera's typical colour, smoothed over a few frames, for [COMMON]'s grade(). */
    private fun stats(rate: Float) {
        val next = 1 - curStat
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, statFbo[next])
        GLES30.glViewport(0, 0, 4, 2)
        statProg.use()
        rig(statProg, grade = false)
        bind2d(5, statTex[curStat]); statProg.int("uStatPrev", 5)
        statProg.float("uStatRate", rate)
        tri()
        curStat = next
        statsReady = true
    }

    /** Lays the walls and sky the cameras see now into the memory by world direction. */
    private fun rememberSky(ph: Float, reset: Boolean) {
        val next = 1 - curEnv
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, envFbo[next])
        GLES30.glViewport(0, 0, ENV_W, ENV_H)
        envProg.use()
        rig(envProg)
        val hr = Math.toRadians(ph.toDouble())
        envProg.vec4("uPose", 0f, 0f, cos(hr).toFloat(), sin(hr).toFloat())
        bind2d(5, envTex[curEnv]); envProg.int("uEnvPrev", 5)
        envProg.float("uEnvReset", if (reset) 1f else 0f)
        tri()
        curEnv = next
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun raw(x: Int, y: Int, w: Int, h: Int) {
        // Keep 16:9.
        var vw = w; var vh = w * 9 / 16
        if (vh > h) { vh = h; vw = h * 16 / 9 }
        GLES30.glViewport(x + (w - vw) / 2, y + (h - vh) / 2, vw, vh)
        rawProg.use()
        bind2d(0, frameTex); rawProg.int("uFrame", 0)
        tri()
    }

    private fun rig(p: Prog, grade: Boolean = true) {
        GLES30.glUniform4fv(p.loc("uCamA"), 4, camA, 0)
        GLES30.glUniform4fv(p.loc("uCamB"), 4, camB, 0)
        GLES30.glUniform3fv(p.loc("uCamD"), 4, camD, 0)
        GLES30.glUniform3fv(p.loc("uCamR"), 4, camR, 0)
        GLES30.glUniform3fv(p.loc("uCamU"), 4, camU, 0)
        p.float("uHasMask", if (maskUploaded != null) 1f else 0f)
        bind2d(0, frameTex); p.int("uFrame", 0)
        bind2d(1, maskTex); p.int("uMask", 1)
        bind2d(3, statTex[curStat]); p.int("uStats", 3)
        p.float("uGrade", if (grade && statsReady) 1f else 0f)
        bind2d(4, envTex[curEnv]); p.int("uEnv", 4)
    }

    private fun drone(w: Int, h: Int, px: Float, py: Float, ph: Float) {
        val k = view.zoom
        val a = Math.toRadians(view.orbitDeg.toDouble())
        val sa = sin(a).toFloat(); val ca = cos(a).toFloat()
        val ex = -sa * QuadRig.WALL_A * k; val ey = -ca * QuadRig.WALL_B * k; val ez = 1.6f + 6.4f * k
        val tx = sa * 2.8f; val ty = ca * 2.8f; val tz = 0f
        var fx = tx - ex; var fy = ty - ey; var fz = tz - ez
        val fl = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz); fx /= fl; fy /= fl; fz /= fl
        // right = fw × z, up = right × fw
        var rx = fy; var ry = -fx; val rl = kotlin.math.sqrt(rx * rx + ry * ry); rx /= rl; ry /= rl
        val ux = ry * fz; val uy = -rx * fz; val uz = rx * fy - ry * fx
        val halfX = tan(Math.toRadians(34.0)).toFloat()
        val halfY = halfX * h / w.coerceAtLeast(1)

        droneProg.use()
        rig(droneProg)
        droneProg.vec3("uEye", ex, ey, ez)
        droneProg.vec3("uFw", fx, fy, fz)
        droneProg.vec3("uRt", rx, ry, 0f)
        droneProg.vec3("uUp", ux, uy, uz)
        droneProg.vec2("uHalf", halfX, halfY)
        val c = view.carColor
        droneProg.vec3("uCarColor", ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)
        val hr = Math.toRadians(ph.toDouble())
        droneProg.vec4("uPose", px, py, cos(hr).toFloat(), sin(hr).toFloat())
        droneProg.vec4("uMemRect", memX0, memY0, MEM * RES, if (memReady) 1f else 0f)
        bind2d(2, memTex[cur]); droneProg.int("uMemory", 2)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        tri()
    }

    /** Lays the ground the cameras see now into the memory mosaic. */
    private fun remember(px: Float, py: Float, ph: Float, t: Float) {
        // Jumped in the video: start the memory again.
        if (!memReady || jumped(t)) {
            clearMem()
            memX0 = snap(px - MEM * RES / 2); memY0 = snap(py - MEM * RES / 2)
            memReady = true
        }
        lastPoseTime = t
        // Near the edge: move the mosaic so the car is in the middle again.
        val edge = MEM * RES * 0.25f
        if (px - memX0 < edge || memX0 + MEM * RES - px < edge || py - memY0 < edge || memY0 + MEM * RES - py < edge) recentre(px, py)

        val half = SCRATCH / 2
        val si = floor((px - memX0) / RES).toInt() - half
        val sj = floor((py - memY0) / RES).toInt() - half
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, scratchFbo)
        GLES30.glViewport(0, 0, SCRATCH, SCRATCH)
        memProg.use()
        rig(memProg)
        val hr = Math.toRadians(ph.toDouble())
        memProg.vec4("uPose", px, py, cos(hr).toFloat(), sin(hr).toFloat())
        memProg.vec4("uMemRect", memX0, memY0, MEM * RES, 1f)
        memProg.vec4("uRegion", si.toFloat(), sj.toFloat(), SCRATCH.toFloat(), MEM.toFloat())
        bind2d(2, memTex[cur]); memProg.int("uMemory", 2)
        tri()
        // Copy the updated square back into the mosaic.
        val x0 = si.coerceAtLeast(0); val y0 = sj.coerceAtLeast(0)
        val x1 = (si + SCRATCH).coerceAtMost(MEM); val y1 = (sj + SCRATCH).coerceAtMost(MEM)
        if (x1 > x0 && y1 > y0) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, scratchFbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, memFbo[cur])
            GLES30.glBlitFramebuffer(x0 - si, y0 - sj, x1 - si, y1 - sj, x0, y0, x1, y1, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun recentre(px: Float, py: Float) {
        val nx = snap(px - MEM * RES / 2); val ny = snap(py - MEM * RES / 2)
        val di = Math.round((nx - memX0) / RES); val dj = Math.round((ny - memY0) / RES)
        val next = 1 - cur
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, memFbo[next])
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // Old texel i lands at i - di.
        val sx0 = di.coerceAtLeast(0); val sy0 = dj.coerceAtLeast(0)
        val sx1 = (MEM + di).coerceAtMost(MEM); val sy1 = (MEM + dj).coerceAtMost(MEM)
        if (sx1 > sx0 && sy1 > sy0) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, memFbo[cur])
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, memFbo[next])
            GLES30.glBlitFramebuffer(sx0, sy0, sx1, sy1, sx0 - di, sy0 - dj, sx1 - di, sy1 - dj, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        }
        cur = next
        memX0 = nx; memY0 = ny
    }

    private fun clearMem() {
        for (f in memFbo + envFbo) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        memReady = false
    }

    private fun snap(v: Float) = floor(v / RES) * RES

    private fun tri() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun bind2d(unit: Int, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
    }

    private fun colorTex(w: Int, h: Int, filter: Int = GLES30.GL_LINEAR): Int {
        val t = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        texParams(filter)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        return t
    }

    private fun fbo(tex: Int): Int {
        val f = gen { GLES30.glGenFramebuffers(1, it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        val s = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(s == GLES30.GL_FRAMEBUFFER_COMPLETE) { "framebuffer incomplete: 0x${Integer.toHexString(s)}" }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return f
    }

    private fun texParams(filter: Int) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private inline fun gen(make: (IntArray) -> Unit): Int {
        val a = IntArray(1)
        make(a)
        check(a[0] != 0) { "could not create a GL object" }
        return a[0]
    }

    private fun chooseConfig(display: EGLDisplay): EGLConfig {
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0 && configs[0] != null) { "no EGL config for OpenGL ES 3" }
        return configs[0]!!
    }

    /** A linked program; uniform locations looked up once each. */
    private class Prog(vs: String, fs: String, es3: Boolean = true) {
        val id: Int
        private val locs = HashMap<String, Int>()

        init {
            val v = compile(GLES30.GL_VERTEX_SHADER, (if (es3) H300 else "") + vs)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, (if (es3) H300 else "") + fs)
            id = GLES30.glCreateProgram()
            GLES30.glAttachShader(id, v)
            GLES30.glAttachShader(id, f)
            GLES30.glBindAttribLocation(id, 0, "aPos")
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(id) }
            GLES30.glDeleteShader(v)
            GLES30.glDeleteShader(f)
        }

        fun use() = GLES30.glUseProgram(id)
        fun loc(name: String): Int = locs[name] ?: GLES30.glGetUniformLocation(id, name).also { locs[name] = it }
        fun mat(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(loc(name), 1, false, m, 0)
        fun vec2(name: String, x: Float, y: Float) = GLES30.glUniform2f(loc(name), x, y)
        fun vec3(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(loc(name), x, y, z)
        fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(loc(name), x, y, z, w)
        fun float(name: String, x: Float) = GLES30.glUniform1f(loc(name), x)
        fun int(name: String, x: Int) = GLES30.glUniform1i(loc(name), x)

        private fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "compile: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
    }

    companion object {
        const val FRAME_W = 1280
        const val FRAME_H = 720
        /** Frame cost (ms) above which fewer pixels are drawn, and below which more again. */
        const val SLOW_MS = 40f
        const val FAST_MS = 20f
        const val MIN_QUALITY = 0.4f
        const val MASK_W = 640
        const val MASK_H = 360
        /** Memory mosaic: 1024 texels of 5 cm = 51 m square around the car. */
        const val MEM = 1024
        const val RES = 0.05f
        /** The square updated each frame: 256 texels = 12.8 m. */
        const val SCRATCH = 256
        /** Sky and wall memory: world direction, 256 round × 128 from just below level to straight up. */
        const val ENV_W = 256
        const val ENV_H = 128

        const val H300 = "#version 300 es\nprecision highp float;\nprecision highp int;\n"

        const val VS100 = """
attribute vec2 aPos;
varying vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        const val VS300 = """
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        // The video frame into a plain texture. GLSL ES 1.00, for the widest support of video textures.
        const val COPY_FS = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uVideo;
uniform mat4 uTex;
varying vec2 vUv;
void main() { gl_FragColor = texture2D(uVideo, (uTex * vec4(vUv, 0.0, 1.0)).xy); }
"""
        const val RAW_FS = """
uniform sampler2D uFrame;
in vec2 vUv;
out vec4 o;
void main() { o = vec4(texture(uFrame, vUv).rgb, 1.0); }
"""
        // Lens model, our car's body and the camera blend; the same sums as QuadRig.
        val COMMON = """
uniform sampler2D uFrame;
uniform sampler2D uMask;
uniform sampler2D uMemory;
uniform float uHasMask;
uniform vec4 uCamA[4];
uniform vec4 uCamB[4];
uniform vec3 uCamD[4];
uniform vec3 uCamR[4];
uniform vec3 uCamU[4];
uniform vec4 uPose;
uniform vec4 uMemRect;
uniform sampler2D uStats;
uniform sampler2D uEnv;
uniform float uGrade;
in vec2 vUv;
out vec4 o;
const float A = ${QuadRig.WALL_A};
const float B = ${QuadRig.WALL_B};
const float C = ${QuadRig.DOME_C};
const vec3 EYE0 = vec3(0.0, 0.0, ${QuadRig.EYE_Z});
const float EL0 = -0.30;
const float EL1 = 1.5708;
const float TAU = 6.2831853;
const vec3 LUM = vec3(0.299, 0.587, 0.114);
const vec3 BODY_LO = vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, ${QuadRig.BODY_Z0});
const vec3 BODY_HI = vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, ${QuadRig.BODY_Z1});

bool blocked(vec3 c, vec3 p) {
    vec3 dv = p - c;
    dv += vec3(1e-5) * (step(0.0, dv) * 2.0 - 1.0);
    vec3 t1 = (BODY_LO - c) / dv;
    vec3 t2 = (BODY_HI - c) / dv;
    vec3 tn = min(t1, t2);
    vec3 tf = max(t1, t2);
    float a = max(max(tn.x, tn.y), max(tn.z, 0.0));
    float b = min(min(tf.x, tf.y), min(tf.z, 1.0));
    return a < b - 1e-4;
}

// Camera i's picture brought to one brightness and white balance (D89): its typical colour
// (stats pass, row 0) is pulled to a common grey (gain in row 1), dark pictures lifted, highlights rolled off.
vec3 grade(int i, vec3 c) {
    if (uGrade < 0.5) return c;
    vec4 k = texelFetch(uStats, ivec2(i, 1), 0);  // rgb: gain / 5, a: darkness
    vec3 x = c * k.rgb * 5.0;
    if (k.a > 0.01) x = pow(x, vec3(1.0 - 0.25 * k.a));
    vec3 t = max(x - 0.55, 0.0) / 0.45;
    return mix(x, 0.55 + 0.45 * t / (1.0 + t), step(0.55, x));
}

// Far hit of the ray o + t d (o inside) with the dome, half an ellipsoid A × B × C.
float dome(vec3 o, vec3 d) {
    vec3 s = vec3(1.0 / A, 1.0 / B, 1.0 / C);
    vec3 os = o * s;
    vec3 ds = d * s;
    float qa = dot(ds, ds);
    float qb = 2.0 * dot(os, ds);
    float qc = dot(os, os) - 1.0;
    return (-qb + sqrt(max(qb * qb - 4.0 * qa * qc, 0.0))) / (2.0 * qa);
}

// Where the dome point p (car frame) is in the sky and wall memory: world direction from EYE0.
vec2 envUv(vec3 p) {
    vec3 v = p - EYE0;
    float az = atan(v.x, v.y) + atan(uPose.w, uPose.z);
    float el = atan(v.z, length(v.xy));
    return vec2(az / TAU, (el - EL0) / (EL1 - EL0));
}

// Colour (rgb) and weight (a) of the car-frame point p as camera i sees it; conf = how well.
vec4 cam(int i, vec3 p, inout float conf) {
    vec3 pos = uCamB[i].yzw;
    vec3 v = p - pos;
    float len = length(v);
    vec3 n = v / max(len, 1e-4);
    float zz = dot(n, uCamD[i]);
    float a = dot(n, uCamR[i]);
    float b = dot(n, uCamU[i]);
    float th = atan(length(vec2(a, b)), zz);
    if (th > ${QuadRig.MAX_THETA}) return vec4(0.0);
    vec2 dir = normalize(vec2(a, b) + vec2(1e-7, 0.0));
    vec2 q = uCamA[i].zw + uCamB[i].x * th * vec2(dir.x, -dir.y);
    float rq = length(q - uCamA[i].zw);
    if (rq > ${QuadRig.MAX_RADIUS}) return vec4(0.0);
    if (q.x < 1.0 || q.x > ${QuadRig.QUARTER_W - 2f} || q.y < 1.0 || q.y > ${QuadRig.QUARTER_H - 2f}) return vec4(0.0);
    // Fade out before the lens's dark rim and the quarter's edges, so no seam shows on the road.
    float edge = (1.0 - smoothstep(${QuadRig.MAX_RADIUS - 45f}, ${QuadRig.MAX_RADIUS}, rq))
        * smoothstep(0.0, 14.0, min(q.x, ${QuadRig.QUARTER_W} - q.x)) * smoothstep(0.0, 14.0, min(q.y, ${QuadRig.QUARTER_H} - q.y));
    vec2 uv = (q + uCamA[i].xy) / vec2(${QuadRig.FRAME_W}, ${QuadRig.FRAME_H});
    if (uHasMask > 0.5 && texture(uMask, uv).r > 0.5) return vec4(0.0);
    if (blocked(pos, p)) return vec4(0.0);
    float c = cos(min(th, 1.553));
    float w = edge * c * c / ((0.5 + len) * (0.5 + len));
    if (w < 1e-6) return vec4(0.0);
    conf = max(conf, edge * (1.0 - smoothstep(1.20, 1.55, th)));
    return vec4(grade(i, texture(uFrame, vec2(uv.x, 1.0 - uv.y)).rgb) * w, w);
}

// The cameras' colour at p; a = confidence 0..1 (0: no camera sees it now).
vec4 live(vec3 p) {
    float conf = 0.0;
    vec4 s = cam(0, p, conf) + cam(1, p, conf) + cam(2, p, conf) + cam(3, p, conf);
    return s.a > 1e-6 && conf > 0.0 ? vec4(s.rgb / s.a, conf) : vec4(0.0);
}

vec2 toWorld(vec2 p) {
    return uPose.xy + vec2(p.x * uPose.z + p.y * uPose.w, -p.x * uPose.w + p.y * uPose.z);
}
vec2 toCar(vec2 w) {
    vec2 d = w - uPose.xy;
    return vec2(d.x * uPose.z - d.y * uPose.w, d.x * uPose.w + d.y * uPose.z);
}
vec4 memory(vec2 carXY) {
    if (uMemRect.w < 0.5) return vec4(0.0);
    vec2 t = (toWorld(carXY) - uMemRect.xy) / uMemRect.z;
    if (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) return vec4(0.0);
    return texture(uMemory, t);
}
"""
        // Memory pass: one texel of the square around the car.
        const val MEM_FS = """
uniform vec4 uRegion;  // first texel i, j; square size; mosaic size
void main() {
    vec2 texel = uRegion.xy + vUv * uRegion.z;
    vec2 t = texel / uRegion.w;
    vec4 prev = (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) ? vec4(0.0) : texture(uMemory, t);
    vec2 w = uMemRect.xy + texel * (uMemRect.z / uRegion.w);
    vec2 p = toCar(w);
    float r = length(vec2(p.x, p.y * 0.7));
    float k = clamp(1.0 - (r - 1.2) / 3.3, 0.0, 1.0);
    k *= k;
    bool under = abs(p.x) < 0.9 && abs(p.y) < 2.0;
    vec4 c = (k > 0.02 && !under) ? live(vec3(p, 0.0)) : vec4(0.0);
    if (c.a < 0.15) { o = prev; return; }
    float a = prev.a > 0.0 ? clamp(k * 0.5 * c.a, 0.0, 1.0) : 1.0;
    o = vec4(mix(prev.rgb, c.rgb, a), 1.0);
}
"""
        // Stats pass: texel i = camera i's typical colour (mean of the square root), smoothed in time.
        val STAT_FS = """
uniform sampler2D uStatPrev;
uniform float uStatRate;
void main() {
    int i = int(gl_FragCoord.x);
    vec2 cc = uCamA[i].zw;
    vec3 s = vec3(0.0);
    float n = 0.0;
    for (int y = 0; y < 14; y++) {
        for (int x = 0; x < 14; x++) {
            vec2 q = cc + (vec2(float(x), float(y)) / 13.0 * 2.0 - 1.0) * 260.0;
            // The ground half of the lens only: the road sets the exposure, not a dark sky or trees.
            if (q.y < cc.y || length(q - cc) > 265.0 || q.x < 2.0 || q.y < 2.0 || q.x > ${QuadRig.QUARTER_W - 2f} || q.y > ${QuadRig.QUARTER_H - 2f}) continue;
            vec2 uv = (q + uCamA[i].xy) / vec2(${QuadRig.FRAME_W}, ${QuadRig.FRAME_H});
            if (uHasMask > 0.5 && texture(uMask, uv).r > 0.5) continue;
            s += sqrt(texture(uFrame, vec2(uv.x, 1.0 - uv.y)).rgb);
            n += 1.0;
        }
    }
    vec3 m = n > 0.0 ? s / n : vec3(0.65);
    vec3 mean = mix(texelFetch(uStatPrev, ivec2(i, 0), 0).rgb, m, uStatRate);
    if (gl_FragCoord.y < 1.0) { o = vec4(mean, 1.0); return; }
    // Row 1: the correction itself, worked out once here instead of per pixel.
    vec3 t = mean * mean;
    float ml = dot(t, LUM);
    // Never darken (daylight stays as recorded); lift a dark picture up to 2.2×, then its shadows.
    float g = clamp(0.40 / max(ml, 0.02), 1.0, 2.2);
    float dark = clamp((0.30 - ml) / 0.20, 0.0, 1.0);
    // White balance only as the picture gets dark (street lights are orange); daylight keeps its colour.
    vec3 wb = mix(vec3(1.0), clamp(vec3(ml) / max(t, vec3(0.02)), 0.85, 1.18), dark);
    o = vec4(min(wb * g / 5.0, vec3(1.0)), dark);
}
"""
        // Sky and wall memory: texel = a world direction from EYE0 to the dome; kept where seen well.
        val ENV_FS = """
uniform sampler2D uEnvPrev;
uniform float uEnvReset;
void main() {
    vec4 prev = uEnvReset > 0.5 ? vec4(0.0) : texelFetch(uEnvPrev, ivec2(gl_FragCoord.xy), 0);
    float az = vUv.x * TAU - atan(uPose.w, uPose.z);
    float el = EL0 + vUv.y * (EL1 - EL0);
    vec3 dir = vec3(sin(az) * cos(el), cos(az) * cos(el), sin(el));
    vec3 p = EYE0 + dome(EYE0, dir) * dir;
    if (p.z < 0.0) { o = prev; return; }
    vec4 c = live(p);
    if (c.a < 0.3) {
        // Never seen this high: grow up from the texel below, a little fainter each row (colour is
        // premultiplied by cover), so tree tops and the real sky stretch up and fade into plain sky.
        ivec2 at = ivec2(gl_FragCoord.xy);
        vec4 below = vec4(0.0);
        if (uEnvReset < 0.5 && at.y > 0) {
            // Softened sideways as it grows, so no hard stripes; round the circle at the edges.
            int w = ${ENV_W};
            vec4 l = texelFetch(uEnvPrev, ivec2((at.x + w - 1) % w, at.y - 1), 0);
            vec4 m = texelFetch(uEnvPrev, ivec2(at.x, at.y - 1), 0);
            vec4 r = texelFetch(uEnvPrev, ivec2((at.x + 1) % w, at.y - 1), 0);
            below = (l + 2.0 * m + r) * (0.25 * 0.94);
        }
        o = (prev.a > 0.98 || prev.a >= below.a) ? prev : below;
        return;
    }
    float k = prev.a < 0.98 ? 1.0 : 0.35 * c.a;
    o = vec4(mix(prev.rgb, c.rgb, k), 1.0);
}
"""
        // Drone pass: ray from the drone camera into the bowl, painted from the cameras and memory.
        val DRONE_FS = """
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
uniform vec3 uCarColor;
const vec3 SUN = vec3(0.42, -0.30, 0.86);

// Ray against a box: distance (or -1) and the face normal.
float box(vec3 o, vec3 d, vec3 lo, vec3 hi, out vec3 nrm) {
    vec3 inv = 1.0 / (d + vec3(1e-6));
    vec3 t1 = (lo - o) * inv;
    vec3 t2 = (hi - o) * inv;
    vec3 tn = min(t1, t2);
    vec3 tf = max(t1, t2);
    float a = max(max(tn.x, tn.y), tn.z);
    float b = min(min(tf.x, tf.y), tf.z);
    if (a > b || a < 0.0) return -1.0;
    nrm = a == tn.x ? vec3(-sign(d.x), 0.0, 0.0) : (a == tn.y ? vec3(0.0, -sign(d.y), 0.0) : vec3(0.0, 0.0, -sign(d.z)));
    return a;
}

vec3 sky(vec3 d) { return vec3(0.66, 0.73, 0.80) - vec3(0.20, 0.17, 0.12) * clamp(d.z, 0.0, 1.0); }

void main() {
    vec2 ndc = vUv * 2.0 - 1.0;
    vec3 d = normalize(uFw + ndc.x * uHalf.x * uRt + ndc.y * uHalf.y * uUp);
    vec3 e = uEye;
    // Ground inside the ellipse, else the dome: a wall that closes over the top (the eye is inside).
    float tg = d.z < -1e-4 ? -e.z / d.z : 1e9;
    vec3 pg = e + tg * d;
    bool ground = tg < 1e8 && (pg.x * pg.x / (A * A) + pg.y * pg.y / (B * B)) <= 1.0;
    vec3 p = ground ? pg : e + dome(e, d) * d;
    vec4 c = live(p);
    vec3 col;
    if (ground) {
        vec4 m = memory(p.xy);
        // Smooth filtering mixes filled cells with empty (black) ones at the memory's edge:
        // divide by the cover, and fade the memory in with it, so no dark seam shows.
        float cover = clamp(m.a, 0.0, 1.0);
        if (cover > 0.004) m.rgb /= cover;
        float have = smoothstep(0.2, 0.9, cover);
        float rg = length(vec2(p.x, p.y * 0.6));
        // Far ground is sharper from memory (seen close up a moment ago); where no camera sees
        // well now (blind spots, our car's shadow), memory fills in.
        float a = max(clamp((rg - 2.2) / 2.0, 0.0, 1.0), 1.0 - c.a) * have;
        vec3 base = c.a > 0.0 ? c.rgb : vec3(0.24, 0.24, 0.25);
        col = mix(base, m.rgb, a);
        vec2 q = max(abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0);
        col *= mix(0.45, 1.0, smoothstep(0.0, 0.7, length(q)));
    } else {
        // Walls and sky: the cameras where they see well, else what they saw before in that
        // direction, else a plain sky.
        vec4 en = texture(uEnv, envUv(p));
        float cover = clamp(en.a, 0.0, 1.0);
        if (cover > 0.004) en.rgb /= cover;
        vec3 back = mix(sky(d), en.rgb, smoothstep(0.1, 0.8, cover));
        col = mix(back, c.rgb, smoothstep(0.0, 0.45, c.a));
    }
    // Our car: body, glasshouse and wheels, lit by the sun, with the sky in the paint.
    vec3 n1; vec3 n2; vec3 nw;
    float tb = box(e, d, vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, 0.22), vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, 0.92), n1);
    float tc = box(e, d, vec3(-0.70, -1.05, 0.92), vec3(0.70, 0.80, 1.46), n2);
    float tp = length(p - e);
    float tcar = tb > 0.0 ? tb : 1e9;
    vec3 nrm = n1;
    int part = 0; // 0 paint, 1 glass, 2 tyre
    if (tc > 0.0 && tc < tcar) { tcar = tc; nrm = n2; part = n2.z < 0.5 ? 1 : 0; }
    for (int k = 0; k < 4; k++) {
        float sx = (k % 2 == 0) ? -1.0 : 1.0;
        float sy = (k < 2) ? -1.0 : 1.0;
        vec3 wc = vec3(sx * 0.80, sy * 1.22, 0.0);
        float tw2 = box(e, d, wc - vec3(0.10, 0.31, 0.0), wc + vec3(0.10, 0.31, 0.60), nw);
        if (tw2 > 0.0 && tw2 < tcar) { tcar = tw2; nrm = nw; part = 2; }
    }
    if (tcar < tp) {
        vec3 hp = e + tcar * d;
        vec3 r = reflect(d, nrm);
        float diff = max(dot(nrm, SUN), 0.0);
        float fres = pow(1.0 - max(dot(-d, nrm), 0.0), 3.0);
        vec3 body = uCarColor * (hp.z < 0.42 ? 0.45 : 1.0);
        vec3 paint = body * (0.30 + 0.70 * diff) + vec3(0.9) * pow(max(dot(r, SUN), 0.0), 40.0);
        if (nrm.y < -0.5 && hp.z > 0.66 && hp.z < 0.84 && abs(hp.x) > 0.48) paint = vec3(0.75, 0.06, 0.05); // tail lights
        if (nrm.y > 0.5 && hp.z > 0.62 && hp.z < 0.78 && abs(hp.x) > 0.45) paint = vec3(0.92, 0.92, 0.86); // headlights
        if (part == 2) col = vec3(0.05) + vec3(0.06) * diff;
        else if (part == 1) col = vec3(0.06, 0.08, 0.10) + sky(r) * 0.35;
        else col = mix(paint, sky(r), 0.10 + 0.45 * fres);
        // Edges a touch darker, so the shape reads.
        col *= 0.88 + 0.12 * abs(dot(nrm, vec3(0.0, 0.0, 1.0)));
    }
    o = vec4(col, 1.0);
}
"""
    }
}
