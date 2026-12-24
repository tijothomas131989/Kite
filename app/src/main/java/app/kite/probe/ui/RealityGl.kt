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
import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.WorldWindow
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
    @Volatile private var world: KWorld.World? = null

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

    /** The measured world of this video (D93), once built: its things and road fill the view. */
    fun setWorld(w: KWorld.World?) {
        world = w
        thread?.world = w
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
            .also { it.mask = mask; it.world = world; it.start() }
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
    /** The measured world (D93) and what of it is uploaded: its things (height, side colour) and road colours, on the memory grid's square at 10 cm. */
    @Volatile var world: KWorld.World? = null
    private var worldUp: KWorld.World? = null
    private var worldHTex = 0; private var worldGTex = 0
    private var worldGX = Float.NaN; private var worldGY = Float.NaN
    private val worldH = ByteArray(WORLD_G * WORLD_G * 4)
    private val worldHeights = ShortArray(WORLD_G * WORLD_G)
    private val worldG = ByteArray(WORLD_G * WORLD_G * 4)
    private val worldBuf = ByteBuffer.allocateDirect(WORLD_G * WORLD_G * 4).order(ByteOrder.nativeOrder())

    private var videoST: SurfaceTexture? = null
    private var videoSurface: Surface? = null
    private val texM = FloatArray(16)

    // GL objects.
    private var oes = 0
    private var frameTex = 0; private var frameFbo = 0
    private var maskTex = 0
    private var scratchTex = 0; private var scratchFbo = 0
    /** The ground seen so far (colour, and how much detail it was seen in), 5 cm a texel. */
    private val mem = Grid(MEM, RES)
    /** Signs of things standing on the ground (r: still things, g: things that move), 20 cm a texel. */
    private val occ = Grid(OCC, OCC_RES)
    // Per-camera picture statistics (4×2) and the wall memory, each in two that take turns.
    private val statTex = IntArray(2); private val statFbo = IntArray(2)
    private var curStat = 0
    private var statsReady = false
    private val envTex = IntArray(2); private val envFbo = IntArray(2)
    private var curEnv = 0
    // The key frame: an earlier picture, its statistics and where the car was, to see depth by.
    private var keyTex = 0; private var keyFbo = 0
    private var keyStatTex = 0; private var keyStatFbo = 0
    private var keyOk = false
    private var keyX = 0f; private var keyY = 0f; private var keyH = 0f; private var keyT = 0f
    // How far the walls are in each direction (two that take turns), and the walls round the car as a map.
    private val obsTex = IntArray(2); private val obsFbo = IntArray(2)
    private var curObs = 0
    private var wallTex = 0; private var wallFbo = 0
    // The sky as the front and rear cameras see it: raw per direction, then smoothed (two that take turns).
    private var skyRawTex = 0; private var skyRawFbo = 0
    private val skyTex = IntArray(2); private val skyFbo = IntArray(2)
    private var curSky = 0
    private var skyTick = 0
    private var vbo = 0; private var vao = 0
    private lateinit var copyProg: Prog
    private lateinit var droneProg: Prog
    private lateinit var memProg: Prog
    private lateinit var rawProg: Prog
    private lateinit var statProg: Prog
    private lateinit var envProg: Prog
    private lateinit var occProg: Prog
    private lateinit var obsProg: Prog
    private lateinit var wallProg: Prog
    private lateinit var skyRawProg: Prog
    private lateinit var skyProg: Prog

    private var worldReady = false
    private var lastPoseTime = -1f
    private var memTick = 0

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
        keyTex = colorTex(FRAME_W, FRAME_H); keyFbo = fbo(keyTex)
        mem.make(); occ.make()
        scratchTex = colorTex(SCRATCH, SCRATCH); scratchFbo = fbo(scratchTex)
        for (i in 0..1) {
            statTex[i] = colorTex(4, 2, GLES30.GL_NEAREST); statFbo[i] = fbo(statTex[i])
            envTex[i] = colorTex(ENV_W, ENV_H); envFbo[i] = fbo(envTex[i]); repeatS(envTex[i])
            obsTex[i] = colorTex(OBS_N, 1); obsFbo[i] = fbo(obsTex[i]); repeatS(obsTex[i])
            skyTex[i] = colorTex(SKY_N, 2); skyFbo[i] = fbo(skyTex[i]); repeatS(skyTex[i])
        }
        keyStatTex = colorTex(4, 2, GLES30.GL_NEAREST); keyStatFbo = fbo(keyStatTex)
        wallTex = colorTex(WALL_N, 1, GLES30.GL_NEAREST); wallFbo = fbo(wallTex)
        skyRawTex = colorTex(SKY_N, 2, GLES30.GL_NEAREST); skyRawFbo = fbo(skyRawTex)
        for (f in skyFbo) clear(f, 0f)

        maskTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        texParams(GLES30.GL_LINEAR)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, 1, 1, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(1))

        worldHTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, worldHTex)
        texParams(GLES30.GL_NEAREST)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, WORLD_G, WORLD_G, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        worldGTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, worldGTex)
        texParams(GLES30.GL_LINEAR)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, WORLD_G, WORLD_G, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)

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
        occProg = Prog(VS300, COMMON + OCC_FS)
        obsProg = Prog(VS300, COMMON + OBS_FS)
        wallProg = Prog(VS300, COMMON + WALLS_FS)
        skyRawProg = Prog(VS300, COMMON + SKY_RAW_FS)
        skyProg = Prog(VS300, COMMON + SKY_FS)
        resetWorld(0f, 0f)
        worldReady = false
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
            val jump = !worldReady || jumped(pt)
            stats(if (jump || !statsReady) 1f else 0.12f)
            if (pose.set) {
                if (jump) resetWorld(px, py)
                worldReady = true
                lastPoseTime = pt
                mem.follow(px, py); occ.follow(px, py)
                uploadWorld()
                evidence(px, py, ph, pt)
                obstacles(px, py, ph, jump)
                walls()
                remember(px, py, ph)
                // The sky and walls change slowly: every third frame is enough (kind to budget GPUs).
                if (jump || ++skyTick % 3 == 0) { rememberWalls(ph, jump); sky(jump) }
                key(px, py, ph, pt)
            } else {
                walls()
                if (++skyTick % 3 == 1) sky(skyTick == 1)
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

    /**
     * The measured world round the car into two textures (D93, V3.4), on the memory grid's
     * square at the world's own 10 cm, when the world arrives or the grid moved (every ten
     * metres or so, so this is rare): its things (height, side colour) and its road colours.
     */
    private fun uploadWorld() {
        val w = world ?: run { worldUp = null; return }
        if (w === worldUp && mem.x0 == worldGX && mem.y0 == worldGY) return
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val res = mem.size / WORLD_G
        WorldWindow.things(w.grid, mem.x0, mem.y0, WORLD_G, res, worldH, worldHeights)
        worldBuf.clear(); worldBuf.put(worldH); worldBuf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, worldHTex)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, WORLD_G, WORLD_G, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, worldBuf)
        WorldWindow.ground(w.grid, mem.x0, mem.y0, WORLD_G, res, worldG)
        worldBuf.clear(); worldBuf.put(worldG); worldBuf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, worldGTex)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, WORLD_G, WORLD_G, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, worldBuf)
        worldGX = mem.x0; worldGY = mem.y0
        worldUp = w
    }

    /** True when the video jumped (a seek), so the memories start again. */
    private fun jumped(now: Float) = now < lastPoseTime - 0.25f || now > lastPoseTime + 1.5f

    /** Everything remembered about the world starts again, round the car at (px, py). */
    private fun resetWorld(px: Float, py: Float) {
        mem.place(px, py); occ.place(px, py)
        for (f in envFbo) clear(f, 0f)
        // No walls found yet: 1 = as far as can be stored.
        for (f in obsFbo) clear(f, 1f)
        keyOk = false
        walls()
    }

    /** Each camera's typical colour, smoothed over a few frames, for [COMMON]'s grade(). */
    private fun stats(rate: Float) {
        val next = 1 - curStat
        target(statFbo[next], 4, 2)
        statProg.use()
        rig(statProg, grade = false)
        bind2d(5, statTex[curStat]); statProg.int("uStatPrev", 5)
        statProg.float("uStatRate", rate)
        tri()
        curStat = next
        statsReady = true
    }

    /**
     * Depth from motion (D92): the ground round the car now, against the key frame. True ground
     * looks the same from both places; a thing standing on it does not. Kept in the world, so
     * the signs add up while the car drives past and fade where the ground shows clear.
     */
    private fun evidence(px: Float, py: Float, ph: Float, pt: Float) {
        if (!keyOk) return
        val moved = kotlin.math.hypot(px - keyX, py - keyY)
        val turned = kotlin.math.abs(ph - keyH)
        val moving = moved >= KEY_MIN_M || turned >= KEY_MIN_DEG
        // Standing: wait a moment, so whatever moves has moved.
        if (!moving && pt - keyT < KEY_STILL_S) return
        val next = 1 - occ.cur
        target(occ.fbo[next], OCC, OCC)
        occProg.use()
        rig(occProg)
        setPose(occProg, px, py, ph)
        val kr = Math.toRadians(keyH.toDouble())
        occProg.vec4("uKeyPose", keyX, keyY, cos(kr).toFloat(), sin(kr).toFloat())
        occProg.vec4("uOccRect", occ.x0, occ.y0, occ.size, OCC.toFloat())
        occProg.float("uMoving", if (moving) 1f else 0f)
        bind2d(5, occ.tex[occ.cur]); occProg.int("uOccPrev", 5)
        bind2d(8, keyTex); occProg.int("uKey", 8)
        bind2d(9, keyStatTex); occProg.int("uKeyStats", 9)
        tri()
        occ.cur = next
    }

    /** How far the first thing standing up is in each direction round the car. */
    private fun obstacles(px: Float, py: Float, ph: Float, reset: Boolean) {
        val next = 1 - curObs
        target(obsFbo[next], OBS_N, 1)
        obsProg.use()
        rig(obsProg)
        setPose(obsProg, px, py, ph)
        bind2d(10, occ.tex[occ.cur]); obsProg.int("uOcc", 10)
        obsProg.vec4("uOccRect", occ.x0, occ.y0, occ.size, OCC.toFloat())
        bind2d(12, worldHTex); obsProg.int("uWorldH", 12)
        obsProg.vec4("uMemRect", mem.x0, mem.y0, mem.size, 1f)
        obsProg.float("uWorldOn", if (worldUp != null) 1f else 0f)
        bind2d(5, obsTex[curObs]); obsProg.int("uObsPrev", 5)
        obsProg.float("uObsReset", if (reset) 1f else 0f)
        tri()
        curObs = next
    }

    /** The walls round the car as a map: the ground is free up to them (D92). */
    private fun walls() {
        target(wallFbo, WALL_N, 1)
        wallProg.use()
        bind2d(11, obsTex[curObs]); wallProg.int("uObs", 11)
        tri()
    }

    /** A new key frame when the car has moved far enough, or now and then while it stands. */
    private fun key(px: Float, py: Float, ph: Float, pt: Float) {
        val moved = kotlin.math.hypot(px - keyX, py - keyY)
        val turned = kotlin.math.abs(ph - keyH)
        if (keyOk && moved < KEY_MAX_M && turned < KEY_MAX_DEG && pt - keyT < KEY_MAX_S && pt >= keyT) return
        blit(frameFbo, keyFbo, FRAME_W, FRAME_H)
        blit(statFbo[curStat], keyStatFbo, 4, 2)
        keyX = px; keyY = py; keyH = ph; keyT = pt
        keyOk = true
    }

    /** Lays the walls the cameras see now into the memory by world direction. */
    private fun rememberWalls(ph: Float, reset: Boolean) {
        val next = 1 - curEnv
        target(envFbo[next], ENV_W, ENV_H)
        envProg.use()
        rig(envProg)
        val hr = Math.toRadians(ph.toDouble())
        envProg.vec4("uPose", 0f, 0f, cos(hr).toFloat(), sin(hr).toFloat())
        bind2d(5, envTex[curEnv]); envProg.int("uEnvPrev", 5)
        envProg.float("uEnvReset", if (reset) 1f else 0f)
        tri()
        curEnv = next
    }

    /** The sky from the front and rear cameras: colour round the horizon and overhead (D92). */
    private fun sky(reset: Boolean) {
        target(skyRawFbo, SKY_N, 2)
        skyRawProg.use()
        rig(skyRawProg)
        tri()
        val next = 1 - curSky
        target(skyFbo[next], SKY_N, 2)
        skyProg.use()
        bind2d(5, skyRawTex); skyProg.int("uSkyRaw", 5)
        bind2d(12, skyTex[curSky]); skyProg.int("uSkyPrev", 12)
        skyProg.float("uSkyRate", if (reset) 1f else 0.15f)
        tri()
        curSky = next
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
        bind2d(6, wallTex); p.int("uWalls", 6)
        bind2d(7, skyTex[curSky]); p.int("uSky", 7)
    }

    private fun setPose(p: Prog, px: Float, py: Float, ph: Float) {
        val hr = Math.toRadians(ph.toDouble())
        p.vec4("uPose", px, py, cos(hr).toFloat(), sin(hr).toFloat())
    }

    private fun drone(w: Int, h: Int, px: Float, py: Float, ph: Float) {
        val k = view.zoom
        val a = Math.toRadians(view.orbitDeg.toDouble())
        val sa = sin(a).toFloat(); val ca = cos(a).toFloat()
        val ex = -sa * QuadRig.ORBIT_A * k; val ey = -ca * QuadRig.ORBIT_B * k; val ez = 1.6f + 6.4f * k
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
        setPose(droneProg, px, py, ph)
        droneProg.vec4("uMemRect", mem.x0, mem.y0, mem.size, if (worldReady) 1f else 0f)
        bind2d(2, mem.tex[mem.cur]); droneProg.int("uMemory", 2)
        bind2d(13, worldGTex); droneProg.int("uWorldG", 13)
        bind2d(12, worldHTex); droneProg.int("uWorldH", 12)
        droneProg.float("uWorldOn", if (worldUp != null) 1f else 0f)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        tri()
    }

    /** Lays the free ground the cameras see now into the memory mosaic, keeping the sharpest view of each spot. */
    private fun remember(px: Float, py: Float, ph: Float) {
        val half = SCRATCH / 2
        val si = floor((px - mem.x0) / RES).toInt() - half
        val sj = floor((py - mem.y0) / RES).toInt() - half
        target(scratchFbo, SCRATCH, SCRATCH)
        memProg.use()
        rig(memProg)
        setPose(memProg, px, py, ph)
        memProg.vec4("uMemRect", mem.x0, mem.y0, mem.size, 1f)
        memProg.vec4("uRegion", si.toFloat(), sj.toFloat(), SCRATCH.toFloat(), MEM.toFloat())
        // Detail seen long ago counts a little less, so a better view now takes over: one step in 8 bits every 4 frames.
        memProg.float("uDecay", if (++memTick % 4 == 0) 1f / 255f else 0f)
        bind2d(2, mem.tex[mem.cur]); memProg.int("uMemory", 2)
        tri()
        // Copy the updated square back into the mosaic.
        val x0 = si.coerceAtLeast(0); val y0 = sj.coerceAtLeast(0)
        val x1 = (si + SCRATCH).coerceAtMost(MEM); val y1 = (sj + SCRATCH).coerceAtMost(MEM)
        if (x1 > x0 && y1 > y0) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, scratchFbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, mem.fbo[mem.cur])
            GLES30.glBlitFramebuffer(x0 - si, y0 - sj, x1 - si, y1 - sj, x0, y0, x1, y1, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /** A square of the world round the car, [n] texels of [res] m, in two textures that take turns. */
    private inner class Grid(val n: Int, val res: Float) {
        val tex = IntArray(2)
        val fbo = IntArray(2)
        var cur = 0
        var x0 = 0f
        var y0 = 0f
        val size get() = n * res

        fun make() {
            for (i in 0..1) { tex[i] = colorTex(n, n); fbo[i] = this@RealityThread.fbo(tex[i]) }
        }

        /** Starts again, empty, with the car in the middle. */
        fun place(px: Float, py: Float) {
            for (f in fbo) clear(f, 0f)
            x0 = snap(px - size / 2); y0 = snap(py - size / 2)
        }

        /** Near the edge: move the square so the car is in the middle again; what is kept stays in place. */
        fun follow(px: Float, py: Float) {
            val edge = size * 0.3f
            if (px - x0 >= edge && x0 + size - px >= edge && py - y0 >= edge && y0 + size - py >= edge) return
            val nx = snap(px - size / 2); val ny = snap(py - size / 2)
            val di = Math.round((nx - x0) / res); val dj = Math.round((ny - y0) / res)
            val next = 1 - cur
            clear(fbo[next], 0f)
            // Old texel i lands at i - di.
            val sx0 = di.coerceAtLeast(0); val sy0 = dj.coerceAtLeast(0)
            val sx1 = (n + di).coerceAtMost(n); val sy1 = (n + dj).coerceAtMost(n)
            if (sx1 > sx0 && sy1 > sy0) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo[cur])
                GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, fbo[next])
                GLES30.glBlitFramebuffer(sx0, sy0, sx1, sy1, sx0 - di, sy0 - dj, sx1 - di, sy1 - dj, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
            }
            cur = next
            x0 = nx; y0 = ny
        }

        private fun snap(v: Float) = floor(v / res) * res
    }

    private fun target(f: Int, w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
        GLES30.glViewport(0, 0, w, h)
    }

    private fun clear(f: Int, v: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
        GLES30.glClearColor(v, v, v, v)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun blit(from: Int, to: Int, w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, from)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, to)
        GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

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

    /** Round the circle: the texture's x is a direction. */
    private fun repeatS(t: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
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
        /** The measured world's road colours: texels a side on the memory grid's square (10 cm). */
        const val WORLD_G = 512
        /** How sharp the world's road colour counts, against a camera's own view (0..1). */
        const val WORLD_G_Q = 0.45f
        const val RES = 0.05f
        /** The square updated each frame: 256 texels = 12.8 m. */
        const val SCRATCH = 256
        /** Wall memory: world direction, 256 round × 128 from just below level to straight up. */
        const val ENV_W = 256
        const val ENV_H = 128
        /** Signs of things standing up: 256 texels of 20 cm = 51 m square round the car. */
        const val OCC = 256
        const val OCC_RES = 0.2f
        /** Directions round the car the walls are found in. */
        const val OBS_N = 128
        /** Directions round the car the walls are kept in, for the drawing passes. */
        const val WALL_N = 256
        /** Directions round the car the sky is measured in. */
        const val SKY_N = 64
        /** Key frame: depth is read once the car moved this far (m) or turned this much (°) ... */
        const val KEY_MIN_M = 0.35f
        const val KEY_MIN_DEG = 4f
        /** ... and a new key frame is taken past this, or after this long (s). */
        const val KEY_MAX_M = 1.0f
        const val KEY_MAX_DEG = 10f
        const val KEY_MAX_S = 0.8f
        /** Standing: a moment between key frame and now, so what moves has moved (s). */
        const val KEY_STILL_S = 0.3f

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
        // Lens model, our car's body, the camera blend, the walls and the sky; the same sums as QuadRig.
        val COMMON = """
uniform sampler2D uFrame;
uniform sampler2D uMask;
uniform sampler2D uMemory;
uniform sampler2D uStats;
uniform sampler2D uEnv;
uniform sampler2D uWalls;
uniform sampler2D uSky;
uniform float uHasMask;
uniform vec4 uCamA[4];
uniform vec4 uCamB[4];
uniform vec3 uCamD[4];
uniform vec3 uCamR[4];
uniform vec3 uCamU[4];
uniform vec4 uPose;
uniform vec4 uMemRect;
uniform float uGrade;
// The measured world (D93): road colours on the memory grid's square (a = how sure), on when uWorldOn is 1.
uniform sampler2D uWorldG;
uniform float uWorldOn;
in vec2 vUv;
out vec4 o;
const vec3 EYE0 = vec3(0.0, 0.0, ${QuadRig.EYE_Z});
const float EL0 = -0.30;
const float EL1 = 1.5708;
const float TAU = 6.2831853;
const vec3 LUM = vec3(0.299, 0.587, 0.114);
const vec3 BODY_LO = vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, ${QuadRig.BODY_Z0});
const vec3 BODY_HI = vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, ${QuadRig.BODY_Z1});
// The farthest wall that can be stored (m).
const float FAR = ${QuadRig.OBS_FAR};
// Pixels per metre (in the 1280×720 frame) that count as full detail.
const float DETAIL = 60.0;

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

// Camera i's picture brought to one brightness and white balance (D89), by the statistics st:
// its typical colour (stats pass, row 0) pulled to a common grey (gain in row 1), dark pictures lifted, highlights rolled off.
vec3 gradeBy(sampler2D st, int i, vec3 c) {
    if (uGrade < 0.5) return c;
    vec4 k = texelFetch(st, ivec2(i, 1), 0);  // rgb: gain / 5, a: darkness
    vec3 x = c * k.rgb * 5.0;
    if (k.a > 0.01) x = pow(x, vec3(1.0 - 0.25 * k.a));
    vec3 t = max(x - 0.55, 0.0) / 0.45;
    return mix(x, 0.55 + 0.45 * t / (1.0 + t), step(0.55, x));
}
vec3 grade(int i, vec3 c) { return gradeBy(uStats, i, c); }

// Where camera i sees the car-frame point p: uv in the frame, how clear of the picture's edges
// and our own car's body (edge, 0..1), how far, and the angle off the lens axis. False when it cannot.
bool see(int i, vec3 p, out vec2 uv, out float edge, out float len, out float th) {
    vec3 pos = uCamB[i].yzw;
    vec3 v = p - pos;
    len = length(v);
    vec3 n = v / max(len, 1e-4);
    float zz = dot(n, uCamD[i]);
    float a = dot(n, uCamR[i]);
    float b = dot(n, uCamU[i]);
    th = atan(length(vec2(a, b)), zz);
    uv = vec2(0.0);
    edge = 0.0;
    if (th > ${QuadRig.MAX_THETA}) return false;
    vec2 dir = normalize(vec2(a, b) + vec2(1e-7, 0.0));
    vec2 q = uCamA[i].zw + uCamB[i].x * th * vec2(dir.x, -dir.y);
    float rq = length(q - uCamA[i].zw);
    if (rq > ${QuadRig.MAX_RADIUS}) return false;
    if (q.x < 1.0 || q.x > ${QuadRig.QUARTER_W - 2f} || q.y < 1.0 || q.y > ${QuadRig.QUARTER_H - 2f}) return false;
    // Fade out before the lens's dark rim and the quarter's edges, so no seam shows.
    edge = (1.0 - smoothstep(${QuadRig.MAX_RADIUS - 45f}, ${QuadRig.MAX_RADIUS}, rq))
        * smoothstep(0.0, 20.0, min(q.x, ${QuadRig.QUARTER_W} - q.x)) * smoothstep(0.0, 20.0, min(q.y, ${QuadRig.QUARTER_H} - q.y));
    uv = (q + uCamA[i].xy) / vec2(${QuadRig.FRAME_W}, ${QuadRig.FRAME_H});
    if (uHasMask > 0.5) edge *= 1.0 - smoothstep(0.3, 0.7, texture(uMask, uv).r);
    if (edge < 1e-3 || blocked(pos, p)) return false;
    return true;
}
vec3 pick(sampler2D f, vec2 uv) { return texture(f, vec2(uv.x, 1.0 - uv.y)).rgb; }

// The cameras' colour at the car-frame point p on a surface facing n. Each camera counts by
// the detail it has there (pixels per metre): the sharpest view wins, similar views blend, so
// one thing is not drawn twice. a = that detail, 0..1; vis = how clearly any camera sees p.
vec4 live(vec3 p, vec3 n, out float vis) {
    vis = 0.0;
    vec3 s = vec3(0.0);
    float ws = 0.0;
    float qm = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 uv; float edge; float len; float th;
        if (!see(i, p, uv, edge, len, th)) continue;
        vec3 v = (p - uCamB[i].yzw) / max(len, 1e-4);
        float q = edge * uCamB[i].x / len * sqrt(max(abs(dot(n, v)), 0.03)) / DETAIL;
        float w = q * q * q + 1e-12;
        s += grade(i, pick(uFrame, uv)) * w;
        ws += w;
        qm = max(qm, q);
        vis = max(vis, edge * (1.0 - smoothstep(1.20, 1.55, th)));
    }
    return ws > 0.0 ? vec4(s / ws, clamp(qm, 0.0, 1.0)) : vec4(0.0);
}

vec2 toWorld(vec2 p) {
    return uPose.xy + vec2(p.x * uPose.z + p.y * uPose.w, -p.x * uPose.w + p.y * uPose.z);
}
vec2 toCarAt(vec4 pose, vec2 w) {
    vec2 d = w - pose.xy;
    return vec2(d.x * pose.z - d.y * pose.w, d.x * pose.w + d.y * pose.z);
}
vec2 toCar(vec2 w) { return toCarAt(uPose, w); }
vec4 memory(vec2 carXY) {
    if (uMemRect.w < 0.5) return vec4(0.0);
    vec2 t = (toWorld(carXY) - uMemRect.xy) / uMemRect.z;
    if (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) return vec4(0.0);
    vec4 m = texture(uMemory, t);
    // Where this drive has not shown the road sharply yet (under the car at the start, or a spot
    // seen only later), the measured world gives its colour, as a fair view (never the sharpest).
    if (uWorldOn > 0.5) {
        vec4 g = texture(uWorldG, t);
        float q = g.a * ${WORLD_G_Q};
        if (q > m.a) m = vec4(mix(m.rgb, g.rgb, m.a > 0.0 ? 0.6 : 1.0), q);
    }
    return m;
}

// The walls round the car (D92), per direction: how far the free ground goes (m, 16 bits in r
// and g, so a wall seen side on is smooth), the nearest wall within ±8° (m, b) and whether a
// thing was found there (a). Read between the two nearest directions.
vec3 wallTexel(int i) {
    vec4 v = texelFetch(uWalls, ivec2((i + ${WALL_N}) % ${WALL_N}, 0), 0);
    return vec3((v.r * 65280.0 + v.g * 255.0) / 65535.0 * FAR, v.a, v.b * FAR);
}
vec3 wallsAt(vec2 xy) {
    float u = fract(atan(xy.x, xy.y) / TAU) * ${WALL_N}.0 - 0.5;
    float f = fract(u);
    int i = int(floor(u));
    vec3 a = wallTexel(i);
    vec3 b = wallTexel(i + 1);
    return vec3(mix(a.xy, b.xy, f), min(a.z, b.z));
}
// Metres from the car-frame ground point xy to the wall, along the line from the car:
// + on the free ground, − past a wall.
float free(vec2 xy) { return wallsAt(xy).x - length(xy); }
// 1 where the wall at xy is something found standing there, 0 where it is only the edge of the road.
float solid(vec2 xy) { return wallsAt(xy).y; }

// Where the ray o + t d first leaves the free ground through a wall (t < tEnd), or -1. Walls
// are met only from the inside, so the drone sees in past a wall that is behind it. The steps
// are long while every wall near this direction is far, and short where the ray sweeps past
// the edge of something, so even the thin side of a thing is never stepped over.
float wallHit(vec3 o, vec3 d, float tEnd) {
    float h = max(length(d.xy), 1e-3);
    float t = 0.0;
    vec2 q = o.xy;
    vec3 w = wallsAt(q);
    float sp = w.x - length(q);
    for (int k = 0; k < 64; k++) {
        float r2 = max(dot(q, q), 0.04);
        float r = sqrt(r2);
        float turn = abs(q.x * d.y - q.y * d.x);        // how fast the ray's direction from the car changes
        float ang = 0.012 * r2 / max(turn, 1e-5);        // at most half a step of the wall map round the car
        float near = w.z - r;
        float safe = near > 0.3 ? min(0.8 * near / h, 0.14 * r2 / max(turn, 1e-5)) : 0.0;
        float tn = min(t + clamp(max(ang, safe), 0.04 / h, 1.5 / h), tEnd);
        vec2 qn = o.xy + tn * d.xy;
        vec3 wn = wallsAt(qn);
        float s = wn.x - length(qn);
        if (sp > 0.0 && s <= 0.0) {
            float a = t;
            float b = tn;
            for (int j = 0; j < 6; j++) {
                float m = 0.5 * (a + b);
                if (free((o + m * d).xy) > 0.0) a = m; else b = m;
            }
            return b;
        }
        if (tn >= tEnd) break;
        t = tn; q = qn; w = wn; sp = s;
    }
    return -1.0;
}
// How far a ray may go before it must have met a wall (no wall is farther than FAR).
float reach(vec3 d) { return FAR * 1.05 / max(length(d.xy), 0.03); }

// The sky in the car-frame direction d, as the front and rear cameras see it (D92): the colour
// round the horizon in that direction, going over to the colour overhead.
vec3 skyOf(vec3 d) {
    vec4 z = texelFetch(uSky, ivec2(0, 1), 0);
    if (z.a < 0.5) return vec3(0.66, 0.73, 0.80) - vec3(0.20, 0.17, 0.12) * clamp(d.z, 0.0, 1.0);
    vec3 h = texture(uSky, vec2(fract(atan(d.x, d.y) / TAU), 0.25)).rgb;
    float el = asin(clamp(d.z, -1.0, 1.0));
    return mix(h, z.rgb, smoothstep(0.15, 1.45, el));
}

// Where the point p (car frame) is in the wall memory: world direction from EYE0.
vec2 envUv(vec3 p) {
    vec3 v = p - EYE0;
    float az = atan(v.x, v.y) + atan(uPose.w, uPose.z);
    float el = atan(v.z, length(v.xy));
    return vec2(az / TAU, (el - EL0) / (EL1 - EL0));
}
"""
        // Memory pass: one texel of the square around the car. Only the free ground is kept, and
        // each spot keeps the sharpest view it was seen in (a = that detail).
        val MEM_FS = """
uniform vec4 uRegion;  // first texel i, j; square size; mosaic size
uniform float uDecay;
void main() {
    vec2 texel = uRegion.xy + vUv * uRegion.z;
    vec2 t = texel / uRegion.w;
    vec4 prev = (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) ? vec4(0.0) : texture(uMemory, t);
    vec2 w = uMemRect.xy + texel * (uMemRect.z / uRegion.w);
    vec2 p = toCar(w);
    float qm = max(prev.a - uDecay, 0.0);
    bool under = abs(p.x) < ${QuadRig.BODY_X + 0.05f} && abs(p.y) < ${QuadRig.BODY_Y + 0.05f};
    if (under || free(p) < 0.3) { o = vec4(prev.rgb, qm); return; }
    float vis;
    vec4 c = live(vec3(p, 0.0), vec3(0.0, 0.0, 1.0), vis);
    if (c.a < 0.02) { o = vec4(prev.rgb, qm); return; }
    // A sharper view takes over; an equal one blends in; a poorer one hardly counts.
    float k = qm <= 0.0 ? 1.0 : c.a * c.a / (c.a * c.a + qm * qm);
    o = vec4(mix(prev.rgb, c.rgb, k), max(qm, c.a));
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
        // Depth from motion (D92): one 20 cm texel of the ground round the car. r: something stands
        // here (seen from two places the ground does not agree); g: something moved here while we stood.
        val OCC_FS = """
uniform sampler2D uOccPrev;
uniform vec4 uOccRect;   // x0, y0 (m), size (m), texels
uniform sampler2D uKey;
uniform sampler2D uKeyStats;
uniform vec4 uKeyPose;
uniform float uMoving;
// What camera i sees round ground point p (car frame of that moment) in frame f graded by st:
// the mean of five samples 12 cm apart (square-rooted colour), and how much it varies.
bool patchAt(int i, sampler2D f, sampler2D st, vec2 p, out vec3 mean, out float spread) {
    vec3 s = vec3(0.0);
    float sl = 0.0;
    float sll = 0.0;
    for (int k = 0; k < 5; k++) {
        vec2 off = k == 0 ? vec2(0.0) : (k == 1 ? vec2(0.12, 0.0) : (k == 2 ? vec2(-0.12, 0.0) : (k == 3 ? vec2(0.0, 0.12) : vec2(0.0, -0.12))));
        vec2 uv; float edge; float len; float th;
        if (!see(i, vec3(p + off, 0.0), uv, edge, len, th)) return false;
        vec3 c = sqrt(max(gradeBy(st, i, pick(f, uv)), vec3(0.0)));
        float l = dot(c, LUM);
        s += c; sl += l; sll += l * l;
    }
    mean = s / 5.0;
    spread = sqrt(max(sll / 5.0 - sl * sl / 25.0, 0.0));
    return true;
}
void main() {
    vec4 prev = texelFetch(uOccPrev, ivec2(gl_FragCoord.xy), 0);
    vec4 keep = vec4(prev.r, uMoving > 0.5 ? prev.g * 0.85 : prev.g, 0.0, 1.0);
    vec2 w = uOccRect.xy + gl_FragCoord.xy * (uOccRect.z / uOccRect.w);
    vec2 p = toCar(w);
    float r = length(p);
    if (r > 14.0 || (abs(p.x) < ${QuadRig.BODY_X + 0.25f} && abs(p.y) < ${QuadRig.BODY_Y + 0.25f})) { o = keep; return; }
    // The camera with the most detail here now.
    int best = -1;
    float bq = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 uv; float edge; float len; float th;
        if (see(i, vec3(p, 0.0), uv, edge, len, th)) {
            float q = edge / len;
            if (q > bq) { bq = q; best = i; }
        }
    }
    if (best < 0) { o = keep; return; }
    vec2 pk = toCarAt(uKeyPose, w);
    vec3 a; vec3 b; vec3 z;
    float sa; float sb; float sz;
    if (!patchAt(best, uFrame, uStats, p, a, sa) || !patchAt(best, uKey, uKeyStats, p, z, sz)) { o = keep; return; }
    float vis = clamp(bq * 3.0, 0.0, 1.0);
    // Against the key frame at the same place on our car: what moves with us (our shadow, our body) looks the same.
    float dz = length(a - z);
    if (uMoving < 0.5) {
        // Standing: what changed since the key frame is something moving (people, cars going by).
        o = vec4(prev.r, max(prev.g, vis * smoothstep(0.20, 0.35, dz)), 0.0, 1.0);
        return;
    }
    if (!patchAt(best, uKey, uKeyStats, pk, b, sb)) { o = keep; return; }
    // Against the key frame at the same place on the ground: true ground agrees, a thing standing up does not.
    float dm = length(a - b);
    float e = smoothstep(0.25, 0.40, dm) * smoothstep(0.10, 0.20, dz);
    // Clear ground only counts where it has texture to tell by; a plain patch says nothing.
    float tex = smoothstep(0.02, 0.06, min(sa, sb));
    o = vec4(clamp(prev.r + vis * (0.25 * e - 0.08 * (1.0 - e) * tex), 0.0, 1.0), prev.g * 0.85, 0.0, 1.0);
}
"""
        // Obstacles pass: texel = a direction round the car; how far the first thing standing up is
        // (/ OBS_FAR m), smoothed in time: walls come in quickly and go back slowly.
        val OBS_FS = """
uniform sampler2D uOcc;
uniform vec4 uOccRect;
uniform sampler2D uObsPrev;
uniform float uObsReset;
uniform sampler2D uWorldH;
float occAt(vec2 car) {
    vec2 t = (toWorld(car) - uOccRect.xy) / uOccRect.z;
    if (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) return 0.0;
    vec4 v = texture(uOcc, t);
    // A thing the measured world (D93) has here counts as surely found (r: height, 0 = nothing).
    vec2 tw = (toWorld(car) - uMemRect.xy) / uMemRect.z;
    float m = uWorldOn > 0.5 && texture(uWorldH, tw).r > 0.0 ? 1.0 : 0.0;
    return max(max(v.r, v.g), m);
}
void main() {
    float az = gl_FragCoord.x / ${OBS_N}.0 * TAU;
    vec2 dir = vec2(sin(az), cos(az));
    // From just outside our car's box along this direction, out to 14 m.
    vec2 ad = max(abs(dir), vec2(1e-4));
    float r0 = min(${QuadRig.BODY_X + 0.3f} / ad.x, ${QuadRig.BODY_Y + 0.3f} / ad.y);
    float far = ${QuadRig.OBS_FAR};
    float found = far;
    float cur = occAt(dir * r0);
    for (int k = 1; k < 64; k++) {
        float r = r0 + float(k) * 0.2;
        if (r > 14.0) break;
        float nx = occAt(dir * r);
        if (cur > 0.5 && nx > 0.35) { found = r - 0.2; break; }
        cur = nx;
    }
    float prev = texelFetch(uObsPrev, ivec2(gl_FragCoord.xy), 0).r * far;
    float s = uObsReset > 0.5 ? found : mix(prev, found, found < prev ? 0.6 : 0.15);
    o = vec4(s / far, 0.0, 0.0, 1.0);
}
"""
        // Walls pass: texel = a direction round the car; how far the free ground goes (D92). Where
        // nothing was found the walls stand on a rounded box: the road lies flat far ahead and behind.
        val WALLS_FS = """
uniform sampler2D uObs;
// The wall in direction u (0..1 round the car), and how much of it is something found there.
float wallR(float u, out float hard) {
    float az = u * TAU;
    vec2 sc = abs(vec2(sin(az), cos(az))) / vec2(${QuadRig.WALL_W}, ${QuadRig.WALL_L});
    vec2 s2 = sc * sc;
    float prior = 1.0 / sqrt(sqrt(dot(s2, s2)));
    // Each direction found its wall alone; a soft minimum over the neighbours (±4°) keeps the
    // nearest wall where it is and takes the steps out of its outline.
    float sm = 0.0;
    for (int k = -2; k <= 2; k++) sm += exp(-texture(uObs, vec2(u + float(k) / ${OBS_N}.0 * 0.6, 0.5)).r * FAR);
    float found = -log(sm / 5.0);
    hard = smoothstep(0.0, 0.5, prior - found);
    return min(prior, found);
}
void main() {
    float u = gl_FragCoord.x / ${WALL_N}.0;
    float hard;
    float R = wallR(u, hard);
    // b: the nearest wall within ±8°, so a ray can take long steps where all walls are far.
    float nearest = R;
    float hh;
    for (int k = -6; k <= 6; k++) nearest = min(nearest, wallR(u + float(k) / ${WALL_N}.0, hh));
    float v = floor(clamp(R / FAR, 0.0, 1.0) * 65535.0 + 0.5);
    float hi = floor(v / 256.0);
    o = vec4(hi / 255.0, (v - hi * 256.0) / 255.0, floor(max(nearest - 0.15, 0.0) / FAR * 255.0) / 255.0, hard);
}
"""
        // Sky pass 1: texel = a direction round the car; row 0 low sky (6–24° up), row 1 high
        // (26–74°). The sky is the brightest thing up there, so trees, wires and roofs count little.
        val SKY_RAW_FS = """
void main() {
    int b = int(gl_FragCoord.x);
    bool high = gl_FragCoord.y > 1.0;
    float az = (float(b) + 0.5) / ${SKY_N}.0 * TAU;
    vec3 s = vec3(0.0);
    float w = 0.0;
    for (int k = 0; k < 8; k++) {
        float el = high ? 0.45 + float(k) * 0.12 : 0.10 + float(k) * 0.045;
        vec3 d = vec3(sin(az) * cos(el), cos(az) * cos(el), sin(el));
        for (int i = 0; i < 4; i++) {
            vec2 uv; float edge; float len; float th;
            if (!see(i, uCamB[i].yzw + d * 500.0, uv, edge, len, th)) continue;
            vec3 c = grade(i, pick(uFrame, uv));
            float l = dot(c, LUM);
            float ww = edge * l * l * l;
            s += c * ww;
            w += ww;
        }
    }
    o = vec4(w > 1e-5 ? s / w : vec3(0.0), clamp(w * 0.5, 0.0, 1.0));
}
"""
        // Sky pass 2: row 0 the colour round the horizon in each direction (spread from where the
        // cameras see sky to where they do not), row 1 the colour overhead, carried on from how the
        // sky changes from low to high. Smoothed in time.
        val SKY_FS = """
uniform sampler2D uSkyRaw;
uniform sampler2D uSkyPrev;
uniform float uSkyRate;
void main() {
    ivec2 at = ivec2(gl_FragCoord.xy);
    vec4 prev = texelFetch(uSkyPrev, at, 0);
    vec3 s = vec3(0.0);
    float w = 0.0;
    vec3 sl = vec3(0.0); float wl = 0.0;
    vec3 sh = vec3(0.0); float wh = 0.0;
    for (int b = 0; b < ${SKY_N}; b++) {
        vec4 lo = texelFetch(uSkyRaw, ivec2(b, 0), 0);
        vec4 hi = texelFetch(uSkyRaw, ivec2(b, 1), 0);
        float d = abs(float(b - at.x));
        d = min(d, ${SKY_N}.0 - d) / ${SKY_N}.0 * TAU;
        float k = exp(-d * d / 0.5);
        s += (lo.rgb * lo.a + hi.rgb * hi.a * 0.5) * k;
        w += (lo.a + hi.a * 0.5) * k;
        sl += lo.rgb * lo.a; wl += lo.a;
        sh += hi.rgb * hi.a; wh += hi.a;
    }
    vec4 c;
    if (at.y == 0) {
        if (w < 1e-4) { o = prev; return; }
        c = vec4(s / w, 1.0);
    } else {
        if (wl + wh < 1e-3) { o = prev; return; }
        vec3 l = wl > 1e-4 ? sl / wl : sh / wh;
        vec3 h = wh > 1e-4 ? sh / wh : l;
        c = vec4(clamp(h + (h - l) * 0.6, 0.0, 1.0), 1.0);
    }
    o = prev.a < 0.5 ? c : mix(prev, c, uSkyRate);
}
"""
        // Wall memory: texel = a world direction from EYE0 to the walls; kept where seen well.
        val ENV_FS = """
uniform sampler2D uEnvPrev;
uniform float uEnvReset;
void main() {
    vec4 prev = uEnvReset > 0.5 ? vec4(0.0) : texelFetch(uEnvPrev, ivec2(gl_FragCoord.xy), 0);
    float az = vUv.x * TAU - atan(uPose.w, uPose.z);
    float el = EL0 + vUv.y * (EL1 - EL0);
    vec3 dir = vec3(sin(az) * cos(el), cos(az) * cos(el), sin(el));
    float tg = dir.z < -1e-4 ? -EYE0.z / dir.z : 1e9;
    float tw = wallHit(EYE0, dir, min(tg, reach(dir)));
    // Ground and open sky are kept elsewhere.
    if (tw < 0.0) { o = prev; return; }
    vec3 p = EYE0 + tw * dir;
    float vis;
    vec4 c = live(p, vec3(-normalize(p.xy), 0.0), vis);
    if (vis < 0.3) { o = prev; return; }
    // Soft at the edge of what was seen, so the edge does not show as steps.
    float a = smoothstep(0.3, 0.8, vis);
    float k = prev.a < 0.5 ? 1.0 : 0.35 * a;
    o = vec4(mix(prev.rgb, c.rgb, k), max(prev.a, a));
}
"""
        // Drone pass: a ray from the drone camera to the ground, a wall or the sky, painted from the cameras and memory.
        val DRONE_FS = """
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
uniform vec3 uCarColor;
uniform sampler2D uWorldH;
const vec3 SUN = vec3(0.42, -0.30, 0.86);

// Height (m) of the world's thing in cell c of the things grid, 0 where nothing stands.
float cellH(ivec2 c) {
    if (c.x < 0 || c.y < 0 || c.x >= ${WORLD_G} || c.y >= ${WORLD_G}) return 0.0;
    float r = texelFetch(uWorldH, c, 0).r;
    return r > 0.0 ? (r * 255.0 - 1.0) / 254.0 * ${WorldWindow.MAX_H} : 0.0;
}
// The surface's own direction at cell c, world frame, not its cell face's: the height map's
// slope there for a top, the way out of the thing (its 3 × 3 neighbourhood) for a side. So a
// wall at a slant is lit as one smooth wall, not as a staircase of faces.
vec3 surfaceNormal(ivec2 c, bool top, vec3 faceN) {
    float res = uMemRect.z / ${WORLD_G}.0;
    if (top) {
        float dx = cellH(c + ivec2(1, 0)) - cellH(c - ivec2(1, 0));
        float dy = cellH(c + ivec2(0, 1)) - cellH(c - ivec2(0, 1));
        return normalize(vec3(-dx, -dy, 2.0 * res * 3.0));
    }
    vec2 g = vec2(0.0);
    for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) {
        if (cellH(c + ivec2(a, b)) > 0.0) g -= vec2(float(a), float(b));
    }
    vec2 n = length(g) > 0.5 ? normalize(g) : faceN.xy;
    // Keep it on the side the ray came in from.
    if (dot(n, faceN.xy) < 0.2) n = normalize(n + faceN.xy);
    return vec3(n, 0.0);
}

// The first thing of the measured world (D93) that the ray o + t d meets before tEnd: its t (or
// -1), the face's car-frame normal and the thing's own colour. The world's things are columns on
// the memory grid's square, 10 cm a side (uWorldH: r = height, gba = side colour); the ray walks that grid
// cell by cell (Amanatides–Woo), only over the part of it lower than the tallest thing can be,
// and stops at the first column it enters below that column's top, on its side or on its top.
float thingHit(vec3 o, vec3 d, float tEnd, out vec3 nrm, out vec3 side) {
    nrm = vec3(0.0, 0.0, 1.0);
    side = vec3(0.0);
    if (uWorldOn < 0.5) return -1.0;
    float hMax = ${WorldWindow.MAX_H};
    float t0 = 0.0;
    if (o.z > hMax) {
        if (d.z > -1e-4) return -1.0;
        t0 = (hMax - o.z) / d.z;
    }
    if (t0 >= tEnd) return -1.0;
    float res = uMemRect.z / ${WORLD_G}.0;
    int n = ${WORLD_G};
    vec2 dw = vec2(d.x * uPose.z + d.y * uPose.w, -d.x * uPose.w + d.y * uPose.z) / res;
    vec2 p = (toWorld((o + t0 * d).xy) - uMemRect.xy) / res;
    ivec2 c = ivec2(floor(p));
    ivec2 stp = ivec2(dw.x >= 0.0 ? 1 : -1, dw.y >= 0.0 ? 1 : -1);
    vec2 tDelta = vec2(abs(dw.x) > 1e-6 ? 1.0 / abs(dw.x) : 1e9, abs(dw.y) > 1e-6 ? 1.0 / abs(dw.y) : 1e9);
    vec2 tMax = vec2(abs(dw.x) > 1e-6 ? t0 + (float(c.x) + step(0.0, dw.x) - p.x) / dw.x : 1e9,
                     abs(dw.y) > 1e-6 ? t0 + (float(c.y) + step(0.0, dw.y) - p.y) / dw.y : 1e9);
    float tIn = t0;
    int axis = -1;
    for (int k = 0; k < 256; k++) {
        float tOut = min(min(tMax.x, tMax.y), tEnd);
        if (c.x >= 0 && c.y >= 0 && c.x < n && c.y < n) {
            vec4 v = texelFetch(uWorldH, c, 0);
            if (v.r > 0.0) {
                float h = (v.r * 255.0 - 1.0) / 254.0 * hMax;
                side = v.gba;
                bool inSide = o.z + d.z * tIn <= h;
                if (inSide || (d.z < 0.0 && o.z + d.z * tOut <= h)) {
                    // The face the ray came in through (world frame), then the surface's own direction, into the car frame.
                    vec2 wf = axis == 0 ? vec2(-float(stp.x), 0.0) : (axis == 1 ? vec2(0.0, -float(stp.y)) : -normalize(dw));
                    vec3 wn = surfaceNormal(c, !inSide, vec3(wf, 0.0));
                    nrm = vec3(wn.x * uPose.z - wn.y * uPose.w, wn.x * uPose.w + wn.y * uPose.z, wn.z);
                    return inSide ? tIn : (h - o.z) / d.z;
                }
            }
        }
        if (tOut >= tEnd) break;
        if (tMax.x < tMax.y) { tIn = tMax.x; tMax.x += tDelta.x; c.x += stp.x; axis = 0; }
        else { tIn = tMax.y; tMax.y += tDelta.y; c.y += stp.y; axis = 1; }
    }
    return -1.0;
}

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

void main() {
    vec2 ndc = vUv * 2.0 - 1.0;
    vec3 d = normalize(uFw + ndc.x * uHalf.x * uRt + ndc.y * uHalf.y * uUp);
    vec3 e = uEye;
    float tg = d.z < -1e-4 ? -e.z / d.z : 1e9;
    float tw = wallHit(e, d, min(tg, reach(d)));
    vec3 col = vec3(0.0);
    float tp = 1e9;
    float vis;
    // A wall: something standing up, or the edge of the free ground. Painted where the cameras
    // see it now or saw it before. Higher up, where no camera reaches, a thing standing there
    // goes over to the sky; the edge of the road is not a thing, so the view goes on past it to
    // the ground behind.
    float wa = 0.0;
    vec3 wcol = vec3(0.0);
    if (tw > 0.0) {
        vec3 p = e + tw * d;
        vec4 c = live(p, vec3(-normalize(p.xy), 0.0), vis);
        vec4 en = texture(uEnv, envUv(p));
        float cover = smoothstep(0.05, 0.9, en.a);
        float now = smoothstep(0.0, 0.45, vis);
        vec3 known = mix(en.rgb, c.rgb, cover > 0.0 ? now : 1.0);
        float ka = max(now, cover);
        // With the measured world on, it stands for the things; the walls are then only the
        // edge of the free ground, which the view goes on past.
        float hard = uWorldOn > 0.5 ? 0.0 : solid(p.xy);
        wcol = mix(known, mix(skyOf(normalize(p - EYE0)), known, ka), hard);
        wa = mix(ka, 1.0, hard);
        tp = tw;
    }
    vec3 tn;
    vec3 tside;
    float tt = thingHit(e, d, min(tg, 80.0), tn, tside);
    if (tt > 0.0 && (tw < 0.0 || tt < tw || wa < 0.5)) {
        // A thing the world measured: in the cameras' colour where one sees that spot now, else
        // in its own measured colour, lit by the sun.
        vec3 p = e + tt * d;
        vec4 c = live(p, tn, vis);
        float now = smoothstep(0.0, 0.45, vis);
        col = mix(tside * (0.62 + 0.38 * max(dot(tn, SUN), 0.0)), c.rgb, now);
        tp = tt;
    } else if (wa > 0.995) {
        col = wcol;
    } else if (tg < 1e8) {
        // The ground: the cameras now and the memory, each by the detail it has here, so the
        // two meet without an edge. Under our car only the memory knows.
        vec3 p = e + tg * d;
        vec4 c = live(p, vec3(0.0, 0.0, 1.0), vis);
        vec4 m = memory(p.xy);
        float wl = c.a * c.a;
        float wm = m.a * m.a * 0.8;
        col = wl + wm > 1e-6 ? (c.rgb * wl + m.rgb * wm) / (wl + wm) : vec3(0.24, 0.24, 0.25);
        vec2 q = max(abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0);
        col *= mix(0.45, 1.0, smoothstep(0.0, 0.7, length(q)));
        col = mix(col, wcol, wa);
        if (wa < 0.5) tp = tg;
    } else {
        col = mix(skyOf(d), wcol, wa);
    }
    // Our car: body, glasshouse and wheels, lit by the sun, with the sky in the paint.
    vec3 n1; vec3 n2; vec3 nw;
    float tb = box(e, d, vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, 0.22), vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, 0.92), n1);
    float tc = box(e, d, vec3(-0.70, -1.05, 0.92), vec3(0.70, 0.80, 1.46), n2);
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
        vec3 env = skyOf(r);
        float diff = max(dot(nrm, SUN), 0.0);
        float fres = pow(1.0 - max(dot(-d, nrm), 0.0), 3.0);
        vec3 body = uCarColor * (hp.z < 0.42 ? 0.45 : 1.0);
        vec3 paint = body * (0.30 + 0.70 * diff) + vec3(0.9) * pow(max(dot(r, SUN), 0.0), 40.0);
        if (nrm.y < -0.5 && hp.z > 0.66 && hp.z < 0.84 && abs(hp.x) > 0.48) paint = vec3(0.75, 0.06, 0.05); // tail lights
        if (nrm.y > 0.5 && hp.z > 0.62 && hp.z < 0.78 && abs(hp.x) > 0.45) paint = vec3(0.92, 0.92, 0.86); // headlights
        if (part == 2) col = vec3(0.05) + vec3(0.06) * diff;
        else if (part == 1) col = vec3(0.06, 0.08, 0.10) + env * 0.35;
        else col = mix(paint, env, 0.10 + 0.45 * fres);
        // Edges a touch darker, so the shape reads.
        col *= 0.88 + 0.12 * abs(dot(nrm, vec3(0.0, 0.0, 1.0)));
    }
    o = vec4(col, 1.0);
}
"""
    }
}
