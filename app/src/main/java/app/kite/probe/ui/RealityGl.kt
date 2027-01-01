package app.kite.probe.ui

import app.kite.probe.domain.usecase.Bowl
import app.kite.probe.domain.usecase.MeshBuilder
import app.kite.probe.domain.usecase.CarModel
import android.annotation.SuppressLint
import android.animation.ValueAnimator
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
import app.kite.probe.domain.usecase.CloseSide
import app.kite.probe.domain.usecase.DepthView
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.LookAround
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.PinWarp
import app.kite.probe.domain.usecase.LiveMesh
import app.kite.probe.domain.usecase.MeshGeometry
import app.kite.probe.domain.usecase.MeshMoment
import app.kite.probe.domain.usecase.MeshStore
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.SplatCloud
import app.kite.probe.domain.usecase.SplatNear
import app.kite.probe.domain.usecase.SplatStore
import app.kite.probe.domain.usecase.SurroundShape
import app.kite.probe.domain.usecase.ViewBudget
import app.kite.probe.domain.usecase.WorldWindow
import app.kite.probe.drive.CameraHub
import app.kite.probe.footage.DepthModel
import app.kite.probe.footage.ShapeWorker
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.PI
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

    /** Why the GPU view stopped, for the page (D102: a silent fall back looked like "no 3D world"). */
    var failWhy by mutableStateOf<String?>(null)
        private set

    internal fun fail(why: String) {
        AppLog.i("reality", "GPU reality view off, showing the plain video: $why")
        Handler(Looper.getMainLooper()).post { failWhy = why; failed = true }
    }
}

/** Where the car is now, from the footage track (metres, heading in degrees clockwise). */
class RealityPose {
    @Volatile var x = 0f
    @Volatile var y = 0f
    @Volatile var heading = 0f
    @Volatile var timeSec = 0f
    @Volatile var set = false
    /** Where the viewer looks from the car in the real view (D136): degrees clockwise from ahead, and how wide. */
    @Volatile var lookYaw = 0f
    @Volatile var lookFov = LookAround.FOV_DEG
}

/**
 * Draws the four-camera picture as the real view, the drone view or as recorded; drag to look
 * round. The picture comes from a video ([uri]) or, with none, live from the car's camera.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
internal class RealityVideoView(
    context: Context,
    private val uri: Uri?,
    private val pose: RealityPose,
    private val onPrepared: (Int) -> Unit,
    private val onError: (String) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    @Volatile var drone = true
        set(v) { field = v; thread?.requestRender() }
    /** Without [drone]: one camera of the four-picture frame (its index in [QuadRig.CAMS]), or -1 for all. */
    @Volatile var rawCam = -1
        set(v) { if (field != v) { field = v; thread?.requestRender() } }
    /** With [drone]: the real view (D136), looking out from the car, not the car from outside. */
    @Volatile var real = true
        set(v) { field = v; thread?.requestRender() }
    private var turning: ValueAnimator? = null
    /** The surround bowl (D129) as the drone view; false: the measured 3D world (splats, mesh, walls). */
    @Volatile var bowl = true
        set(v) { field = v; thread?.requestRender() }
    @Volatile var orbitDeg = 0f
    /** Height of the controls lying over the picture's lower edge, view pixels (full screen). */
    @Volatile var bottomInset = 0
        set(v) { field = v; thread?.requestRender() }
    /** Width of the controls lying over the picture's left edge, view pixels (Home). */
    @Volatile var leftInset = 0
        set(v) { if (field != v) { field = v; thread?.requestRender() } }
    /** The cameras as recorded fill the view, edges cut off, instead of fitting inside it (Home). */
    @Volatile var fill = false
        set(v) { if (field != v) { field = v; thread?.requestRender() } }
    @Volatile var zoom = DEFAULT_ZOOM
    @Volatile var carColor = app.kite.probe.domain.usecase.CarPaint.DEFAULT
        set(v) { field = v; thread?.requestRender() }
    private val outline = ByteArray(FootageMotion.W * FootageMotion.H).also { QuadRig.maskBody(it, FootageMotion.W, FootageMotion.H) }
    @Volatile private var mask: ByteArray? = outline
    @Volatile private var world: KWorld.World? = null
    @Volatile private var splats: SplatCloud? = null
    @Volatile private var splatStore: SplatStore? = null
    @Volatile private var meshStore: MeshStore? = null
    /** The owner's dots (D168), given by the reality view; null is the app's own placing. */
    @Volatile private var align: ManualAlign.Rig? = null

    private var thread: RealityThread? = null
    private var player: MediaPlayer? = null
    private var live: CameraHub.Target? = null
    // The player is made again whenever the picture's surface is (the app left and come back to).
    // Until it is prepared, calls on it are errors (-38, and it stops for good), so what was asked is kept
    // here and done once it is ready: where to be, and whether to play.
    private var prepared = false
    private var wantPlay = false
    private var lastPos = 0
    private val main = Handler(Looper.getMainLooper())

    init {
        surfaceTextureListener = this
        isOpaque = true
        contentDescription = "Reality view of the 360° video. Drag to look round."
        var lx = 0f; var ly = 0f
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; turning?.cancel(); parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> {
                    if (real) {
                        // The picture follows the finger; up comes closer, down sees wider.
                        pose.lookYaw = (pose.lookYaw - (e.x - lx) / width.coerceAtLeast(1) * pose.lookFov) % 360f
                        pose.lookFov = (pose.lookFov + (e.y - ly) / height.coerceAtLeast(1) * 60f).coerceIn(LookAround.MIN_FOV_DEG, LookAround.MAX_FOV_DEG)
                    } else {
                        orbitDeg -= (e.x - lx) / width.coerceAtLeast(1) * 220f
                        zoom = (zoom + (e.y - ly) / height.coerceAtLeast(1) * 0.8f).coerceIn(0.3f, 0.86f)
                    }
                    lx = e.x; ly = e.y
                    thread?.requestRender()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            true
        }
    }

    /** Places the cameras by the owner's dots (D168), or with [rig] null as the app does itself. */
    fun setAlignment(rig: ManualAlign.Rig?) {
        align = rig
        thread?.align = rig
        thread?.requestRender()
    }

    /** Turns the real view to [yaw] degrees clockwise from ahead, the short way round. */
    fun lookTo(yaw: Float) {
        turning?.cancel()
        val from = pose.lookYaw
        val by = ((yaw - from) % 360f + 540f) % 360f - 180f
        turning = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TURN_MS
            addUpdateListener {
                pose.lookYaw = from + by * it.animatedFraction
                thread?.requestRender()
            }
            start()
        }
    }

    /** Our car's pixels; until the video has been read, the rig's outline alone. */
    fun setMask(m: ByteArray?) {
        mask = m ?: outline
        thread?.mask = mask
    }

    /** The measured world of this video (D93), once built: its things and road fill the view. */
    fun setWorld(w: KWorld.World?) {
        world = w
        thread?.world = w
    }

    /** The splats of this video (D95): its store, and while its world is built those being built. Drawn as they come. */
    fun setSplats(store: SplatStore?, live: SplatCloud?) {
        splatStore = store; splats = live
        thread?.splatStore = store; thread?.splats = live
    }

    /** The live mesh moments of this video (D108): drawn from the moment being watched. */
    fun setMesh(store: MeshStore?) {
        meshStore = store
        thread?.meshStore = store
    }

    fun isPlaying(): Boolean = if (uri == null) true else if (prepared) runCatching { player?.isPlaying }.getOrNull() ?: false else wantPlay
    fun position(): Int = if (prepared) runCatching { player?.currentPosition }.getOrNull()?.also { lastPos = it } ?: lastPos else lastPos
    fun play() {
        wantPlay = true
        if (prepared) runCatching { player?.start() }
    }
    fun pause() {
        wantPlay = false
        if (prepared && isPlaying()) runCatching { player?.pause() }
    }

    fun seekTo(ms: Int, exact: Boolean = false) {
        lastPos = ms
        val mp = player ?: return
        if (!prepared) return
        runCatching { if (exact) mp.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) else mp.seekTo(ms) }
            .onFailure { runCatching { mp.seekTo(ms) } }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread = RealityThread(st, w, h, this, pose, live = uri == null) { drawing, surface ->
            // A thread that was stopped meanwhile must not get the camera or the player.
            main.post { if (thread === drawing) { if (uri == null) startLive(surface) else startPlayer(surface) } }
        }
            .also { it.mask = mask; it.world = world; it.splats = splats; it.splatStore = splatStore; it.meshStore = meshStore; it.align = align; it.start() }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread?.resize(w, h)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        lastPos = position()
        wantPlay = isPlaying()
        prepared = false
        runCatching { player?.release() }
        player = null
        // The camera lets go of the surface before the drawing thread frees it.
        live?.let(CameraHub::detach)
        live = null
        val free = thread?.finish() ?: true
        thread = null
        // Still drawing after the wait: the thread frees the surface itself when it is done.
        return free
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    private fun startLive(surface: Surface) {
        if (thread == null || live != null) return
        live = CameraHub.attach(context, surface, recording = false)
    }

    private fun startPlayer(surface: Surface) {
        val uri = uri ?: return
        if (thread == null) return
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setSurface(surface)
            mp.setDataSource(context, uri)
            mp.isLooping = false
            mp.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                prepared = true
                onPrepared(it.duration)
                runCatching { it.seekTo(lastPos.coerceAtLeast(1).toLong(), MediaPlayer.SEEK_CLOSEST) }
                if (wantPlay) runCatching { it.start() }
            }
            mp.setOnErrorListener { _, what, extra ->
                AppLog.i("reality", "Video player error $what/$extra")
                // -38 is a call at the wrong moment, not a video this device cannot play.
                if (what != INVALID_CALL) onError("This device cannot play this video ($what).")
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
        /** A turn to a named way in the real view. */
        private const val TURN_MS = 350L
        /** MediaPlayer's "called at the wrong moment" (INVALID_OPERATION). */
        private const val INVALID_CALL = -38
    }
}

/**
 * The camera part of the views' shader, for the other drawing of the same cameras (the alignment
 * editor, AlignRender): one lens model and one camera placing for both.
 */
internal object CameraShader {
    /** GLSL ES 3.00: the camera uniforms, see(), lens() and look(). Its uBend is [upload]ed; uBent 1 when it holds a bend. */
    val source: String get() = RealityThread.CAMS
    /** GLSL: stitched(), what the 3D views show at a point of their surface; after [source]. */
    val stitch: String get() = RealityThread.STITCH
    /** GLSL: the pass that matches the four cameras' colours into a 4×2 texture, grade()'s uStats (D165). After [source]. */
    val matching: String get() = "out vec4 o;\nconst vec3 LUM = vec3(0.299, 0.587, 0.114);\n" + RealityThread.STAT_FS
    /** GLSL: the pass that measures what is left between the cameras along each seam into a 4×[SEAM_BINS] texture, stitch's uSeam (D190). After [source] and a bowlH(). */
    val evening: String get() = "out vec4 o;\nconst vec3 LUM = vec3(0.299, 0.587, 0.114);\n" + RealityThread.SEAM_FS
    /**
     * Runs [matching]'s pass: each of its 4×2 cells is its own drawing, told which it is by
     * uniforms. A shader that picks a camera from gl_FragCoord asks neighbouring pixels for
     * different cameras, and some graphics libraries (the CI emulator's) then give them all the
     * same one: nothing was matched there (D191).
     */
    fun match(program: Int, draw: () -> Unit) {
        val camera = GLES30.glGetUniformLocation(program, "uStatCam")
        val row = GLES30.glGetUniformLocation(program, "uStatRow")
        for (y in 0..1) {
            for (x in 0..3) {
                GLES30.glViewport(x, y, 1, 1)
                GLES30.glUniform1i(camera, x)
                GLES30.glUniform1i(row, y)
                draw()
            }
        }
    }

    /** Runs [evening]'s pass, one corner (a column) a drawing, for the same reason. */
    fun even(program: Int, draw: () -> Unit) {
        val corner = GLES30.glGetUniformLocation(program, "uSeamCorner")
        for (k in 0..3) {
            GLES30.glViewport(k, 0, 1, SEAM_BINS)
            GLES30.glUniform1i(corner, k)
            draw()
        }
    }
    /** Where the seam runs, as a share of its range, and the heights the surround fades into the sky between. */
    const val SEAM_AT = RealityThread.SEAM_AT
    const val SEAM_BINS = RealityThread.SEAM_BINS
    const val BOWL_SOFT_M = RealityThread.BOWL_SOFT_M
    const val BOWL_TOP_M = RealityThread.BOWL_TOP_M
    /** uCamA: each camera's quarter of the frame and its lens centre. */
    val lensA = FloatArray(16)
    /** uCamB: focal length and position. */
    val lensB = FloatArray(16)

    // The added dots' bend (D175), uBend: one band of PinWarp's grid a camera, x and y in half floats.
    private val bendData = java.nio.ByteBuffer.allocateDirect(QuadRig.CAMS.size * PinWarp.FLOATS * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()

    /** Makes the bound 2D texture ready for [upload]. */
    fun storage() {
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG16F, PinWarp.COLS, PinWarp.ROWS * QuadRig.CAMS.size, 0, GLES30.GL_RG, GLES30.GL_FLOAT, null)
    }

    /** Puts a rig's bend into the bound 2D texture. Both GL threads use the one buffer. */
    @Synchronized
    fun upload(bend: FloatArray) {
        bendData.position(0)
        bendData.put(bend)
        bendData.position(0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, PinWarp.COLS, PinWarp.ROWS * QuadRig.CAMS.size, GLES30.GL_RG, GLES30.GL_FLOAT, bendData)
    }

    init {
        QuadRig.CAMS.forEachIndexed { i, c ->
            lensA[i * 4] = c.offX; lensA[i * 4 + 1] = c.offY; lensA[i * 4 + 2] = c.cx; lensA[i * 4 + 3] = c.cy
            lensB[i * 4] = c.f; lensB[i * 4 + 1] = c.px; lensB[i * 4 + 2] = c.py; lensB[i * 4 + 3] = c.pz
        }
    }
}

/** EGL thread: video texture in, drone view out. Draws when a video frame comes or the view moves. */
private class RealityThread(
    private val output: SurfaceTexture,
    private var width: Int,
    private var height: Int,
    private val view: RealityVideoView,
    private val pose: RealityPose,
    /** Frames come from the camera, which draws at the size it is given. */
    private val live: Boolean,
    private val onVideoSurface: (RealityThread, Surface) -> Unit,
) : Thread("reality-gl") {
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var dirty = true
    private var resized = true
    private var exit = false
    private var done = false
    private var releaseSurface = false
    private val frames = AtomicInteger(0)
    @Volatile var mask: ByteArray? = null
    private var maskUploaded: ByteArray? = null
    /** The owner's dots (D168), and the placing the remembered layers were drawn with. */
    @Volatile var align: ManualAlign.Rig? = null
    private var alignDrawn: ManualAlign.Rig? = null
    /** The measured world (D93) and what of it is uploaded: its things (height, side colour) and road colours, on the memory grid's square at 10 cm. */
    @Volatile var world: KWorld.World? = null
    private var worldUp: KWorld.World? = null
    /** This video's splats (D95): the stored chunks, and those still being built; null before. */
    @Volatile var splatStore: SplatStore? = null
    @Volatile var splats: SplatCloud? = null
    private var splatVao = 0; private var splatVbo = 0; private var splatGlMade = false
    private var splatCount = 0
    /** Share of the picked splats drawn (the nearest first): lowered on a GPU too slow for all of them. */
    @Volatile private var splatShare = 1f
    /** The splats drawn this frame: the nearest [splatShare] of those picked. */
    private val splatDrawn get() = (splatCount * splatShare).toInt()
    private var occlTex = 0; private var occlFbo = 0; private var occlReady = false; private var occlOk = false
    private var pointMax = 1f
    // The near splats are picked off this thread (they come from a file): one pick at a time,
    // into one buffer that this thread takes over when it is ready.
    private val splatWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "kite-splat-pick") }
    private val picking = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var picked: ByteBuffer? = null
    @Volatile private var pickedCount = 0
    private var pickBuf: ByteBuffer? = null
    private var pickOrder = IntArray(64)
    private var pickX = Float.NaN; private var pickY = Float.NaN; private var pickAt = 0L
    private var pickStore: SplatStore? = null; private var pickCloud: SplatCloud? = null
    private var pickVersion = -1L
    private var pickFailed = false
    /** The live mesh (D108): the moment's surfaces, built off this thread into [meshVerts] / [meshIdx], then uploaded whole. */
    @Volatile var meshStore: MeshStore? = null
    private var meshVao = 0; private var meshVbo = 0; private var meshIbo = 0
    private var meshCount = 0
    private var meshShown = -1; private var meshShownStore: MeshStore? = null
    private val meshWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "kite-mesh") }
    private val meshBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var meshReady = false
    @Volatile private var meshReadyIdx = 0
    private var meshFailed = false
    private val meshGeo by lazy { MeshGeometry() }
    private val meshMoment = MeshMoment()
    private val meshVerts: FloatBuffer = ByteBuffer.allocateDirect(LiveMesh.MAX_VERTS * LiveMesh.VERT_FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val meshIdx: IntBuffer = ByteBuffer.allocateDirect(LiveMesh.MAX_INDICES * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    // The drawn scene and the splats' sums, at the drawing size, sharing one depth buffer (D95).
    private var sceneTex = 0; private var accTex = 0; private var depthRb = 0
    private var sceneFbo = 0; private var accFbo = 0
    private var sceneW = 0; private var sceneH = 0
    /** Gain of one splat's weight: 1 with half-float sums, less in 8 bits so a few layers fit. */
    private var accGain = 1f
    /** The drone camera of this frame: eye, forward, right (x, y), up, half sizes. */
    private val cam = FloatArray(13)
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
    private var bendTex = 0
    private var scratchTex = 0; private var scratchFbo = 0
    /** The ground seen so far (colour, and how much detail it was seen in), 5 cm a texel. */
    private val mem = Grid(MEM, RES)
    /** Signs of things standing on the ground (r: still things, g: things that move), 20 cm a texel. */
    private val occ = Grid(OCC, OCC_RES)
    // Per-camera picture statistics (4×2) and the wall memory, each in two that take turns.
    private val statTex = IntArray(2); private val statFbo = IntArray(2)
    private val seamTex = IntArray(2); private val seamFbo = IntArray(2)
    private var curSeam = 0
    // The surround surface's measured shape (D131): one flat view at a time to the depth model.
    private var shapeTex = 0; private var shapeFbo = 0
    private var profileTex = 0
    private var shapeWorker: ShapeWorker? = null
    private val shape = SurroundShape()
    private val shapeTarget = FloatArray(2 * SurroundShape.BINS)
    private val shapeShown = FloatArray(2 * SurroundShape.BINS)
    private val profileBuf = ByteBuffer.allocateDirect(4 * SurroundShape.BINS).order(ByteOrder.nativeOrder())
    private val shapeOrder = ViewBudget().order
    private val shapeViewSec = FloatArray(DepthViews.ALL.size) { Float.NaN }
    private var shapeNext = 0
    private var shapeSec = -10f
    private var shapeDrawn = 0L
    private var shapeOn = false
    private var frameSeen = false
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
    private lateinit var carProg: Prog
    private var carVao = 0
    private var carCount = 0
    private var carMaskTex = 0
    private lateinit var sideProg: Prog
    private lateinit var realProg: Prog
    private var stale = false
    private val lookAxes = FloatArray(9)
    private val lookHalf = FloatArray(2)
    private val lookCams = FloatArray(4)
    private val closeLeft = CloseSide(-1)
    private val closeRight = CloseSide(1)
    private lateinit var splatProg: Prog
    private lateinit var composeProg: Prog
    private lateinit var meshProg: Prog
    private lateinit var overProg: Prog
    private lateinit var occlProg: Prog
    private lateinit var memProg: Prog
    private lateinit var rawProg: Prog
    private lateinit var statProg: Prog
    private lateinit var seamProg: Prog
    private lateinit var shapeProg: Prog
    private lateinit var envProg: Prog
    private lateinit var occProg: Prog
    private lateinit var obsProg: Prog
    private lateinit var wallProg: Prog
    private lateinit var skyRawProg: Prog
    private lateinit var skyProg: Prog

    private var worldReady = false
    private var lastPoseTime = -1f
    private var memTick = 0

    // Rig uniforms, packed once: the lenses, and the app's own placing.
    private val camA = CameraShader.lensA
    private val camB = CameraShader.lensB
    private val camD = ManualAlign.builtIn().d
    private val camR = ManualAlign.builtIn().r
    private val camU = ManualAlign.builtIn().u

    fun requestRender() = lock.withLock { dirty = true; wake.signalAll() }
    fun resize(w: Int, h: Int) = lock.withLock { width = w; height = h; resized = true; dirty = true; wake.signalAll() }

    /** Stops the thread and waits a little; false when it has not stopped yet, then it releases [output] itself. */
    fun finish(): Boolean {
        lock.withLock { exit = true; wake.signalAll() }
        try { join(2000) } catch (_: InterruptedException) { }
        return lock.withLock {
            if (!done) {
                releaseSurface = true
                AppLog.i("reality", "The camera view is slow to stop")
            }
            done
        }
    }

    override fun run() {
        AppLog.i("draw", "Reality view drawing starts")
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
            if (live) st.setDefaultBufferSize(FRAME_W, FRAME_H)
            st.setOnFrameAvailableListener { frames.incrementAndGet(); requestRender() }
            videoST = st
            val s = Surface(st)
            videoSurface = s
            onVideoSurface(this, s)
            AppLog.i("reality", "GPU reality view ready: ${GLES30.glGetString(GLES30.GL_RENDERER)}")
            // Start a little low; it climbs to full when the GPU keeps up.
            var quality = minOf(0.7f, RealityGl.maxQuality)
            var applied = -1f
            var cost = 0f
            var loggedShare = 1f
            var lastPerfLog = System.nanoTime()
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
                // Slow GPU: draw fewer pixels (down to 40 %), then fewer splats, the farthest first
                // (down to 20 %: their work is per splat, not per pixel); come back up when there is
                // room, splats first.
                val share = splatShare
                if (cost > SLOW_MS && quality > MIN_QUALITY) quality = (quality * 0.85f).coerceAtLeast(MIN_QUALITY)
                else if (cost > SLOW_MS && share > MIN_SPLAT_SHARE && splatCount > 0) splatShare = (share * 0.8f).coerceAtLeast(MIN_SPLAT_SHARE)
                else if (cost in 0.1f..FAST_MS && share < 1f) splatShare = (share * 1.1f).coerceAtMost(1f)
                else if (cost in 0.1f..FAST_MS && quality < RealityGl.maxQuality) quality = (quality * 1.05f).coerceAtMost(RealityGl.maxQuality)
                if (kotlin.math.abs(splatShare - loggedShare) > 0.1f) {
                    AppLog.i("reality", "Splats drawn: ${(splatShare * 100).toInt()} % of $splatCount (frame ${cost.toInt()} ms)")
                    loggedShare = splatShare
                }
                // Now and then, for the field report: how the GPU keeps up.
                val now = System.nanoTime()
                if (now - lastPerfLog > PERF_LOG_NS && cost > 0f) {
                    AppLog.i("reality", "Frame ${cost.toInt()} ms at ${(quality * 100).toInt()} % pixels; splats ${splatDrawn} of $splatCount drawn, occlusion map ${if (occlReady) "on" else "off"}")
                    lastPerfLog = now
                }
                // The picture is drawn at exactly the buffer's size: a small change of quality waits.
                // Drawing at the new size into the old buffer left black bars above and beside it.
                val stepped = kotlin.math.abs(quality - applied) > 0.04f
                val changed = sized || stepped
                if (changed) {
                    if (applied > 0f && stepped) AppLog.i("reality", "Drawing at ${(quality * 100).toInt()} % (frame ${cost.toInt()} ms)")
                    applied = quality
                }
                val qw = (w * applied).toInt().coerceAtLeast(16); val qh = (h * applied).toInt().coerceAtLeast(16)
                if (changed) output.setDefaultBufferSize(qw, qh)
                val t0 = System.nanoTime()
                draw(qw, qh)
                // Wait for the GPU, so the time is real and work never piles up behind the screen.
                GLES30.glFinish()
                if (!EGL14.eglSwapBuffers(display, surface)) {
                    val e = EGL14.eglGetError()
                    if (e == EGL14.EGL_CONTEXT_LOST || e == EGL14.EGL_BAD_SURFACE || e == EGL14.EGL_BAD_NATIVE_WINDOW) return
                }
                // The buffer of this frame may still have had the old size: draw once more, also while paused.
                if (changed) requestRender()
                val ms = (System.nanoTime() - t0) / 1e6f
                cost = if (cost <= 0f) ms else cost * 0.8f + ms * 0.2f
                // Leave the GPU and CPU some breathing room, so the rest of the device stays responsive.
                if (ms > FAST_MS) Thread.sleep((ms * 0.5f).toLong().coerceAtMost(120L))
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            RealityGl.fail("${t.javaClass.simpleName}: ${t.message}")
        } finally {
            splatWorker.shutdownNow()
            meshWorker.shutdownNow()
            shapeWorker?.close()
            runCatching { videoSurface?.release() }
            runCatching { videoST?.release() }
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
            AppLog.i("draw", "Reality view drawing stopped")
            lock.withLock {
                done = true
                if (releaseSurface) output.release()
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
            seamTex[i] = colorTex(4, SEAM_BINS); seamFbo[i] = fbo(seamTex[i])
            clear(seamFbo[i], 0.5f)
            envTex[i] = colorTex(ENV_W, ENV_H); envFbo[i] = fbo(envTex[i]); repeatS(envTex[i])
            obsTex[i] = colorTex(OBS_N, 1); obsFbo[i] = fbo(obsTex[i]); repeatS(obsTex[i])
            skyTex[i] = colorTex(SKY_N, 2); skyFbo[i] = fbo(skyTex[i]); repeatS(skyTex[i])
        }
        keyStatTex = colorTex(4, 2, GLES30.GL_NEAREST); keyStatFbo = fbo(keyStatTex)
        shapeTex = colorTex(DepthViews.W, DepthViews.H, GLES30.GL_NEAREST); shapeFbo = fbo(shapeTex)
        profileTex = colorTex(SurroundShape.BINS, 1); repeatS(profileTex)
        wallTex = colorTex(WALL_N, 1, GLES30.GL_NEAREST); wallFbo = fbo(wallTex)
        skyRawTex = colorTex(SKY_N, 2, GLES30.GL_NEAREST); skyRawFbo = fbo(skyRawTex)
        for (f in skyFbo) clear(f, 0f)

        bendTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bendTex)
        texParams(GLES30.GL_LINEAR)
        CameraShader.storage()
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

        // Splats (D95): a quad's 4 corners, then per splat its place and radius, facing and colour.
        splatVao = gen { GLES30.glGenVertexArrays(1, it, 0) }
        GLES30.glBindVertexArray(splatVao)
        val quadVbo = gen { GLES30.glGenBuffers(1, it, 0) }
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(quad).also { it.position(0) }, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
        splatVbo = gen { GLES30.glGenBuffers(1, it, 0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, splatVbo)
        val b = SplatCloud.BYTES
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, b, 0)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_BYTE, true, b, 16)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_UNSIGNED_BYTE, true, b, 20)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glBindVertexArray(vao)

        // The live mesh (D108): per vertex its place (track frame) and camera; 32-bit indices (D109).
        meshVao = gen { GLES30.glGenVertexArrays(1, it, 0) }
        GLES30.glBindVertexArray(meshVao)
        meshVbo = gen { GLES30.glGenBuffers(1, it, 0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, meshVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, LiveMesh.MAX_VERTS * LiveMesh.VERT_FLOATS * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, LiveMesh.VERT_FLOATS * 4, 0)
        meshIbo = gen { GLES30.glGenBuffers(1, it, 0) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, meshIbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, LiveMesh.MAX_INDICES * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindVertexArray(vao)

        copyProg = Prog(VS100, COPY_FS, es3 = false)
        rawProg = Prog(VS300, RAW_FS)
        droneProg = Prog(VS300, COMMON + DRONE_FS)
        splatProg = Prog(SPLAT_VS, SPLAT_FS)
        composeProg = Prog(VS300, COMPOSE_FS)
        meshProg = Prog(MESH_VS, COMMON + MESH_FS)
        overProg = Prog(VS300, OVER_FS)
        loadCar()
        // The occlusion map (D100): a depth texture alone (sampled as distances, nearest texel).
        // Optional: a GPU that cannot make it still gets the whole view, without the hiding.
        occlTex = gen { GLES30.glGenTextures(1, it, 0) }
        occlOk = runCatching { occlProg = Prog(OCCL_VS, OCCL_FS) }
            .onFailure { AppLog.i("reality", "Occlusion map off: ${it.message}") }.isSuccess
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, occlTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, OCCL_W, OCCL_H, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null)
        texParams(GLES30.GL_NEAREST)
        occlFbo = gen { GLES30.glGenFramebuffers(1, it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, occlFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, occlTex, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (occlOk && st != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            AppLog.i("reality", "Occlusion map off: framebuffer incomplete 0x${Integer.toHexString(st)}")
            occlOk = false
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        // A failed step above must not stop the rest of the setup.
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) Unit
        val ps = FloatArray(2)
        GLES30.glGetFloatv(GLES30.GL_ALIASED_POINT_SIZE_RANGE, ps, 0)
        pointMax = ps[1].coerceAtLeast(1f)
        memProg = Prog(VS300, COMMON + MEM_FS)
        statProg = Prog(VS300, COMMON + STAT_FS)
        seamProg = Prog(VS300, COMMON + SEAM_FS)
        shapeProg = Prog(VS300, SHAPE_VIEW_FS)
        sideProg = Prog(VS300, SIDE_FS)
        realProg = Prog(VS300, REAL_FS)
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
            frameSeen = true
        }
        val m = mask
        if (m != null && m !== maskUploaded && m.size == MASK_W * MASK_H) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            val buf = ByteBuffer.allocateDirect(m.size).put(m).also { it.position(0) }
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, MASK_W, MASK_H, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
            maskUploaded = m
        }

        // Another placing (D168): what was remembered was placed the old way, so it starts again.
        val placing = align
        if (placing !== alignDrawn) {
            alignDrawn = placing
            AppLog.i("reality", if (placing == null) "Cameras placed by the app's own calibration" else "Cameras placed by the owner's dots (${if (placing.fisheye) "fisheye" else "corrected"}${if (placing.bend != null) ", with added and outline dots" else ""})")
            placing?.bend?.let {
                bind2d(TexUnit.BEND, bendTex)
                CameraShader.upload(it)
            }
            statsReady = false
            worldReady = false
            stale = stale || frameSeen
        }

        val px = pose.x; val py = pose.y; val ph = pose.heading; val pt = pose.timeSec
        if (view.drone && view.real) {
            stale = stale || fresh
            // The cameras are matched to each other here too (D165).
            if (fresh) stats(if (statsReady) 0.12f else 1f, placed = false)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            realView(w, h)
            inset(w, h)
            return
        }
        // The splats first: what they hide from each camera is known before anything is painted from the cameras.
        if (view.drone && !view.bowl && pose.set) { uploadSplats(px, py); uploadMesh(pt, px, py) }
        // Without the depth model (D164) the surround keeps its fixed bowl.
        if (DepthModel.ON && view.drone && view.bowl && pose.set && frameSeen) measure(px, py, ph, pt)
        // A frame that came while the real view was shown still has to be taken in by the 3D view.
        if (view.drone && (fresh || stale)) {
            stale = false
            if (pose.set) occlusion(px, py, ph)
            val jump = !worldReady || jumped(pt)
            stats(if (jump || !statsReady) 1f else 0.12f)
            if (view.bowl) seams(if (jump || !statsReady) 1f else 0.06f)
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
            raw(0, 0, w, h, view.rawCam, view.fill)
            return
        }
        if (!view.bowl && splatCount > 0 && pose.set) {
            // With splats: the drone pass into our own framebuffer with its depth, the splats on
            // it, then both to the screen.
            sceneTargets(w, h)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
            GLES30.glViewport(0, 0, w, h)
            GLES30.glClearDepthf(1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glDepthFunc(GLES30.GL_ALWAYS)
            GLES30.glDepthMask(true)
            drone(w, h, px, py, ph, sceneFbo)
            drawSplats(w, h, px, py, ph)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        } else {
            drone(w, h, px, py, ph, 0)
        }
        if (!view.bowl && meshCount > 0 && pose.set) drawMesh(w, h, px, py, ph)
        inset(w, h)
        val pad = (w * 0.012f).toInt()
        if (view.bowl && shapeOn) {
            // Seen from the front, the car's left is on the screen's right.
            val turned = cos(Math.toRadians(view.orbitDeg.toDouble())) < 0.0
            if (showSide(closeLeft, "left", pt)) closeUp(w, h, pad, closeLeft.turn, left = true, atRight = turned)
            if (showSide(closeRight, "right", pt)) closeUp(w, h, pad, closeRight.turn, left = false, atRight = !turned)
        }
    }

    /** The cameras as recorded, small, bottom left; above the controls where they lie over the picture. */
    private fun inset(w: Int, h: Int) {
        val pw = (w * 0.26f).toInt()
        val pad = (w * 0.012f).toInt()
        val lift = view.bottomInset * h / view.height.coerceAtLeast(1)
        val right = view.leftInset * w / view.width.coerceAtLeast(1)
        raw(pad + right, pad + lift, pw, pw * 9 / 16)
    }

    /** Looking out from the car (D136): the cameras' own pictures with the lens's curve taken out. */
    private fun realView(w: Int, h: Int) {
        GLES30.glViewport(0, 0, w, h)
        val yaw = pose.lookYaw
        LookAround.frame(yaw, pose.lookFov, w.toFloat() / h.coerceAtLeast(1), lookAxes, lookHalf)
        LookAround.weights(yaw, lookCams)
        realProg.use()
        rig(realProg, placed = false)
        realProg.vec3("uFw", lookAxes[0], lookAxes[1], lookAxes[2])
        realProg.vec3("uRt", lookAxes[3], lookAxes[4], lookAxes[5])
        realProg.vec3("uUp", lookAxes[6], lookAxes[7], lookAxes[8])
        realProg.vec2("uHalf", lookHalf[0], lookHalf[1])
        realProg.vec4("uMain", lookCams[0], lookCams[1], lookCams[2], lookCams[3])
        tri()
    }

    private fun showSide(side: CloseSide, name: String, pt: Float): Boolean {
        val was = side.shown
        val now = side.update(shapeShown, pt)
        if (now != was) AppLog.i("reality", "Close-up $name ${if (now) "on" else "off"} at $pt s")
        return now
    }

    /**
     * A side camera's own picture, straightened, at that side of the screen (D132): a very near
     * car keeps its true shape there, which no surface round our car can give it.
     */
    private fun closeUp(w: Int, h: Int, pad: Int, turn: Float, left: Boolean, atRight: Boolean) {
        val pw = (w * SIDE_W).toInt()
        val phh = minOf((pw * SIDE_ASPECT).toInt(), h - 2 * pad)
        val x = if (atRight) w - pad - pw else pad
        val y = (h - phh) / 2
        GLES30.glViewport(x, y, pw, phh)
        sideProg.use()
        rig(sideProg, placed = false)
        sideProg.int("uCam", if (left) 2 else 3)
        sideProg.vec4("uPanel", x.toFloat(), y.toFloat(), pw.toFloat(), phh.toFloat())
        // Looking out of that side towards the near thing, as from a window.
        val az = (if (left) -PI.toFloat() / 2f else PI.toFloat() / 2f) + turn
        sideProg.vec3("uSide", sin(az), cos(az), 0f)
        sideProg.vec3("uRight", cos(az), -sin(az), 0f)
        tri()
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

    /** Each camera matched to its neighbours, smoothed over a few frames, for grade() (D165). */
    private fun stats(rate: Float, placed: Boolean = true) {
        val next = 1 - curStat
        target(statFbo[next], 4, 2)
        statProg.use()
        rig(statProg, grade = false, placed = placed)
        statProg.sample("uStatPrev", TexUnit.PREVIOUS, statTex[curStat])
        statProg.float("uStatRate", rate)
        CameraShader.match(statProg.id) { tri() }
        curStat = next
        statsReady = true
        logStats()
    }

    private var statPasses = 0

    /**
     * The first, 10th and 30th colour matching, with what the four pictures hold at their middles,
     * into the log: a black or odd picture on some device then explains itself in the report.
     */
    private fun logStats() {
        statPasses++
        if (statPasses != 1 && statPasses != 10 && statPasses != 30) return
        val px = ByteBuffer.allocateDirect(4 * 8).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, 4, 2, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        val gains = (0 until 4).joinToString(" ") { i -> (0..3).joinToString(",") { k -> "${px.get(16 + i * 4 + k).toInt() and 255}" } }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameFbo)
        val one = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        val middles = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).joinToString(" ") { (x, y) ->
            one.position(0)
            GLES30.glReadPixels(FRAME_W * x / 4, FRAME_H * y / 4, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, one)
            (0..2).joinToString(",") { k -> "${one.get(k).toInt() and 255}" }
        }
        val error = GLES30.glGetError()
        AppLog.i("reality", "Colour matching $statPasses: gains $gains; pictures $middles; gl 0x${Integer.toHexString(error)}")
    }

    /** What is left between the cameras along each corner's seam (D190); the seam itself stays put (D171). */
    private fun seams(rate: Float) {
        val next = 1 - curSeam
        target(seamFbo[next], 4, SEAM_BINS)
        seamProg.use()
        rig(seamProg)
        seamProg.sample("uSeamPrev", TexUnit.PREVIOUS, seamTex[curSeam])
        seamProg.float("uSeamRate", rate)
        setShape(seamProg)
        CameraShader.even(seamProg.id) { tri() }
        curSeam = next
    }

    private fun setShape(p: Prog) {
        p.sample("uProfile", TexUnit.PROFILE, profileTex)
        p.float("uProfileOn", if (view.bowl && shapeOn) 1f else 0f)
    }

    /**
     * The surround surface's shape (D131): takes what the depth model found, hands it the next
     * flat view of this frame, and eases the drawn shape towards what stands round the car now.
     * While paused the views are measured once each.
     */
    private fun measure(px: Float, py: Float, ph: Float, pt: Float) {
        if (pt < shapeSec - 0.25f || pt > shapeSec + 1.5f) {
            // A jump in the video: what was seen is somewhere else.
            shape.clear()
            closeLeft.clear(); closeRight.clear()
            shapeViewSec.fill(Float.NaN)
            shapeOn = false
        }
        shapeSec = pt
        val worker = shapeWorker ?: ShapeWorker(view.context.applicationContext, ::requestRender).also { shapeWorker = it }
        worker.take(shape)
        if (worker.idle()) {
            for (k in shapeOrder.indices) {
                val vi = shapeOrder[(shapeNext + k) % shapeOrder.size]
                if (shapeViewSec[vi] == pt) continue
                shapeView(DepthViews.ALL[vi], worker.rgba)
                worker.submit(vi, px, py, ph, pt)
                shapeViewSec[vi] = pt
                shapeNext = (shapeNext + k + 1) % shapeOrder.size
                break
            }
        }
        shape.profile(px, py, ph, pt, shapeTarget)
        val now = System.nanoTime()
        val dt = (now - shapeDrawn) / 1e9f
        shapeDrawn = now
        val k = if (shapeOn) (dt / (dt + SHAPE_EASE_S)).coerceIn(0f, 1f) else 1f
        var off = 0f
        for (i in shapeShown.indices) {
            shapeShown[i] += k * (shapeTarget[i] - shapeShown[i])
            off = maxOf(off, kotlin.math.abs(shapeTarget[i] - shapeShown[i]))
        }
        shapeOn = true
        profileBuf.clear()
        for (i in 0 until SurroundShape.BINS) {
            profileBuf.put((shapeShown[2 * i] / SurroundShape.PROFILE_M * 255f + 0.5f).toInt().coerceIn(0, 255).toByte())
            profileBuf.put((shapeShown[2 * i + 1] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte())
            profileBuf.put(0).put(-1)
        }
        profileBuf.position(0)
        bind2d(TexUnit.PROFILE, profileTex)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, SurroundShape.BINS, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, profileBuf)
        // Keep drawing until the shape has arrived, also while the video stands still.
        if (off > 0.05f) requestRender()
    }

    /** Flat view [v] of the current frame into [out] (W × H RGBA, top row first). */
    private fun shapeView(v: DepthView, out: ByteBuffer) {
        target(shapeFbo, DepthViews.W, DepthViews.H)
        shapeProg.use()
        rig(shapeProg, grade = false, placed = false)
        shapeProg.int("uCam", v.camIndex)
        shapeProg.vec3("uD", v.d[0], v.d[1], v.d[2])
        shapeProg.vec3("uR", v.r[0], v.r[1], v.r[2])
        shapeProg.vec3("uU", v.u[0], v.u[1], v.u[2])
        shapeProg.vec3("uView", DepthViews.W / 2f, DepthViews.H / 2f, v.fx)
        tri()
        out.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, DepthViews.W, DepthViews.H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, out)
        out.position(0)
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
        occProg.sample("uOccPrev", TexUnit.PREVIOUS, occ.tex[occ.cur])
        occProg.sample("uKey", TexUnit.KEY, keyTex)
        occProg.sample("uKeyStats", TexUnit.KEY_STATS, keyStatTex)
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
        obsProg.sample("uOcc", TexUnit.OCC, occ.tex[occ.cur])
        obsProg.vec4("uOccRect", occ.x0, occ.y0, occ.size, OCC.toFloat())
        obsProg.sample("uWorldH", TexUnit.WORLD_H, worldHTex)
        obsProg.vec4("uMemRect", mem.x0, mem.y0, mem.size, 1f)
        obsProg.float("uWorldOn", if (worldUp != null) 1f else 0f)
        obsProg.sample("uObsPrev", TexUnit.PREVIOUS, obsTex[curObs])
        obsProg.float("uObsReset", if (reset) 1f else 0f)
        tri()
        curObs = next
    }

    /** The walls round the car as a map: the ground is free up to them (D92). */
    private fun walls() {
        target(wallFbo, WALL_N, 1)
        wallProg.use()
        wallProg.sample("uObs", TexUnit.OBS, obsTex[curObs])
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
        envProg.sample("uEnvPrev", TexUnit.PREVIOUS, envTex[curEnv])
        envProg.float("uEnvReset", if (reset) 1f else 0f)
        tri()
        curEnv = next
    }

    /** The sky from the front and rear cameras: colour round the horizon and overhead (D92). */
    private fun sky(reset: Boolean) {
        target(skyRawFbo, SKY_N, 2)
        skyRawProg.use()
        rig(skyRawProg, placed = false)
        tri()
        val next = 1 - curSky
        target(skyFbo[next], SKY_N, 2)
        skyProg.use()
        skyProg.sample("uSkyRaw", TexUnit.PREVIOUS, skyRawTex)
        skyProg.sample("uSkyPrev", TexUnit.SKY_PREVIOUS, skyTex[curSky])
        skyProg.float("uSkyRate", if (reset) 1f else 0.15f)
        tri()
        curSky = next
    }

    private fun raw(x: Int, y: Int, w: Int, h: Int, cam: Int = -1, fill: Boolean = false) {
        // Keep 16:9: inside the area, or over all of it with the edges cut off.
        var vw = w; var vh = w * 9 / 16
        if (if (fill) vh < h else vh > h) { vh = h; vw = h * 16 / 9 }
        GLES30.glViewport(x + (w - vw) / 2, y + (h - vh) / 2, vw, vh)
        rawProg.use()
        rawProg.sample("uFrame", TexUnit.FRAME, frameTex)
        // The texture's v goes up, the camera's corner is counted from the top.
        val c = QuadRig.CAMS.getOrNull(cam)
        if (c == null) {
            rawProg.vec4("uCrop", 0f, 0f, 1f, 1f)
        } else {
            rawProg.vec4(
                "uCrop", c.offX / QuadRig.FRAME_W, 1f - (c.offY + QuadRig.QUARTER_H) / QuadRig.FRAME_H,
                QuadRig.QUARTER_W / QuadRig.FRAME_W, QuadRig.QUARTER_H / QuadRig.FRAME_H,
            )
        }
        tri()
    }

    /**
     * The cameras for [p]. [placed]: follow the owner's dots (D168) where they are on. Not for
     * a camera's own picture (real view, side close-up, depth views) nor the sky, which place
     * nothing on the road.
     */
    private fun rig(p: Prog, grade: Boolean = true, placed: Boolean = true) {
        val own = if (placed) alignDrawn else null
        GLES30.glUniform4fv(p.loc("uCamA"), 4, camA, 0)
        GLES30.glUniform4fv(p.loc("uCamB"), 4, camB, 0)
        GLES30.glUniform3fv(p.loc("uCamD"), 4, own?.d ?: camD, 0)
        GLES30.glUniform3fv(p.loc("uCamR"), 4, own?.r ?: camR, 0)
        GLES30.glUniform3fv(p.loc("uCamU"), 4, own?.u ?: camU, 0)
        val flat = own?.takeIf { it.fisheye }
        p.float("uFlat", if (flat != null) 1f else 0f)
        // Row by row, as ManualAlign writes them.
        if (flat != null) GLES30.glUniformMatrix3fv(p.loc("uRaw"), 4, true, flat.raw, 0)
        p.sample("uBend", TexUnit.BEND, bendTex)
        p.float("uBent", if (own?.bend != null) 1f else 0f)
        p.float("uHasMask", if (maskUploaded != null) 1f else 0f)
        p.sample("uFrame", TexUnit.FRAME, frameTex)
        p.sample("uMask", TexUnit.MASK, maskTex)
        p.sample("uStats", TexUnit.STATS, statTex[curStat])
        p.float("uGrade", if (grade && statsReady) 1f else 0f)
        p.sample("uEnv", TexUnit.ENV, envTex[curEnv])
        p.sample("uWalls", TexUnit.WALLS, wallTex)
        p.sample("uSky", TexUnit.SKY, skyTex[curSky])
        p.sample("uOccl", TexUnit.OCCL, occlTex)
        p.float("uOcclOn", if (occlReady) 1f else 0f)
    }

    private fun setPose(p: Prog, px: Float, py: Float, ph: Float) {
        val hr = Math.toRadians(ph.toDouble())
        p.vec4("uPose", px, py, cos(hr).toFloat(), sin(hr).toFloat())
    }

    /** The drone camera's picture into framebuffer [target] (0 = the screen). */
    private fun drone(w: Int, h: Int, px: Float, py: Float, ph: Float, target: Int) {
        val k = view.zoom
        val a = Math.toRadians(view.orbitDeg.toDouble())
        val sa = sin(a).toFloat(); val ca = cos(a).toFloat()
        val ex = -sa * QuadRig.ORBIT_A * k; val ey = -ca * QuadRig.ORBIT_B * k; val ez = 1.6f + 6.4f * k
        // An upright screen (D130): a narrower lens, looking a little more down, or half of it is
        // empty sky and the bottom is the far ground behind the car.
        val upright = h > w
        val tx = sa * 2.8f; val ty = ca * 2.8f; val tz = if (upright) -1.2f else 0f
        var fx = tx - ex; var fy = ty - ey; var fz = tz - ez
        val fl = kotlin.math.sqrt(fx * fx + fy * fy + fz * fz); fx /= fl; fy /= fl; fz /= fl
        // right = fw × z, up = right × fw
        var rx = fy; var ry = -fx; val rl = kotlin.math.sqrt(rx * rx + ry * ry); rx /= rl; ry /= rl
        val ux = ry * fz; val uy = -rx * fz; val uz = rx * fy - ry * fx
        val halfX = tan(Math.toRadians(if (upright) 28.0 else 34.0)).toFloat()
        val halfY = halfX * h / w.coerceAtLeast(1)

        cam[0] = ex; cam[1] = ey; cam[2] = ez; cam[3] = fx; cam[4] = fy; cam[5] = fz
        cam[6] = rx; cam[7] = ry; cam[8] = ux; cam[9] = uy; cam[10] = uz; cam[11] = halfX; cam[12] = halfY
        droneProg.use()
        rig(droneProg)
        droneProg.vec3("uEye", ex, ey, ez)
        droneProg.vec3("uFw", fx, fy, fz)
        droneProg.vec3("uRt", rx, ry, 0f)
        droneProg.vec3("uUp", ux, uy, uz)
        droneProg.vec2("uHalf", halfX, halfY)
        setPose(droneProg, px, py, ph)
        droneProg.vec4("uMemRect", mem.x0, mem.y0, mem.size, if (worldReady) 1f else 0f)
        droneProg.sample("uMemory", TexUnit.MEMORY, mem.tex[mem.cur])
        droneProg.sample("uWorldG", TexUnit.WORLD_G, worldGTex)
        droneProg.float("uWorldOn", if (worldUp != null) 1f else 0f)
        droneProg.float("uSplatsOn", if (target != 0) 1f else 0f)
        droneProg.float("uBowl", if (view.bowl) 1f else 0f)
        droneProg.sample("uSeam", TexUnit.SEAM, seamTex[curSeam])
        setShape(droneProg)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, w, h)
        tri()
        car(target)
    }

    /**
     * Our car over the drone picture (D158): the same 3D model as the map view, painted in the
     * owner's colour, at the depth a drone pass surface would have, so splats meet it properly.
     */
    private fun car(target: Int) {
        if (carCount == 0) return
        if (target == 0) {
            // The screen's own depth buffer, only for the car's parts hiding each other.
            GLES30.glClearDepthf(1f)
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        }
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glDepthMask(true)
        carProg.use()
        rig(carProg)
        carProg.vec3("uEye", cam[0], cam[1], cam[2])
        carProg.vec3("uFw", cam[3], cam[4], cam[5])
        carProg.vec3("uRt", cam[6], cam[7], 0f)
        carProg.vec3("uUp", cam[8], cam[9], cam[10])
        carProg.vec2("uHalf", cam[11], cam[12])
        val c = view.carColor
        carProg.vec3("uCarColor", ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)
        carProg.sample("uCarMask", TexUnit.CAR_MASK, carMaskTex)
        GLES30.glBindVertexArray(carVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, carCount)
        GLES30.glBindVertexArray(vao)
        if (target == 0) GLES30.glDisable(GLES30.GL_DEPTH_TEST) else GLES30.glDepthFunc(GLES30.GL_ALWAYS)
    }

    /** The car's triangles and mask onto the GPU; without them the views still draw, with no car. */
    private fun loadCar() {
        carCount = 0
        runCatching {
            carProg = Prog(CAR_VS, COMMON + CAR_FS)
            val assets = view.context.assets
            val v = CarModel.decode(assets.open(CarModel.ASSET).use { it.readBytes() })
            val buf = java.nio.ByteBuffer.allocateDirect(v.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
            buf.put(v).position(0)
            carVao = gen { GLES30.glGenVertexArrays(1, it, 0) }
            GLES30.glBindVertexArray(carVao)
            val vbo = gen { GLES30.glGenBuffers(1, it, 0) }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, v.size * 4, buf, GLES30.GL_STATIC_DRAW)
            var offset = 0
            intArrayOf(3, 3, 2, 1, 1).forEachIndexed { at, size ->
                GLES30.glEnableVertexAttribArray(at)
                GLES30.glVertexAttribPointer(at, size, GLES30.GL_FLOAT, false, MeshBuilder.STRIDE * 4, offset)
                offset += size * 4
            }
            GLES30.glBindVertexArray(0)
            carMaskTex = gen { GLES30.glGenTextures(1, it, 0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, carMaskTex)
            texParams(GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            val picture = assets.open(CarModel.MASK).use { android.graphics.BitmapFactory.decodeStream(it) } ?: error("no car mask")
            android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, picture, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            picture.recycle()
            carCount = v.size / MeshBuilder.STRIDE
        }.onFailure { AppLog.i("reality", "Car model off: ${it.message}") }
    }

    /**
     * The splats near the car to the GPU (D95). A pick ([SplatNear]) starts off this thread when
     * the car has moved [SPLAT_REPICK_M] since the last one, or the store or the live set has
     * grown (at most every [SPLAT_REPICK_MS]), or another video's splats came; its result goes
     * up here, whole, when it is ready.
     */
    private fun uploadSplats(px: Float, py: Float) {
        val store = splatStore; val cloud = splats
        if (store == null && cloud == null) { splatCount = 0; pickStore = null; pickCloud = null; return }
        picked?.let { buf ->
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, splatVbo)
            if (!splatGlMade) {
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, SPLAT_GPU * SplatCloud.BYTES, null, GLES30.GL_DYNAMIC_DRAW)
                splatGlMade = true
            }
            val n = pickedCount
            buf.position(0)
            if (n > 0) GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, n * SplatCloud.BYTES, buf)
            splatCount = n
            picked = null
        }
        if (picking.get() || picked != null) return
        val now = System.nanoTime()
        val version = (store?.version ?: 0L) * 1_000_003L + (cloud?.version ?: 0L)
        val other = store !== pickStore || cloud !== pickCloud
        val moved = pickX.isNaN() || kotlin.math.hypot(px - pickX, py - pickY) > SPLAT_REPICK_M
        val grown = version != pickVersion && now - pickAt > SPLAT_REPICK_MS * 1_000_000L
        if (!other && !moved && !grown) return
        pickStore = store; pickCloud = cloud; pickVersion = version; pickX = px; pickY = py; pickAt = now
        val buf = pickBuf ?: ByteBuffer.allocateDirect(SPLAT_GPU * SplatCloud.BYTES).order(ByteOrder.nativeOrder()).also { pickBuf = it }
        picking.set(true)
        splatWorker.execute {
            try {
                val (n, ord) = SplatNear.gather(store, cloud, px, py, SPLAT_NEAR_M, SPLAT_GPU, buf, pickOrder)
                pickOrder = ord
                pickedCount = n
                picked = buf
            } catch (e: Exception) {
                if (!pickFailed) AppLog.i("reality", "Splats not read: ${e.javaClass.simpleName}: ${e.message}")
                pickFailed = true
            } finally {
                picking.set(false)
                requestRender()
            }
        }
    }

    /**
     * The live mesh moment to draw (D108): the latest one built at or before the video time near
     * the car. Read and built off this thread when it changes; the result goes up here, whole.
     */
    private fun uploadMesh(t: Float, px: Float, py: Float) {
        if (meshReady) {
            meshVerts.position(0); meshIdx.position(0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, meshVbo)
            if (meshGeo.vertices > 0) GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, meshGeo.vertices * LiveMesh.VERT_FLOATS * 4, meshVerts)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindVertexArray(meshVao)
            if (meshReadyIdx > 0) GLES30.glBufferSubData(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0, meshReadyIdx * 4, meshIdx)
            GLES30.glBindVertexArray(vao)
            meshCount = meshReadyIdx
            meshReady = false
        }
        val store = meshStore
        if (store == null) { meshCount = 0; meshShown = -1; meshShownStore = null; return }
        if (meshBusy.get() || meshReady) return
        val i = store.find(t, px, py, MESH_NEAR_M)
        if (i < 0) { meshCount = 0; meshShown = -1; return }
        if (i == meshShown && store === meshShownStore) return
        meshShown = i; meshShownStore = store
        meshBusy.set(true)
        meshWorker.execute {
            try {
                store.read(i, meshMoment)
                meshReadyIdx = meshGeo.build(meshMoment, meshVerts, meshIdx)
                meshReady = true
            } catch (e: Exception) {
                if (!meshFailed) AppLog.i("reality", "Live mesh not read: ${e.javaClass.simpleName}: ${e.message}")
                meshFailed = true
            } finally {
                meshBusy.set(false)
                requestRender()
            }
        }
    }

    /**
     * The live mesh (D108) over the picture: drawn with its own depth into the scene buffer
     * (cleared to see-through), painted from the cameras now, then laid over the screen.
     */
    private fun drawMesh(w: Int, h: Int, px: Float, py: Float, ph: Float) {
        sceneTargets(w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sceneFbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClearDepthf(1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glDepthMask(true)
        meshProg.use()
        rig(meshProg)
        setPose(meshProg, px, py, ph)
        meshProg.vec3("uEye", cam[0], cam[1], cam[2])
        meshProg.vec3("uFw", cam[3], cam[4], cam[5])
        meshProg.vec3("uRt", cam[6], cam[7], 0f)
        meshProg.vec3("uUp", cam[8], cam[9], cam[10])
        meshProg.vec2("uHalf", cam[11], cam[12])
        GLES30.glBindVertexArray(meshVao)
        meshProg.float("uPass", 0f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, meshCount, GLES30.GL_UNSIGNED_INT, 0)
        // The fading edges over the solid part (premultiplied), behind it hidden, not writing depth.
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        meshProg.float("uPass", 1f)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, meshCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        overProg.use()
        overProg.sample("uScene", TexUnit.SCENE, sceneTex)
        tri()
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /**
     * The scene's framebuffers at the drawing size, made again when it changes: the picture
     * (RGBA8), the splats' sums (half floats where the GPU can draw into them, else 8 bits with a
     * smaller gain), and one depth buffer for both.
     */
    private fun sceneTargets(w: Int, h: Int) {
        if (w == sceneW && h == sceneH && sceneFbo != 0) return
        if (sceneFbo != 0) {
            GLES30.glDeleteFramebuffers(2, intArrayOf(sceneFbo, accFbo), 0)
            GLES30.glDeleteTextures(2, intArrayOf(sceneTex, accTex), 0)
            GLES30.glDeleteRenderbuffers(1, intArrayOf(depthRb), 0)
        }
        sceneTex = colorTex(w, h, GLES30.GL_NEAREST)
        val half = GLES30.glGetString(GLES30.GL_EXTENSIONS)?.let { "GL_EXT_color_buffer_half_float" in it || "GL_EXT_color_buffer_float" in it } == true
        accTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, accTex)
        texParams(GLES30.GL_NEAREST)
        if (half) GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        accGain = if (half) 1f else 0.25f
        depthRb = gen { GLES30.glGenRenderbuffers(1, it, 0) }
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depthRb)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, w, h)
        sceneFbo = fbo(sceneTex)
        accFbo = fbo(accTex)
        for (f in intArrayOf(sceneFbo, accFbo)) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, depthRb)
            val st = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            check(st == GLES30.GL_FRAMEBUFFER_COMPLETE) { "scene framebuffer incomplete: 0x${Integer.toHexString(st)}" }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        sceneW = w; sceneH = h
        AppLog.i("reality", "Splat buffers ${w}x$h, sums in ${if (half) "half floats" else "8 bits"}")
    }

    /**
     * The splats near the car as soft discs (surface splatting, D95), in three passes:
     * 1. their depth, pushed a little away from the eye, over the drone pass's ground and car;
     * 2. each splat's colour and weight (a Gaussian over the disc) added up wherever it lies
     *    within that push of the nearest surface, so overlapping views blend instead of fighting;
     * 3. on the screen: the sums divided out over the drone picture, fading in with the weight,
     *    so the splats' edges go soft into the scene.
     */
    private fun drawSplats(w: Int, h: Int, px: Float, py: Float, ph: Float) {
        splatProg.use()
        rig(splatProg)
        setPose(splatProg, px, py, ph)
        splatProg.vec3("uEye", cam[0], cam[1], cam[2])
        splatProg.vec3("uFw", cam[3], cam[4], cam[5])
        splatProg.vec3("uRt", cam[6], cam[7], 0f)
        splatProg.vec3("uUp", cam[8], cam[9], cam[10])
        splatProg.vec2("uHalf", cam[11], cam[12])
        splatProg.float("uRange", SPLAT_RANGE)
        splatProg.float("uGain", accGain)
        GLES30.glBindVertexArray(splatVao)
        // 1. Depth.
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glColorMask(false, false, false, false)
        splatProg.float("uPush", 1f); splatProg.float("uAccum", 0f)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, splatDrawn)
        GLES30.glColorMask(true, true, true, true)
        // 2. Sums.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, accFbo)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        splatProg.float("uPush", 0f); splatProg.float("uAccum", 1f)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, splatDrawn)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindVertexArray(vao)
        // 3. To the screen.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        composeProg.use()
        composeProg.sample("uScene", TexUnit.SCENE, sceneTex)
        composeProg.sample("uAcc", TexUnit.ACCUM, accTex)
        composeProg.float("uGain", accGain)
        tri()
    }

    /**
     * What each camera sees nearest now (V4.4): the splats as round points at their distance
     * from that camera, in that camera's quarter of a half-size frame. The passes that paint
     * from the cameras ([CAMS] `clearOf`) then skip a camera whose line to a point is blocked
     * by a nearer splat: a pole does not paint the wall behind it, a hedge not the road.
     */
    private fun occlusion(px: Float, py: Float, ph: Float) {
        if (splatCount <= 0 || !occlOk) { occlReady = false; return }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, occlFbo)
        GLES30.glViewport(0, 0, OCCL_W, OCCL_H)
        GLES30.glClearDepthf(1f)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glDepthMask(true)
        occlProg.use()
        occlReady = false // not read while it is drawn
        rig(occlProg, grade = false)
        bind2d(TexUnit.OCCL, 0) // the map is drawn into: not bound for reading meanwhile
        setPose(occlProg, px, py, ph)
        occlProg.float("uPointMax", pointMax)
        GLES30.glBindVertexArray(splatVao)
        for (i in 0 until 4) {
            occlProg.int("uCam", i)
            GLES30.glDrawArraysInstanced(GLES30.GL_POINTS, 0, 1, splatDrawn)
        }
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        occlReady = true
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
        memProg.sample("uMemory", TexUnit.MEMORY, mem.tex[mem.cur])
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

    private fun bind2d(unit: TexUnit, tex: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit.ordinal)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
    }

    /** Gives sampler [name] of this program the texture [tex], on [unit]. */
    private fun Prog.sample(name: String, unit: TexUnit, tex: Int) {
        bind2d(unit, tex)
        int(name, unit.ordinal)
    }

    /**
     * The texture units, one for each thing a shader samples, numbered by their order here so no
     * two can share one. They did (D181): the dots' bend and the occlusion map were both on 14,
     * the map was bound last, and no added dot ever reached the 3D views. OpenGL ES 3 has at
     * least 32 units.
     */
    private enum class TexUnit {
        FRAME, MASK, MEMORY, STATS, ENV,
        /** A pass's own last result; each pass binds its own. */
        PREVIOUS,
        WALLS, SKY, KEY, KEY_STATS, PROFILE, OCC, OBS, WORLD_H, SKY_PREVIOUS, WORLD_G, SEAM, OCCL, BEND, CAR_MASK, SCENE, ACCUM,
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
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16,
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
        /** Splat projection's near and far planes, metres (the drone pass writes the same depth). */
        const val SPLAT_NEAR = 0.1f
        const val SPLAT_FAR = 200f
        /** Splats farther than this from the car are not drawn, metres. */
        const val SPLAT_RANGE = 45f
        /** Splats fade out between these distances from the car (m). */
        const val SPLAT_FADE0_M = 14f
        /** The live mesh fades out between these distances from the car (m). */
        const val MESH_FADE0_M = 14f
        const val MESH_FADE1_M = 20f
        const val SPLAT_FADE1_M = 22f
        /** A splat takes the live pixel only where their brightness differs less than this, fading. */
        const val SPLAT_AGREE0 = 0.15f
        const val SPLAT_AGREE1 = 0.35f
        /** Splats closer than this to the line from the eye to our car are not drawn, metres. */
        const val SPLAT_SIGHT_M = 1.8f
        /** The depth pass lies this far behind each splat: metres, and a share of its distance. */
        const val SPLAT_PUSH_M = 0.08f
        const val SPLAT_PUSH_SHARE = 0.02f
        /** Splats at least this sure (byte) are drawn: [SplatCloud.SURE_MIN]. */
        const val SPLAT_SURE_MIN = 128
        init { check(SPLAT_SURE_MIN == SplatCloud.SURE_MIN) }

        /** Splats on the GPU at most: the stored chunks nearest the car and the live set. */
        const val SPLAT_GPU = 400_000
        /** Splats this near the car (m) take the cameras' pixels; farther ones are too small in the picture. */
        const val SPLAT_LIVE_M = 14f
        /** A camera's detail at a splat ([DETAIL] = 1) from which its pixels start to show, and fully show. */
        /** Occlusion map (V4.4): size (half the camera frame), farthest distance stored, its scale to the frame. */
        const val OCCL_W = 640
        const val OCCL_H = 360
        const val OCCL_SCALE = 0.5f
        const val OCCL_FAR = 60f
        /** Splats this near the car (m) can hide what is behind them from a camera. */
        const val OCCL_RANGE = 20f
        /** A point counts as hidden this far (m, plus a share of its distance: the depth's error) behind the nearest splat. */
        const val OCCL_M = 0.15f
        const val OCCL_SHARE = 0.04f
        /** For a splat, the nearer thing must stand this far (m, plus a share of the distance) before it. */
        const val OCCL_SPLAT_M = 0.4f
        const val OCCL_SPLAT_SHARE = 0.08f
        /** What a blocked camera counts for when a splat chooses its camera. */
        const val OCCL_PREFER = 0.25f
        /** The map is written this many splat radii behind each splat. */
        const val OCCL_BIAS_R = 2f

        // Our car's mesh, seen as the drone camera sees it (the same rays as DRONE_FS).
        const val CAR_VS = """
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aMat;
layout(location = 4) in float aExtra;
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
out vec3 vPos;
out vec3 vN;
out vec2 vUv;
flat out float vMat;
flat out float vExtra;
void main() {
    vPos = aPos; vN = aNormal; vUv = aUv; vMat = aMat; vExtra = aExtra;
    vec3 v = aPos - uEye;
    float z = dot(v, uFw);
    float n = ${SPLAT_NEAR};
    float f = ${SPLAT_FAR};
    gl_Position = vec4(dot(v, uRt) / uHalf.x, dot(v, uUp) / uHalf.y, (z * (f + n) - 2.0 * f * n) / (f - n), z);
}
"""
        /** What a blocked camera still counts for where it is all there is. */
        const val OCCL_BLOCKED = 0.05f
        const val SPLAT_LIVE_Q0 = 0.05f
        const val SPLAT_LIVE_Q1 = 0.3f
        /** Stored chunks this near the car are drawn, metres. */
        const val SPLAT_NEAR_M = 40f
        /**
         * Splat weight that still shows nothing in the picture: one splat alone stays hidden. D124:
         * 2 (was 0.6), so two or three overlapping are still loose specks; full surfaces (cars,
         * hedges, houses) overlap far more and stay, while the dark confetti round them goes.
         */
        const val SPLAT_LONE = 2.0f
        /** Detail (liveOf's a) a wall's picture needs to be shown, fading in between. */
        const val WALL_DETAIL0 = 0.08f
        /** A wall's top (m above the road): this, plus [WALL_TOP_PER_M] per metre away. */
        const val WALL_TOP0 = 2.2f
        const val WALL_TOP_PER_M = 0.45f
        /** How squarely a wall must face the car to be shown (cosine), fading in between. */
        const val WALL_FACING0 = 0.25f
        const val WALL_FACING1 = 0.5f
        /** Weight (detail²) at which the ground is shown fully; below it fades into the haze. */
        const val GROUND_KNOWN = 0.03f
        /** Share of the ground memory's square over which it fades out at its sides. */
        const val MEM_EDGE = 0.08f
        /** The live ground fades into the haze between these distances from the car, m (D121). */
        const val LIVE_FAR0_M = 8f
        const val LIVE_FAR1_M = 16f
        /** The memory is written less from this distance to that, inside the 12.8 m square (D121). */
        const val MEM_ROUND0_M = 4.5f
        const val MEM_ROUND1_M = 6.2f
        /** The surround bowl (D129): past its flat part ([SurroundShape.FLAT_M]) it rises by this × (m past it)². */
        const val BOWL_RISE = SurroundShape.BOWL_RISE
        /** Where something stands (D131) it rises by about this much a metre, eased over [SHAPE_KNEE] m. */
        const val SHAPE_SLOPE = 0.8f
        const val SHAPE_KNEE = 0.6f
        /** How quickly the shape follows what is measured, seconds. */
        const val SHAPE_EASE_S = 0.12f
        /** The side close-up (D132): width as a share of the screen, height as a share of that,
         * angle across (radians) and how far down it looks (slope of the middle row). */
        const val SIDE_W = 0.3f
        const val SIDE_ASPECT = 0.66f
        const val SIDE_HFOV = 2.27f
        const val SIDE_DOWN = 0.5f
        /** …up to this height, m: higher, no lens sees it (grey blobs); the sky shows there. */
        const val BOWL_TOP_M = 4f
        /** …into which it fades from this height, m. */
        const val BOWL_SOFT_M = 2.2f
        /** High up the picture fades into the sky over this many camera pixels before the lens ends (D133). */
        const val SKY_EDGE_PX = 80f
        /** …and ends this far from the lens's centre, before its black rim, camera pixels. */
        const val SKY_RIM_PX = 285f
        /** On the viewer's side, past our car by these distances, m, the picture fades to the road's colour. */
        const val NEAR_FADE0_M = 2f
        const val NEAR_FADE1_M = 5f
        /** Half the width of the seam between two cameras on the bowl, radians (D130). */
        const val SEAM_RAD = 0.07f
        /** …and this up high, where a narrow one showed as a cut edge (D133). */
        const val SEAM_HIGH_RAD = 0.3f
        /**
         * The seam from each corner of our car runs at [SEAM_AT] of the way between these angles
         * (radians from straight ahead or behind): fixed, about 45° (D171).
         */
        const val SEAM_MIN = Bowl.SEAM_MIN
        const val SEAM_MAX = Bowl.SEAM_MAX
        const val SEAM_AT = Bowl.SEAM_AT
        /** Points a side of the ground two cameras share at a corner (stats pass, D165). */
        const val STAT_SIDE = 6
        /** The seam measure (D190): rows by distance from the corner, the nearest and the ratio between rows (m), and the log range it holds. */
        const val SEAM_BINS = 16
        const val SEAM_NEAR = 0.13f
        const val SEAM_STEP = 1.3f
        const val SEAM_RANGE = 1.4f
        const val WALL_DETAIL1 = 0.3f
        /** A live mesh moment is drawn while the car is within this of where it was built (m). */
        const val MESH_NEAR_M = 8f
        /** The near splats are picked again when the car has moved this far, metres… */
        const val SPLAT_REPICK_M = 5f
        /** …or new ones were built, at most this often, ms. */
        const val SPLAT_REPICK_MS = 1000L
        const val FAST_MS = 20f
        const val MIN_QUALITY = 0.4f
        /** The least share of the picked splats drawn on a slow GPU. */
        const val MIN_SPLAT_SHARE = 0.2f
        /** How often the frame time goes to the log (ns): 20 s. */
        const val PERF_LOG_NS = 20_000_000_000L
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
uniform vec4 uCrop;
in vec2 vUv;
out vec4 o;
void main() { o = vec4(texture(uFrame, uCrop.xy + vUv * uCrop.zw).rgb, 1.0); }
"""
        // Lens model, our car's body, the camera blend, the walls and the sky; the same sums as QuadRig.
        // The four cameras (D87): where each sees a car-frame point, and its picture graded to one
        // brightness and white balance. In every pass that paints from the cameras, the splats' too.
        val CAMS = """
uniform sampler2D uFrame;
uniform sampler2D uMask;
uniform sampler2D uStats;
uniform float uHasMask;
uniform vec4 uCamA[4];
uniform vec4 uCamB[4];
uniform vec3 uCamD[4];
uniform vec3 uCamR[4];
uniform vec3 uCamU[4];
// The raw fisheye picture placed by the owner's dots (D168): ray from the camera to raw pixel.
uniform mat3 uRaw[4];
uniform float uFlat;
// The owner's added dots (D175, PinWarp): how far, in pixels, from where the corner dots' placing
// reads it camera i's picture is read instead; a grid, one band of the texture a camera. highp:
// pixels do not fit a sampler's default precision.
uniform highp sampler2D uBend;
uniform float uBent;
uniform float uGrade;
// What each camera sees nearest now (V4.4): the splats' distances from it, laid out as the
// four-camera frame; on (1) once it is drawn for the frame.
uniform sampler2D uOccl;
uniform float uOcclOn;
const vec3 BODY_LO = vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, ${QuadRig.BODY_Z0});
const vec3 BODY_HI = vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, ${QuadRig.BODY_Z1});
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

// Every camera pixel goes through two steps, after the lens, in every pass (D165, D166):
// 1. balance: camera i matched to its neighbours on the road both of them see (stats pass, row 1:
//    its gain over 5, and how dark the whole scene is, which lifts the shadows);
// 2. look: the warm daylight tune with soft highlights (QuadRig.LOOK_*).
vec3 balanceWith(vec4 k, vec3 c) {
    vec3 x = c * k.rgb * 5.0;
    if (k.a > 0.01) x = pow(x, vec3(1.0 - 0.25 * k.a));
    return x;
}
vec3 look(vec3 c) {
    vec3 x = vec3(${QuadRig.LOOK_LIFT}) + (1.0 - ${QuadRig.LOOK_LIFT}) * c * vec3(${QuadRig.LOOK_R}, ${QuadRig.LOOK_G}, ${QuadRig.LOOK_B});
    vec3 t = max(x - ${QuadRig.LOOK_KNEE}, 0.0) / (${QuadRig.LOOK_TOP} - ${QuadRig.LOOK_KNEE});
    return mix(x, ${QuadRig.LOOK_KNEE} + (${QuadRig.LOOK_TOP} - ${QuadRig.LOOK_KNEE}) * t / (1.0 + t), step(${QuadRig.LOOK_KNEE}, x));
}
// Keep k in a variable of its own: the Android emulator's graphics library (SwiftShader) gives
// black when a texture read is passed straight into a function.
vec3 gradeBy(sampler2D st, int i, vec3 c) {
    if (uGrade > 0.5) {
        vec4 k = texelFetch(st, ivec2(i, 1), 0);
        c = balanceWith(k, c);
    }
    return look(c);
}
vec3 grade(int i, vec3 c) { return gradeBy(uStats, i, c); }
// The lenses darken towards their rim (D122, measured on clips A, B and C: the same ground spot seen
// by one camera at two angles off its axis): 0.90 at 60°, 0.81 at 75°, 0.68 at 92°. Undone here, so
// the road beside the car (seen at the rim, and kept as the sharpest view) is not darker than ahead.
vec3 lens(vec3 c, float th) {
    float t2 = th * th;
    return c * min(exp(${QuadRig.LENS_A} * t2 + ${QuadRig.LENS_B} * t2 * t2), ${QuadRig.LENS_MAX});
}
// Colours stored raw from all four cameras together (the measured world's road, D117) get the
// cameras' mean correction, so they match the live layers, which are all graded. Left raw, the
// stored road was darker than the road the cameras had just painted, and the live part stood on
// it as a lighter patch with the straight sides of the free-ground map.
vec3 gradeMean(vec3 c) {
    if (uGrade > 0.5) {
        vec4 k = 0.25 * (texelFetch(uStats, ivec2(0, 1), 0) + texelFetch(uStats, ivec2(1, 1), 0) +
            texelFetch(uStats, ivec2(2, 1), 0) + texelFetch(uStats, ivec2(3, 1), 0));
        c = balanceWith(k, c);
    }
    return look(c);
}

// Where camera i sees the car-frame point p: uv in the frame, how clear of the picture's edges
// and our own car's body (edge, 0..1), how far, and the angle off the lens axis. False when it cannot.
bool see(int i, vec3 p, out vec2 uv, out float edge, out float len, out float th) {
    vec3 pos = uCamB[i].yzw;
    vec3 v = p - pos;
    len = length(v);
    vec3 n = v / max(len, 1e-4);
    uv = vec2(0.0);
    edge = 0.0;
    th = 0.0;
    vec2 q;
    if (uFlat > 0.5) {
        // Stretched raw picture: road seen from above only, and only in front of the lens.
        vec3 h = uRaw[i] * v;
        if (v.z >= 0.0 || h.z <= 1e-5 || dot(n, uCamD[i]) < cos(${QuadRig.MAX_THETA})) return false;
        q = h.xy / h.z;
        th = length(q - uCamA[i].zw) / uCamB[i].x;
    } else {
        float zz = dot(n, uCamD[i]);
        float a = dot(n, uCamR[i]);
        float b = dot(n, uCamU[i]);
        th = atan(length(vec2(a, b)), zz);
        if (th > ${QuadRig.MAX_THETA}) return false;
        vec2 dir = normalize(vec2(a, b) + vec2(1e-7, 0.0));
        q = uCamA[i].zw + uCamB[i].x * th * vec2(dir.x, -dir.y);
    }
    if (uBent > 0.5) {
        vec2 node = clamp((q - vec2(${PinWarp.X0}.0, ${PinWarp.Y0}.0)) / ${PinWarp.STEP}.0, vec2(0.0), vec2(${PinWarp.COLS}.0 - 1.0, ${PinWarp.ROWS}.0 - 1.0));
        vec2 at = (node + vec2(0.5, float(i * ${PinWarp.ROWS}) + 0.5)) / vec2(${PinWarp.COLS}.0, 4.0 * ${PinWarp.ROWS}.0);
        vec2 shift = textureLod(uBend, at, 0.0).rg;
        q += shift;
        th = length(q - uCamA[i].zw) / uCamB[i].x;
    }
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
// The frame's texture has the picture's bottom row first, as decoded video; the editor's, loaded
// from a picture, has the top row first.
#ifdef FRAME_TOP_FIRST
vec3 pick(sampler2D f, vec2 uv) { return texture(f, uv).rgb; }
#else
vec3 pick(sampler2D f, vec2 uv) { return texture(f, vec2(uv.x, 1.0 - uv.y)).rgb; }
#endif

// How clear a camera's line is to the point it sees at uv, len metres away: 1 when nothing
// stands nearer on that line by more than m0 + share × len, 0 when a splat does (a pole before
// a wall, a hedge before the road), so the camera's pixel there is the nearer thing's.
float clearBy(vec2 uv, float len, float m0, float share) {
    if (uOcclOn < 0.5) return 1.0;
    float d = texture(uOccl, vec2(uv.x, 1.0 - uv.y)).r * ${OCCL_FAR};
    float m = m0 + share * len;
    return 1.0 - smoothstep(m, 2.0 * m, len - d);
}
// For the ground: anything standing before it hides it.
float clearOf(vec2 uv, float len) { return clearBy(uv, len, ${OCCL_M}, ${OCCL_SHARE}); }
// For a splat: only a thing clearly apart (a pole well before a wall); within a thick hedge, or
// a car's roof behind its side, the fused surface is too rough to tell, and the camera's pixel
// there is still the same thing.
float clearSplat(vec2 uv, float len) { return clearBy(uv, len, ${OCCL_SPLAT_M}, ${OCCL_SPLAT_SHARE}); }
"""

        // What the surround shows at a point of its surface, for the 3D views and the alignment
        // editor alike (D178), so what is aligned there is what the views show.
        val STITCH = """
// One camera for each direction, with a narrow seam from each corner of our car, as factory 360°
// systems stitch (D130). Mixing two cameras over a wide wedge drew every standing thing twice (they
// see it from places metres apart). Camera order: front, rear, left, right. Where the camera of
// that direction cannot see p, the others fill in. [frac]: where the seam runs, as a share of its
// range; [use]: 1 for each camera drawn. rgb, and a = how clearly it is seen.

// What is still different between the two cameras of each corner after grade(), along its seam
// (D190): column = corner (front left, front right, rear left, rear right), row = distance from
// it (${SEAM_NEAR} m × ${SEAM_STEP} per row), rgb = natural log(end ÷ side) / ${SEAM_RANGE} + 0.5.
uniform sampler2D uSeam;
vec3 seamStep(int k, vec2 p) {
    vec2 corner = vec2((k == 0 || k == 2) ? -1.0 : 1.0, k < 2 ? 1.0 : -1.0) * vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y});
    float row = clamp(log(max(distance(p, corner), ${SEAM_NEAR}) / ${SEAM_NEAR}) / log(${SEAM_STEP}), 0.0, ${SEAM_BINS}.0 - 1.0);
    return (textureLod(uSeam, vec2((float(k) + 0.5) / 4.0, (row + 0.5) / ${SEAM_BINS}.0), 0.0).rgb - 0.5) * ${SEAM_RANGE};
}
// What camera i's colour at p is multiplied by so that it meets its neighbour at both its seams:
// each of the two takes half of the difference there, sliding from one seam's to the other's
// across the camera's sector. So no step is left at any seam, near or far.
vec3 evenOf(int i, vec2 p, float seam) {
    float t = tan(seam);
    if (i < 2) {
        float left = clamp(0.5 - 0.5 * p.x / (${QuadRig.BODY_X} + max(abs(p.y) - ${QuadRig.BODY_Y}, 0.0) * t), 0.0, 1.0);
        int k = i == 0 ? 0 : 2;
        vec3 one = seamStep(k + 1, p);
        vec3 two = seamStep(k, p);
        return exp(-0.5 * mix(one, two, left));
    }
    float front = clamp(0.5 + 0.5 * p.y / (${QuadRig.BODY_Y} + max(abs(p.x) - ${QuadRig.BODY_X}, 0.0) / t), 0.0, 1.0);
    int k = i == 2 ? 0 : 1;
    vec3 one = seamStep(k + 2, p);
    vec3 two = seamStep(k, p);
    return exp(0.5 * mix(one, two, front));
}

vec4 stitched(vec3 p, float frac, vec4 use) {
    float dx = max(abs(p.x) - ${QuadRig.BODY_X}, 0.0);
    float dy = max(abs(p.y) - ${QuadRig.BODY_Y}, 0.0);
    // 0 straight ahead or behind, 90° straight to the side, seen from the nearest corner.
    float a = atan(dx, max(dy, 1e-3));
    float seam = mix(${SEAM_MIN}, ${SEAM_MAX}, frac);
    // Up high, where the two cameras see quite different things, the seam is wide (D133).
    float band = mix(${SEAM_RAD}, ${SEAM_HIGH_RAD}, smoothstep(0.5, 1.8, p.z));
    float ends = 1.0 - smoothstep(seam - band, seam + band, a);
    float sector[4];
    sector[0] = p.y > 0.0 ? ends : 0.0;
    sector[1] = p.y > 0.0 ? 0.0 : ends;
    sector[2] = p.x < 0.0 ? 1.0 - ends : 0.0;
    sector[3] = p.x < 0.0 ? 0.0 : 1.0 - ends;
    vec3 s = vec3(0.0);
    float ws = 0.0;
    float cover = 0.0;
    for (int i = 0; i < 4; i++) {
        if (use[i] < 0.5) continue;
        vec2 uv; float edge; float len; float th;
        if (!see(i, p, uv, edge, len, th)) continue;
        // High up the picture ends where the lens or its quarter does (D133): a wide soft edge
        // there, into the sky, not a cut one. Low down only the usual narrow one.
        float high = smoothstep(0.4, 1.8, p.z);
        vec2 at = uv * vec2(${QuadRig.FRAME_W}, ${QuadRig.FRAME_H}) - uCamA[i].xy;
        float room = min(min(at.x, ${QuadRig.QUARTER_W} - at.x), min(at.y, ${QuadRig.QUARTER_H} - at.y));
        // The lens's black rim starts before the picture ends.
        room = min(room, ${SKY_RIM_PX} - length(at - uCamA[i].zw));
        float soft = mix(1.0, smoothstep(0.0, ${SKY_EDGE_PX}, room), high);
        // The same wide edge where one camera takes over from another up there.
        float w = sector[i] * edge * (0.02 + 0.98 * soft) + 1e-3 * edge * edge * edge;
        vec3 seen = pick(uFrame, uv);
        s += grade(i, lens(seen, th)) * evenOf(i, p.xy, seam) * w;
        ws += w;
        cover = max(cover, edge * soft * (1.0 - smoothstep(mix(1.20, 0.95, high), 1.55, th)));
    }
    return ws > 0.0 ? vec4(s / ws, cover) : vec4(0.0);
}
"""

        // One flat view for the depth model (D131), cut from the frame as GlFrames cuts it from the
        // video: mid grey with alpha 0 where the camera cannot see. Row 0 is the view's top.
        /** The side close-up (D132): a cylinder round the camera, so uprights stay straight and the edges are not pulled out. */
        val SIDE_FS = """
${CAMS}
uniform int uCam;
uniform vec4 uPanel;
uniform vec3 uSide, uRight;
out vec4 o;
void main() {
    vec2 at = gl_FragCoord.xy - uPanel.xy;
    float az = (at.x / uPanel.z - 0.5) * ${SIDE_HFOV};
    float up = -${SIDE_DOWN} + (at.y - 0.5 * uPanel.w) / uPanel.z * ${SIDE_HFOV};
    vec3 ray = normalize(cos(az) * uSide + sin(az) * uRight + vec3(0.0, 0.0, up));
    vec3 col = vec3(0.07, 0.08, 0.1);
    vec2 uv;
    float edge, len, th;
    if (see(uCam, uCamB[uCam].yzw + ray * 10.0, uv, edge, len, th))
        col = mix(col, grade(uCam, lens(pick(uFrame, uv), th)), smoothstep(0.0, 0.25, edge));
    vec2 in2 = min(at, uPanel.zw - at);
    if (min(in2.x, in2.y) < 2.0) col = vec3(0.85);
    o = vec4(col, 1.0);
}
"""

        val REAL_FS = """
${CAMS}
uniform vec3 uFw, uRt, uUp;
uniform vec2 uHalf;
uniform vec4 uMain;
in vec2 vUv;
out vec4 o;
// Camera i's picture straight along d: a turn of the eye only, so nothing need be known of how far
// things are. a: how well inside the lens's picture.
vec4 along(int i, vec3 d) {
    vec2 ab = vec2(dot(d, uCamR[i]), dot(d, uCamU[i]));
    float th = atan(length(ab), dot(d, uCamD[i]));
    if (th > ${QuadRig.MAX_THETA}) return vec4(0.0);
    vec2 dir = normalize(ab + vec2(1e-7, 0.0));
    vec2 q = uCamA[i].zw + uCamB[i].x * th * vec2(dir.x, -dir.y);
    float e = (1.0 - smoothstep(${QuadRig.MAX_RADIUS - 25f}, ${QuadRig.MAX_RADIUS}, length(q - uCamA[i].zw)))
        * smoothstep(0.0, 12.0, min(q.x, ${QuadRig.QUARTER_W} - q.x)) * smoothstep(0.0, 12.0, min(q.y, ${QuadRig.QUARTER_H} - q.y));
    if (e <= 0.0) return vec4(0.0);
    vec2 uv = (q + uCamA[i].xy) / vec2(${QuadRig.FRAME_W}, ${QuadRig.FRAME_H});
    return vec4(grade(i, lens(pick(uFrame, uv), th)), e);
}
void main() {
    vec2 s = vUv * 2.0 - 1.0;
    vec3 d = normalize(uFw + s.x * uHalf.x * uRt + s.y * uHalf.y * uUp);
    vec3 sum = vec3(0.0);
    float w = 0.0;
    for (int i = 0; i < 4; i++) {
        if (uMain[i] <= 0.0) continue;
        vec4 c = along(i, d);
        sum += c.rgb * c.a * uMain[i];
        w += c.a * uMain[i];
    }
    // A corner the camera of this way cannot reach comes from the nearest that can.
    if (w < 0.999) {
        vec3 fill = vec3(0.0);
        float fw = 0.0;
        for (int i = 0; i < 4; i++) {
            vec4 c = along(i, d);
            float m = c.a * exp(12.0 * dot(d, uCamD[i]));
            fill += c.rgb * m;
            fw += m;
        }
        if (fw > 0.0) { sum += (1.0 - w) * fill / fw; w = 1.0; }
    }
    o = vec4(w > 0.0 ? sum / w : vec3(0.07, 0.08, 0.1), 1.0);
}
"""

        val SHAPE_VIEW_FS = """
${CAMS}
uniform int uCam;
uniform vec3 uD, uR, uU;
uniform vec3 uView;
out vec4 o;
void main() {
    vec2 q = (floor(gl_FragCoord.xy) + 0.5 - uView.xy) / uView.z;
    vec3 ray = normalize(uD + q.x * uR - q.y * uU);
    vec2 uv;
    float edge, len, th;
    if (!see(uCam, uCamB[uCam].yzw + ray * 10.0, uv, edge, len, th)) { o = vec4(0.5, 0.5, 0.5, 0.0); return; }
    o = vec4(pick(uFrame, uv), 1.0);
}
"""

        val COMMON = """
${CAMS}
uniform sampler2D uMemory;
uniform sampler2D uEnv;
uniform sampler2D uWalls;
uniform sampler2D uSky;
uniform vec4 uPose;
uniform vec4 uMemRect;
// The measured world (D93): road colours on the memory grid's square (a = how sure), on when uWorldOn is 1.
uniform sampler2D uWorldG;
uniform float uWorldOn;
in vec2 vUv;
out vec4 o;
const vec3 EYE0 = vec3(0.0, 0.0, ${QuadRig.EYE_Z});
const float EL0 = -0.30;
const float EL1 = 1.5708;
const float TAU = 6.2831853;
// The measured shape (D131): per direction round the car (x = the angle), r = how far out from
// our car's sides the nearest standing thing is (× ${SurroundShape.PROFILE_M} m), g = how sure.
uniform sampler2D uProfile;
uniform float uProfileOn;
// The surround surface's height over the ground at xy, m (D129, D131): flat for
// ${SurroundShape.FLAT_M} m and then the gentle bowl; where something stands nearer, the surface also
// slopes up there, so it stands more upright. It is never lower than the plain bowl: lower, far
// things would stretch outwards.
float bowlH(vec2 xy) {
    float rr = length(max(abs(xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0));
    if (rr <= ${SurroundShape.NEAR_M}) return 0.0;
    float r0 = ${SurroundShape.FLAT_M};
    float wall = 0.0;
    if (uProfileOn > 0.5) {
        vec2 pr = textureLod(uProfile, vec2(atan(xy.x, xy.y) / TAU, 0.5), 0.0).rg;
        r0 = pr.r * ${SurroundShape.PROFILE_M};
        wall = pr.g;
    }
    float u = max(rr - r0, 0.0);
    float far = max(rr - ${SurroundShape.FLAT_M}, 0.0);
    return max(${BOWL_RISE} * far * far, wall * ${SHAPE_SLOPE} * u * u / (u + ${SHAPE_KNEE}));
}
const vec3 LUM = vec3(0.299, 0.587, 0.114);
// The farthest wall that can be stored (m).
const float FAR = ${QuadRig.OBS_FAR};


// The cameras' colour at the car-frame point p on a surface facing n. Each camera counts by
// the detail it has there (pixels per metre): the sharpest view wins, similar views blend, so
// one thing is not drawn twice. a = that detail, 0..1; vis = how clearly any camera sees p.
// With [occl], a camera whose line to p is blocked by a nearer splat counts for little (V4.4): a
// clear camera or the memory wins, and only where nothing else knows the spot does the blocked
// view still paint it (better than a hole). The walls go without: they are a backdrop guess.
vec4 liveOf(vec3 p, vec3 n, bool occl, out float vis) {
    vis = 0.0;
    vec3 s = vec3(0.0);
    float ws = 0.0;
    float qm = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 uv; float edge; float len; float th;
        if (!see(i, p, uv, edge, len, th)) continue;
        vec3 v = (p - uCamB[i].yzw) / max(len, 1e-4);
        if (occl) edge *= mix(${OCCL_BLOCKED}, 1.0, clearOf(uv, len));
        float q = edge * uCamB[i].x / len * sqrt(max(abs(dot(n, v)), 0.03)) / DETAIL;
        float w = q * q * q + 1e-12;
        s += grade(i, lens(pick(uFrame, uv), th)) * w;
        ws += w;
        qm = max(qm, q);
        vis = max(vis, edge * (1.0 - smoothstep(1.20, 1.55, th)));
    }
    return ws > 0.0 ? vec4(s / ws, clamp(qm, 0.0, 1.0)) : vec4(0.0);
}
vec4 live(vec3 p, vec3 n, out float vis) { return liveOf(p, n, true, vis); }

vec2 toWorld(vec2 p) {
    return uPose.xy + vec2(p.x * uPose.z + p.y * uPose.w, -p.x * uPose.w + p.y * uPose.z);
}
vec2 toCarAt(vec4 pose, vec2 w) {
    vec2 d = w - pose.xy;
    return vec2(d.x * pose.z - d.y * pose.w, d.x * pose.w + d.y * pose.z);
}
vec2 toCar(vec2 w) { return toCarAt(uPose, w); }
// Read between texels by their a (how sure): plain filtering mixed in the black of texels never
// written, which drew a dark outline round every patch of remembered road (D112).
vec4 sureTex(sampler2D s, vec2 t) {
    vec2 sz = vec2(textureSize(s, 0));
    vec2 f = t * sz - 0.5;
    ivec2 i0 = ivec2(floor(f));
    vec2 k = fract(f);
    ivec2 hi = ivec2(sz) - 1;
    vec4 a = texelFetch(s, clamp(i0, ivec2(0), hi), 0);
    vec4 b = texelFetch(s, clamp(i0 + ivec2(1, 0), ivec2(0), hi), 0);
    vec4 c = texelFetch(s, clamp(i0 + ivec2(0, 1), ivec2(0), hi), 0);
    vec4 d = texelFetch(s, clamp(i0 + ivec2(1, 1), ivec2(0), hi), 0);
    vec4 w = vec4((1.0 - k.x) * (1.0 - k.y), k.x * (1.0 - k.y), (1.0 - k.x) * k.y, k.x * k.y) * vec4(a.a, b.a, c.a, d.a);
    float ws = w.x + w.y + w.z + w.w;
    if (ws <= 0.0) return vec4(0.0);
    return vec4((a.rgb * w.x + b.rgb * w.y + c.rgb * w.z + d.rgb * w.w) / ws, ws);
}
vec4 memory(vec2 carXY) {
    if (uMemRect.w < 0.5) return vec4(0.0);
    vec2 t = (toWorld(carXY) - uMemRect.xy) / uMemRect.z;
    if (any(lessThan(t, vec2(0.0))) || any(greaterThan(t, vec2(1.0)))) return vec4(0.0);
    vec4 m = sureTex(uMemory, t);
    // Where this drive has not shown the road sharply yet (under the car at the start, or a spot
    // seen only later), the measured world gives its colour, as a fair view (never the sharpest).
    if (uWorldOn > 0.5) {
        vec4 g = sureTex(uWorldG, t);
        g.rgb = gradeMean(g.rgb);
        // Faded far off as the live ground is (D121): its cells end abruptly there, an edge the haze hides.
        float q = g.a * ${WORLD_G_Q} * (1.0 - smoothstep(${LIVE_FAR0_M}, ${LIVE_FAR1_M}, length(carXY)));
        // Each by how sure it is, so where one ends there is no edge (D112; was all or nothing).
        float k = q * q / max(q * q + m.a * m.a, 1e-6);
        // The memory keeps a fifth only where it holds anything (D126): where it holds nothing its
        // colour is black, and a fifth of black left the ground there a fifth darker, a sharp arc
        // where the remembered road ended.
        m = vec4(mix(m.rgb, g.rgb, k * mix(1.0, 0.8, smoothstep(0.0, 0.2, m.a))), max(m.a, q));
    }
    // Fading out towards the square's sides, so its edge is no straight line on the ground (D111).
    vec2 e = min(t, 1.0 - t);
    m.a *= smoothstep(0.0, ${MEM_EDGE}, min(e.x, e.y));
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
// How squarely the wall at xy faces the car, 0..1 (D114): the cosine between its normal and the
// line from the car. Where the wall's distance changes fast from one direction to the next, the
// wall folds into a face the cameras (all at the car) see edge-on, and its picture is a streak.
float wallFacing(vec2 xy) {
    float u = fract(atan(xy.x, xy.y) / TAU) * ${WALL_N}.0 - 0.5;
    int i = int(floor(u));
    float ra = wallTexel(i).x;
    float rb = wallTexel(i + 1).x;
    float slope = (rb - ra) / (TAU / ${WALL_N}.0) / max(length(xy), 0.3);
    return inversesqrt(1.0 + slope * slope);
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
    // The horizon's colour, blurred over ±27° (D111): sharp, it drew trees and walls caught in the
    // sky as streaks fanning out over the whole sky.
    float a0 = atan(d.x, d.y) / TAU;
    vec3 h = vec3(0.0);
    for (int k = -3; k <= 3; k++) h += texture(uSky, vec2(fract(a0 + float(k) * 0.025), 0.25)).rgb;
    h /= 7.0;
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
    // Written less towards the edge of this square, round the car (D121): at full strength to its
    // edge, the remembered road ended in a straight line once the far ground faded.
    c.a *= 1.0 - smoothstep(${MEM_ROUND0_M}, ${MEM_ROUND1_M}, length(p));
    if (c.a < 0.02) { o = vec4(prev.rgb, qm); return; }
    // A sharper view takes over; an equal one blends in; a poorer one hardly counts.
    float k = qm <= 0.0 ? 1.0 : c.a * c.a / (c.a * c.a + qm * qm);
    o = vec4(mix(prev.rgb, c.rgb, k), max(qm, c.a));
}
"""
        // Seam pass (D130, D171): texel k = corner k of our car (front-left, front-right,
        // rear-left, rear-right). r = where the seam between the end camera and the side camera
        // runs from that corner: a fixed angle, as factory 360° systems have it. It was searched
        // for on every frame, so the edge of the front picture jumped about while driving.
        // gba = the end camera's colour minus the side camera's along it (0.5 = none), to even
        // out their exposure, eased over a second or so.
        val SEAM_FS = """
uniform sampler2D uSeamPrev;
uniform float uSeamRate;
uniform int uSeamCorner; // the column being drawn (CameraShader.even)
void main() {
    int k = uSeamCorner;
    int row = int(gl_FragCoord.y);
    float sx = (k == 0 || k == 2) ? -1.0 : 1.0;
    float sy = k < 2 ? 1.0 : -1.0;
    int ci = sy > 0.0 ? 0 : 1;
    int cj = sx < 0.0 ? 2 : 3;
    vec3 prev = texelFetch(uSeamPrev, ivec2(k, row), 0).rgb;
    float seam = mix(${SEAM_MIN}, ${SEAM_MAX}, ${SEAM_AT});
    float mid = ${SEAM_NEAR} * pow(${SEAM_STEP}, float(row));
    vec3 s1 = vec3(0.0);
    vec3 s2 = vec3(0.0);
    float n = 0.0;
    // The road both see round this distance along the seam: two areas' colours, not two points',
    // which are a little out of line with each other. A small patch, so that the match follows the
    // cameras closely; where they see too little of it, a wider one, so no distance is left out.
    for (int wider = 0; wider < 3 && n < 4.0; wider++) {
        s1 = vec3(0.0);
        s2 = vec3(0.0);
        n = 0.0;
        float reach = 0.4 * float(1 + 2 * wider);
        for (int j = 0; j < 20; j++) {
            float t = mid * pow(${SEAM_STEP}, (float(j / 5) - 1.5) * reach);
            float a = seam + (float(j - 5 * (j / 5)) - 2.0) * 0.04 * float(1 + wider);
            vec2 xy = vec2(sx * ${QuadRig.BODY_X}, sy * ${QuadRig.BODY_Y}) + vec2(sx * sin(a), sy * cos(a)) * t;
            vec3 p = vec3(xy, bowlH(xy));
            vec2 uv; float edge; float len; float th;
            if (!see(ci, p, uv, edge, len, th)) continue;
            vec3 seen1 = pick(uFrame, uv);
            vec3 c1 = grade(ci, lens(seen1, th));
            if (!see(cj, p, uv, edge, len, th)) continue;
            vec3 seen2 = pick(uFrame, uv);
            vec3 c2 = grade(cj, lens(seen2, th));
            // Black, burnt out, or two different things: none says anything about the cameras.
            float l1 = dot(c1, LUM);
            float l2 = dot(c2, LUM);
            if (min(l1, l2) < 0.04 || max(l1, l2) > 0.96 || dot(abs(c1 - c2), vec3(1.0 / 3.0)) > 0.35) continue;
            s1 += c1;
            s2 += c2;
            n += 1.0;
        }
    }
    vec3 want = prev;
    if (n >= 4.0) want = clamp(log((s1 / n + 0.02) / (s2 / n + 0.02)), -0.6, 0.6) / ${SEAM_RANGE} + 0.5;
    vec3 d = want - prev;
    // At least one step of the 8-bit texture towards it, or a slow easing would stop short.
    vec3 move = sign(d) * min(abs(d), max(abs(d) * uSeamRate, vec3(1.0 / 255.0)));
    o = vec4(prev + move, 1.0);
}
"""

        // Stats pass (D165). Row 0, texel k: at corner k of our car (front-left, front-right,
        // rear-left, rear-right) the end camera and the side camera see the same ground; rgb = how
        // much brighter the end camera has it (natural log, 0.5 = equal), a = how much of the
        // ground both saw, smoothed in time. Row 1, texel i: camera i's correction, worked out once
        // here instead of per pixel. A camera is never judged by its own picture alone: the front
        // one sees our car's shadow and was taken for dark, lifted 1.5 times and burnt out.
        val STAT_FS = """
uniform sampler2D uStatPrev;
uniform float uStatRate;
const int SIDE = ${STAT_SIDE};
// One point of the shared ground: what both cameras of corner k show there. False when either cannot.
bool both(int k, int n, out vec3 a, out vec3 b) {
    float sx = (k == 0 || k == 2) ? -1.0 : 1.0;
    float sy = k < 2 ? 1.0 : -1.0;
    vec2 g = vec2(float(n % SIDE), float(n / SIDE)) / float(SIDE - 1);
    vec3 p = vec3(sx * (${QuadRig.BODY_X} + mix(0.15, 2.6, g.x)), sy * (${QuadRig.BODY_Y} + mix(-0.4, 2.2, g.y)), 0.0);
    vec2 uv; float edge; float len; float th;
    if (!see(sy > 0.0 ? 0 : 1, p, uv, edge, len, th) || edge < 0.5) return false;
    a = lens(pick(uFrame, uv), th);
    if (!see(sx < 0.0 ? 2 : 3, p, uv, edge, len, th) || edge < 0.5) return false;
    b = lens(pick(uFrame, uv), th);
    // Black and burnt-out pixels say nothing about exposure.
    float la = dot(a, LUM), lb = dot(b, LUM);
    return la > 0.04 && lb > 0.04 && la < 0.95 && lb < 0.95;
}
// Corner k now: rgb = log(end ÷ side) as stored, a = the share of the points that agreed. Also the
// sum of both cameras' colours (seen) and how many (count), for the scene's overall brightness.
vec4 corner(int k, inout vec3 seen, inout float count) {
    vec3 sum = vec3(0.0);
    float n = 0.0;
    for (int j = 0; j < SIDE * SIDE; j++) {
        vec3 a, b;
        if (!both(k, j, a, b)) continue;
        sum += log(a + 0.02) - log(b + 0.02);
        n += 1.0;
        seen += sqrt(a) + sqrt(b);
        count += 2.0;
    }
    vec3 mean = n > 0.0 ? sum / n : vec3(0.0);
    // Again without the points far from that mean: a kerb or a wheel is not the same spot to both.
    vec3 close = vec3(0.0);
    float m = 0.0;
    for (int j = 0; j < SIDE * SIDE; j++) {
        vec3 a, b;
        if (!both(k, j, a, b)) continue;
        vec3 r = log(a + 0.02) - log(b + 0.02);
        if (abs(dot(r - mean, LUM)) > 0.35) continue;
        close += r;
        m += 1.0;
    }
    vec3 ratio = m >= 4.0 ? close / m : vec3(0.0);
    return vec4(clamp(0.5 + ratio, 0.0, 1.0), m / float(SIDE * SIDE));
}
// Corner k smoothed with what it was; a corner that sees too little keeps its last value.
vec4 smoothed(int k, vec4 now) {
    vec4 was = texelFetch(uStatPrev, ivec2(k, 0), 0);
    if (uStatRate < 0.99 && now.a < 0.1) return was;
    return mix(was, now, uStatRate);
}
uniform int uStatCam; // the cell being drawn (CameraShader.match)
uniform int uStatRow;
void main() {
    int i = uStatCam;
    vec3 seen = vec3(0.0);
    float count = 0.0;
    if (uStatRow == 0) { o = smoothed(i, corner(i, seen, count)); return; }
    // Row 1. The four corners go round the car (front, left, rear, right, front), so their
    // differences should add to nothing; what is left over is shared out, more to the corners
    // that saw less. Then the four gains are centred, so matching changes no overall brightness.
    vec4 c0 = smoothed(0, corner(0, seen, count));
    vec4 c1 = smoothed(1, corner(1, seen, count));
    vec4 c2 = smoothed(2, corner(2, seen, count));
    vec4 c3 = smoothed(3, corner(3, seen, count));
    vec3 d1 = -(c0.rgb - 0.5);  // front − left
    vec3 d2 = c2.rgb - 0.5;     // left − rear
    vec3 d3 = -(c3.rgb - 0.5);  // rear − right
    vec3 d4 = c1.rgb - 0.5;     // right − front
    vec4 q = 1.0 / max(vec4(c0.a, c2.a, c3.a, c1.a), vec4(0.05));
    vec3 over = (d1 + d2 + d3 + d4) / (q.x + q.y + q.z + q.w);
    d1 -= over * q.x;
    d2 -= over * q.y;
    d3 -= over * q.z;
    vec3 front = vec3(0.0), left = front - d1, rear = left - d2, right = rear - d3;
    vec3 x = i == 0 ? front : (i == 1 ? rear : (i == 2 ? left : right));
    x -= 0.25 * (front + rear + left + right);
    // Cameras of one make differ in exposure more than in colour.
    float xl = dot(x, LUM);
    x = clamp(xl, -0.4, 0.4) + clamp(x - xl, vec3(-0.15), vec3(0.15));
    // The scene's brightness from all the shared ground, one value for all four cameras: never
    // darken (daylight stays as recorded); lift a dark scene up to 2.2×, then its shadows.
    vec3 mean = count > 0.0 ? seen / count : vec3(0.65);
    vec3 t = mean * mean;
    float ml = dot(t, LUM);
    float g = clamp(0.40 / max(ml, 0.02), 1.0, 2.2);
    float dark = clamp((0.30 - ml) / 0.20, 0.0, 1.0);
    // White balance only as it gets dark (street lights are orange); daylight keeps its colour.
    vec3 wb = mix(vec3(1.0), clamp(vec3(ml) / max(t, vec3(0.02)), 0.85, 1.18), dark);
    o = vec4(min(exp(x) * wb * g / 5.0, vec3(1.0)), dark);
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
        vec3 c = sqrt(max(gradeBy(st, i, lens(pick(f, uv), th)), vec3(0.0)));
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
    // Something found anywhere within reach is the wall, even beyond the prior box (a house a
    // little farther off stood cut down to the box). Where nothing was found the box only bounds
    // the free ground; it is no wall (D120: it stood as tall grey arches over the road).
    hard = 1.0 - smoothstep(0.8 * FAR, 0.9 * FAR, found);
    return mix(prior, found, hard);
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
            vec3 c = grade(i, lens(pick(uFrame, uv), th));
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
    vec4 c = liveOf(p, vec3(-normalize(p.xy), 0.0), false, vis);
    if (vis < 0.3) { o = prev; return; }
    // Soft at the edge of what was seen, so the edge does not show as steps.
    float a = smoothstep(0.3, 0.8, vis);
    float k = prev.a < 0.5 ? 1.0 : 0.35 * a;
    o = vec4(mix(prev.rgb, c.rgb, k), max(prev.a, a));
}
"""
        // Drone pass: a ray from the drone camera to the ground, a wall or the sky, painted from the cameras and memory.
        // Window depth of a point [z] metres along the view, as a perspective projection with near
        // SPLAT_NEAR and far SPLAT_FAR gives it: the drone pass and the splats meet in one depth buffer.
        const val VIEW_DEPTH = """
float viewDepth(float z) {
    float n = ${SPLAT_NEAR};
    float f = ${SPLAT_FAR};
    return clamp(0.5 + 0.5 * ((f + n) / (f - n) - 2.0 * f * n / ((f - n) * max(z, n))), 0.0, 1.0);
}
"""

        // Depth splats (D95, D97): one disc per splat, lying in the fused surface. A splat is a quad
        // (4 corners) per instance; a splat with radius 0 (dropped) or past uRange is cut.
        // Its colour is the cameras' own (V4.3): where a camera sees the splat now, each pixel of the
        // disc is that camera's pixel there, so the surface shows the video's detail, not the 8 cm
        // cell's mean; elsewhere the colour stored when it was built, graded as that camera's
        // picture now, so the two meet without a seam. The camera is chosen once a splat (its
        // centre), the clearest that faces it: the fragment shader projects into that one only.
        val SPLAT_VS = """
${CAMS}
layout(location = 0) in vec2 aCorner;
layout(location = 1) in vec4 aPosR;
layout(location = 2) in vec4 aNrm;
layout(location = 3) in vec4 aCol;
uniform vec4 uPose;
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
uniform float uRange;
uniform float uPush;
uniform float uAccum;
out vec2 vUv;
out vec4 vCol;
out vec3 vP;
out float vQ;
out float vFade;
flat out int vCam;
void main() {
    vec2 dw = aPosR.xy - uPose.xy;
    // Track frame into the car frame (the inverse of QuadRig.toWorld).
    vec3 c = vec3(dw.x * uPose.z - dw.y * uPose.w, dw.x * uPose.w + dw.y * uPose.z, aPosR.z);
    vec3 n = vec3(aNrm.x * uPose.z - aNrm.y * uPose.w, aNrm.x * uPose.w + aNrm.y * uPose.z, aNrm.z);
    float r = aPosR.w;
    // Cut: dropped splats, those only one moment saw (not believed yet), those past the range,
    // and those on the line of sight from the eye to our car (as a game camera does), so
    // nothing stands between the view and the car.
    vec3 car = vec3(0.0, 0.0, 0.8);
    vec3 sl = car - uEye;
    float u = clamp(dot(c - uEye, sl) / dot(sl, sl), 0.0, 1.0);
    bool sight = length(c - (uEye + u * sl)) < ${SPLAT_SIGHT_M} && u < 0.95;
    bool unsure = aCol.a * 255.0 < ${SPLAT_SURE_MIN}.0 - 0.5;
    if (r <= 0.0 || unsure || length(c.xy) > uRange || sight) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; }
    n = normalize(n);
    vec3 a = normalize(cross(n, abs(n.z) < 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0)));
    vec3 b = cross(n, a);
    vec3 p = c + (aCorner.x * a + aCorner.y * b) * r;
    vec3 q = p - uEye;
    // The depth pass lies a little behind the surface, so the sums take in every view of it.
    q += normalize(q) * uPush * (${SPLAT_PUSH_M} + ${SPLAT_PUSH_SHARE} * length(q));
    float z = dot(q, uFw);
    float n0 = ${SPLAT_NEAR};
    float f0 = ${SPLAT_FAR};
    gl_Position = vec4(dot(q, uRt) / uHalf.x, dot(q, uUp) / uHalf.y, (f0 + n0) / (f0 - n0) * z - 2.0 * f0 * n0 / (f0 - n0), z);
    vUv = aCorner;
    vP = p;
    // Far from the car the depth model squeezes distance, so far splats (tree tops, mostly) stand
    // in the wrong place as jagged specks: they fade out, and the walls and the haze show (D116).
    vFade = 1.0 - smoothstep(${SPLAT_FADE0_M}, ${SPLAT_FADE1_M}, length(c.xy));
    vCam = -1;
    vQ = 0.0;
    vCol = aCol;
    if (uAccum < 0.5) return;
    // The camera that sees the splat clearest now (detail as live() counts it).
    int face = 0;
    float best = -2.0;
    for (int i = 0; i < 4; i++) {
        vec3 to = c - uCamB[i].yzw;
        float ax = dot(normalize(to), uCamD[i]);
        if (ax > best) { best = ax; face = i; }
        if (length(c.xy) > ${SPLAT_LIVE_M}) continue;
        vec2 uv; float edge; float len; float th;
        if (!see(i, c, uv, edge, len, th)) continue;
        // As live() counts it: either face (the fused facing is rough in leaves).
        float f = abs(dot(n, to)) / max(len, 1e-4);
        // A camera with something clearly nearer on its line to the splat counts for less, so a
        // camera that sees it clear is taken if there is one. Not for nothing: 51–71 % of the
        // splats near the car stand behind others as a camera sees them now (built at other
        // moments: back leaves, roofs, through gaps), and their stored colour is a worse guess
        // than the camera's pixel there (measured on clip B, D100).
        float qi = edge * mix(${OCCL_PREFER}, 1.0, clearSplat(uv, len)) * uCamB[i].x / len * sqrt(max(f, 0.03)) / DETAIL;
        if (qi > vQ) { vQ = qi; vCam = i; }
    }
    // The stored colour (raw, from when it was built) graded as the camera facing it is now.
    vCol.rgb = grade(vCam >= 0 ? vCam : face, aCol.rgb);
}
"""
        val SPLAT_FS = """
${CAMS}
in vec2 vUv;
in vec4 vCol;
in vec3 vP;
in float vQ;
in float vFade;
flat in int vCam;
uniform float uAccum;
uniform float uGain;
out vec4 o;
void main() {
    float r2 = dot(vUv, vUv);
    if (r2 > 1.0) discard;
    if (uAccum < 0.5) { o = vec4(0.0); return; }
    vec3 col = vCol.rgb;
    if (vCam >= 0) {
        vec2 uv; float edge; float len; float th;
        // This pixel of the disc as the chosen camera sees it: the video's own detail.
        // Only where it agrees with the splat's own colour (fused from many views): far off it is
        // the sky beside a leaf, which drew light outlines round trees (D116).
        if (see(vCam, vP, uv, edge, len, th)) {
            vec3 lv = grade(vCam, lens(pick(uFrame, uv), th));
            float agree = 1.0 - smoothstep(${SPLAT_AGREE0}, ${SPLAT_AGREE1}, abs(dot(lv - col, vec3(0.299, 0.587, 0.114))));
            col = mix(col, lv, edge * agree * smoothstep(${SPLAT_LIVE_Q0}, ${SPLAT_LIVE_Q1}, vQ));
        }
    }
    // A flat Gaussian over the disc (22 % at its rim), more for a surer splat: neighbours blend,
    // yet a surface covers fully, so its edge is crisp instead of ghosting (V4.3).
    float w = exp(-1.5 * r2) * (0.35 + 0.65 * vCol.a) * uGain * vFade;
    o = vec4(col * w, w);
}
"""

        // The occlusion map (V4.4): each splat as a round point where camera uCam sees it, at its
        // distance from that camera (depth = distance / OCCL_FAR), into that camera's quarter.
        val OCCL_VS = """
${CAMS}
layout(location = 1) in vec4 aPosR;
layout(location = 3) in vec4 aCol;
uniform vec4 uPose;
uniform int uCam;
uniform float uPointMax;
void main() {
    vec2 dw = aPosR.xy - uPose.xy;
    vec3 c = vec3(dw.x * uPose.z - dw.y * uPose.w, dw.x * uPose.w + dw.y * uPose.z, aPosR.z);
    gl_PointSize = 1.0;
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    if (aPosR.w <= 0.0 || aCol.a * 255.0 < ${SPLAT_SURE_MIN}.0 - 0.5 || length(c.xy) > ${OCCL_RANGE}) return;
    vec2 uv; float edge; float len; float th;
    if (!see(uCam, c, uv, edge, len, th)) return;
    // Written a little behind the splat (a shadow map's bias): a surface seen at a slant does
    // not hide itself where its widened points overlap.
    float d = len + ${OCCL_BIAS_R} * aPosR.w;
    gl_Position = vec4(uv.x * 2.0 - 1.0, (1.0 - uv.y) * 2.0 - 1.0, clamp(d / ${OCCL_FAR}, 0.0, 1.0) * 2.0 - 1.0, 1.0);
    // Half as wide again as the splat, so neighbours close the gaps between them.
    gl_PointSize = clamp(3.0 * aPosR.w / len * uCamB[uCam].x * ${OCCL_SCALE}, 1.0, uPointMax);
}
"""
        const val OCCL_FS = """
out vec4 o;
void main() {
    if (length(gl_PointCoord - 0.5) > 0.5) discard;
    o = vec4(0.0);
}
"""

        // The splats' sums over the drone picture: their mean colour, fading in with their weight.
        // The live mesh (D108): track frame into the car frame, the drone camera's projection;
        // cut, like the splats, on the line of sight from the eye to our car.
        val MESH_VS = """
layout(location = 0) in vec4 aPos;
uniform vec4 uPose;
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
out vec2 vUv;
out vec3 vP;
out float vSolid;
flat out int vCam;
void main() {
    vec2 dw = aPos.xy - uPose.xy;
    vec3 c = vec3(dw.x * uPose.z - dw.y * uPose.w, dw.x * uPose.w + dw.y * uPose.z, aPos.z);
    float cam = floor(aPos.w + 0.001);
    vSolid = clamp((aPos.w - cam) * 2.0, 0.0, 1.0);
    vec3 car = vec3(0.0, 0.0, 0.8);
    vec3 sl = car - uEye;
    float u = clamp(dot(c - uEye, sl) / dot(sl, sl), 0.0, 1.0);
    bool sight = length(c - (uEye + u * sl)) < ${SPLAT_SIGHT_M} && u < 0.95;
    vec3 q = c - uEye;
    float z = dot(q, uFw);
    float n0 = ${SPLAT_NEAR};
    float f0 = ${SPLAT_FAR};
    gl_Position = sight ? vec4(2.0, 2.0, 2.0, 1.0) : vec4(dot(q, uRt) / uHalf.x, dot(q, uUp) / uHalf.y, (f0 + n0) / (f0 - n0) * z - 2.0 * f0 * n0 / (f0 - n0), z);
    vUv = vec2(0.0);
    vP = c;
    vCam = int(cam);
}
"""
        // Painted by the cameras as the ground is (D110): the one with the most detail on the spot
        // wins, one blocked by a nearer splat counts for little; else the camera that saw it.
        const val MESH_FS = """
in vec3 vP;
in float vSolid;
flat in int vCam;
// Pass 0: the solid inside, with depth. Pass 1: the edges fading out, blended over it (D111).
uniform float uPass;
uniform vec3 uEye;
void main() {
    // Far off, the depth is squeezed and the mesh is jagged bits of tree tops: it fades out (D116).
    float sv = vSolid * (1.0 - smoothstep(${MESH_FADE0_M}, ${MESH_FADE1_M}, length(vP.xy)));
    bool solid = sv > 0.98;
    if (solid != (uPass < 0.5)) discard;
    float a = solid ? 1.0 : sv;
    vec3 n = normalize(cross(dFdx(vP), dFdy(vP)));
    // Looked at from the other side than its camera saw it (D123): the underside of a tree's
    // canopy, seen by the cameras from below, drawn from above in the dark of its underside as a
    // long black ribbon. What that side looks like nobody saw; the splats and walls show there.
    if (dot(n, uCamB[vCam].yzw - vP) * dot(n, uEye - vP) < 0.0) discard;
    float vis;
    vec4 c = liveOf(vP, n, true, vis);
    if (c.a > 0.0) { o = vec4(c.rgb * a, a); return; }
    vec2 uv; float edge; float len; float th;
    if (see(vCam, vP, uv, edge, len, th)) { o = vec4(grade(vCam, lens(pick(uFrame, uv), th)) * a, a); return; }
    for (int i = 0; i < 4; i++) {
        if (i != vCam && see(i, vP, uv, edge, len, th)) { o = vec4(grade(i, lens(pick(uFrame, uv), th)) * a, a); return; }
    }
    discard;
}
"""
        const val OVER_FS = """
uniform sampler2D uScene;
in vec2 vUv;
out vec4 o;
void main() { o = texture(uScene, vUv); }
"""

        val COMPOSE_FS = """
uniform sampler2D uScene;
uniform sampler2D uAcc;
uniform float uGain;
in vec2 vUv;
out vec4 o;
void main() {
    vec3 s = texture(uScene, vUv).rgb;
    vec4 a = texture(uAcc, vUv);
    // A lone splat (weight up to 1) shows as a disc: only where splats overlap is there a surface (D111).
    // Where, is read from the sums round the pixel too (a ring about 1/240 of the screen's
    // height): specks smaller than that fade and the edge of thin leaves is soft, not jagged (D116).
    vec2 px = vec2(1.0) / vec2(textureSize(uAcc, 0));
    vec2 r = px * max(1.0, float(textureSize(uAcc, 0).y) / 240.0);
    float ring = texture(uAcc, vUv + vec2(r.x, 0.0)).a + texture(uAcc, vUv - vec2(r.x, 0.0)).a
        + texture(uAcc, vUv + vec2(0.0, r.y)).a + texture(uAcc, vUv - vec2(0.0, r.y)).a
        + texture(uAcc, vUv + r).a + texture(uAcc, vUv - r).a
        + texture(uAcc, vUv + vec2(r.x, -r.y)).a + texture(uAcc, vUv - vec2(r.x, -r.y)).a;
    float near = 0.5 * a.a + 0.5 * ring / 8.0;
    float cover = smoothstep(${SPLAT_LONE} * uGain, (${SPLAT_LONE} + 1.0) * uGain, near);
    vec3 c = a.a > 1e-5 ? a.rgb / a.a : s;
    o = vec4(mix(s, c, cover), 1.0);
}
"""

        // Paint in the owner's colour with the sky in it; windows, tyres, wheels, lamps and trim keep theirs.
        val CAR_FS = """
uniform vec3 uEye;
uniform vec3 uCarColor;
uniform sampler2D uCarMask; // on the body: red windows, green black trim, blue lamps
in vec3 vPos;
in vec3 vN;
flat in float vMat;
flat in float vExtra;
void main() {
    const vec3 sun = vec3(0.42, -0.30, 0.86);
    vec3 n = normalize(vN);
    vec3 v = normalize(uEye - vPos);
    vec3 r = reflect(-v, n);
    vec3 env = skyOf(r);
    float diff = max(dot(n, sun), 0.0);
    float fres = pow(1.0 - clamp(dot(v, n), 0.0, 1.0), 3.0);
    float gloss = pow(max(dot(r, sun), 0.0), 40.0);
    vec3 glass = vec3(0.06, 0.08, 0.10) + env * (0.20 + 0.50 * fres);
    vec3 trim = vec3(0.04) + vec3(0.05) * diff;
    vec3 head = vec3(0.80, 0.82, 0.80) * (0.6 + 0.4 * diff) + gloss;
    vec3 tail = vec3(0.70, 0.06, 0.05) * (0.6 + 0.4 * diff) + env * 0.08;
    vec3 col;
    if (vMat < 9.5) {
        vec3 paint = uCarColor * (0.30 + 0.70 * diff) + vec3(0.9) * gloss;
        col = mix(paint, env, 0.08 + 0.40 * fres);
        vec3 mk = texture(uCarMask, vUv).rgb;
        col = mix(col, trim, mk.g);
        col = mix(col, glass, mk.r);
        col = mix(col, vExtra > 0.5 ? head : tail, mk.b);
    } else if (vMat < 10.5) col = glass;
    else if (vMat < 11.5) col = vec3(0.05) + vec3(0.06) * diff;
    else if (vMat < 12.5) col = vec3(0.45) + vec3(0.25) * diff + 0.5 * gloss;
    else if (vMat < 13.5) col = tail;
    else if (vMat < 14.5) col = vec3(0.85) * (0.55 + 0.45 * diff);
    else if (vMat < 15.5) col = trim;
    else if (vMat < 16.5) col = head;
    else col = vec3(0.50) + vec3(0.20) * diff + env * 0.3 + gloss;
    o = vec4(col, 1.0);
}
"""
        val DRONE_FS = """
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
uniform float uSplatsOn;
// 1: the surround bowl (D129), 0: the measured 3D world.
uniform float uBowl;
${VIEW_DEPTH}

// The surround bowl (D129): flat road out to ${SurroundShape.FLAT_M} m from our car's sides (nearer
// where something stands, D131), then a wall
// rising with the square of the distance, as factory 360° camera systems wrap their pictures.
// Every point of it is painted with what the cameras see along that line, so nothing is
// invented: what stands near the car leans over the road, but nothing breaks into pieces.
vec3 bowlN(vec2 xy) {
    const float h = 0.02;
    float gx = bowlH(xy + vec2(h, 0.0)) - bowlH(xy - vec2(h, 0.0));
    float gy = bowlH(xy + vec2(0.0, h)) - bowlH(xy - vec2(0.0, h));
    return normalize(vec3(-gx / (2.0 * h), -gy / (2.0 * h), 1.0));
}
// Distance along the ray to where, having been inside the bowl, it leaves through the bowl's
// surface (1e9 if it never does): seen from outside, the bowl's wall is looked through.
float bowlHit(vec3 e, vec3 d) {
    float t = 0.0;
    bool inside = e.z > bowlH(e.xy);
    float tp = 0.0;
    for (int k = 0; k < 110; k++) {
        tp = t;
        t += max(0.03, t * 0.05);
        if (t > 90.0) return 1e9;
        vec3 p = e + t * d;
        float f = p.z - bowlH(p.xy);
        if (!inside) { inside = f > 0.0; continue; }
        if (f <= 0.0) {
            float a = tp, b = t;
            for (int j = 0; j < 8; j++) {
                float m = 0.5 * (a + b);
                vec3 q = e + m * d;
                if (q.z - bowlH(q.xy) > 0.0) a = m; else b = m;
            }
            return b;
        }
    }
    return 1e9;
}

// What the bowl shows at p: the shared stitching, with the seam's measured exposure.
${STITCH}
vec4 bowlSee(vec3 p) {
    return stitched(p, ${SEAM_AT}, vec4(1.0));
}

// What shows where no lens reaches, up above (D133): a sky, pale in the measured horizon colour
// where it meets the picture and deepening to a soft blue at the top of the screen. The view looks
// down, so this goes by the height on the screen (up, 0..1), not by the ray.
vec3 skyAbove(vec3 d, float up) {
    vec3 low = skyOf(vec3(d.xy, 0.0));
    float lum = dot(low, vec3(0.299, 0.587, 0.114));
    // Bright enough to read as sky also where the horizon is dark trees or walls.
    low = mix(vec3(max(lum, 0.72)), vec3(0.80, 0.85, 0.90), 0.6);
    vec3 sky = mix(low, vec3(0.53, 0.67, 0.84), smoothstep(0.55, 1.0, up));
    // At dusk and night the sky the cameras see is dark, and so is this one.
    vec4 z = texelFetch(uSky, ivec2(0, 1), 0);
    float day = z.a < 0.5 ? 1.0 : smoothstep(0.10, 0.50, dot(z.rgb, vec3(0.299, 0.587, 0.114)));
    return sky * mix(0.18, 1.0, day);
}

// The mean colour of the ground round the car, as all four cameras see it, graded (D120).
vec3 groundHaze() {
    vec3 t = vec3(0.0);
    for (int i = 0; i < 4; i++) { vec3 m = texelFetch(uStats, ivec2(i, 0), 0).rgb; t += m * m; }
    return gradeMean(0.25 * t);
}

void main() {
    vec2 ndc = vUv * 2.0 - 1.0;
    vec3 d = normalize(uFw + ndc.x * uHalf.x * uRt + ndc.y * uHalf.y * uUp);
    vec3 e = uEye;
    vec3 col = vec3(0.0);
    float tp = 1e9;
    float td = 1e9;
    float vis;
    float tb = uBowl > 0.5 ? bowlHit(e, d) : 1e9;
    if (uBowl > 0.5) {
        if (tb < 1e8 && (e + tb * d).z < ${BOWL_TOP_M}) {
            vec3 p = e + tb * d;
            vec4 c = bowlSee(p);
            // The memory only where no camera sees the road now (under and right beside our car,
            // D130): mixed over what the cameras see, it drew passing cars and things twice and a
            // round patch of another colour round the car.
            vec4 m = memory(p.xy);
            float live = smoothstep(0.02, 0.35, c.a);
            vec2 q = max(abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0);
            // Right beside our car the remembered road, softly giving way to the cameras.
            float beside = 1.0 - smoothstep(0.2, 0.9, length(q * vec2(1.4, 1.0)));
            float mem = max(1.0 - live, beside) * smoothstep(0.0, 0.5, m.a) * (1.0 - smoothstep(0.3, 1.0, p.z));
            vec3 seen = c.a > 0.0 ? mix(c.rgb, m.rgb, mem) : m.rgb;
            // Where the lenses' cover ends, high up, the edge is wide and soft.
            float known = max(smoothstep(0.0, mix(0.2, 0.9, smoothstep(0.4, 1.8, p.z)), c.a), mem);
            // Where no lens reaches: the ground's own colour low down, the sky's higher up.
            vec3 above = skyAbove(d, vUv.y);
            vec3 none = mix(groundHaze(), above, smoothstep(0.3, 2.5, p.z));
            col = mix(none, seen, known);
            // A soft shade where our car stands, not a black ring.
            col *= mix(0.75, 1.0, smoothstep(0.0, 0.45, length(q)));
            // Far out on the viewer's own side, seen almost from above the rim, the picture is
            // only long streaks: it fades to the road's colour (D130).
            float behind = dot(p.xy, -normalize(uFw.xy)) - ${QuadRig.BODY_Y};
            col = mix(col, groundHaze(), smoothstep(${NEAR_FADE0_M}, ${NEAR_FADE1_M}, behind));
            // The top of the bowl goes softly into the sky, with no cut edge.
            col = mix(col, above, smoothstep(${BOWL_SOFT_M}, ${BOWL_TOP_M}, p.z));
            tp = tb; td = tb;
        } else {
            col = skyAbove(d, vUv.y);
        }
    } else {
    float tg = d.z < -1e-4 ? -e.z / d.z : 1e9;
    float tw = wallHit(e, d, min(tg, reach(d)));
    // A wall: something standing up, or the edge of the free ground. Painted only where the
    // cameras see it now or saw it before; where none did, the view goes on past it (to the
    // ground behind, or the sky). It was filled with the sky's colour there, which stood as tall
    // grey slabs and white poles round the car (V4.1).
    float wa = 0.0;
    vec3 wcol = vec3(0.0);
    if (tw > 0.0) {
        vec3 p = e + tw * d;
        // A wall stands only so high (D114): a near one is the side of a car or a hedge, a far one
        // may be a house. Above that the cameras saw only what was behind and over it, which drawn
        // on the wall stood as tall smeared sheets; the view goes on past it there.
        float top = ${WALL_TOP0} + ${WALL_TOP_PER_M} * length(p.xy);
        float keep = (1.0 - smoothstep(top, top + 1.0, p.z)) * smoothstep(${WALL_FACING0}, ${WALL_FACING1}, wallFacing(p.xy));
        vec4 c = liveOf(p, vec3(-normalize(p.xy), 0.0), false, vis);
        vec4 en = texture(uEnv, envUv(p));
        float cover = smoothstep(0.05, 0.9, en.a);
        float now = smoothstep(0.0, 0.45, vis);
        vec3 known = mix(en.rgb, c.rgb, cover > 0.0 ? now : 1.0);
        float ka = max(now, cover);
        wcol = known;
        // Only where something was found standing (D120): the edge of the free ground alone is no
        // wall; drawn, it was a tall sheet of smeared camera paint or sky round the car.
        wa = ka * keep * smoothstep(0.3, 0.8, solid(p.xy));
        tp = tw;
    }
    // How far the surface drawn here is, for the splats drawn after (D95): the ground and our car
    // hide what is behind them; the walls are a guess, so with splats they hide nothing.
    if (wa > 0.995) {
        if (uSplatsOn < 0.5) td = tw;
        col = wcol;
    } else if (tg < 1e8) {
        // The ground: the cameras now and the memory, each by the detail it has here, so the
        // two meet without an edge. Under our car only the memory knows.
        vec3 p = e + tg * d;
        vec4 c = live(p, vec3(0.0, 0.0, 1.0), vis);
        vec4 m = memory(p.xy);
        // Ground behind something standing (a parked car, a wall) is hidden from the cameras, all at
        // our car: what they show along that line is the thing, which painted the road behind it in
        // its colour (D114). There only the memory knows the ground.
        vec2 ws = wallsAt(p.xy).xy;
        float behind = ws.y * (1.0 - smoothstep(-1.0, 0.0, ws.x - length(p.xy)));
        // Far off, a camera 1 m up sees the ground nearly edge-on, and what it shows there is mostly
        // things standing up laid flat: long streaks pointing away from the car. It fades into the
        // haze from ${LIVE_FAR0_M} to ${LIVE_FAR1_M} m (D121).
        float wl = c.a * c.a * (1.0 - behind) * (1.0 - smoothstep(${LIVE_FAR0_M}, ${LIVE_FAR1_M}, length(p.xy)));
        float wm = m.a * m.a * 0.8;
        // Where neither knows the spot well (far off, seen only smeared into streaks), the horizon's
        // colour that way, as haze, reached gradually so there is no edge (D111). Mostly the
        // ground's own mean colour (D120): the sky's light grey stood as pale fog over the road.
        vec3 haze = mix(groundHaze(), skyOf(normalize(vec3(p.xy - e.xy, 0.0))), 0.25);
        col = mix(haze, (c.rgb * wl + m.rgb * wm) / max(wl + wm, 1e-6), smoothstep(0.0, ${GROUND_KNOWN}, wl + wm));
        vec2 q = max(abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0);
        col *= mix(0.45, 1.0, smoothstep(0.0, 0.7, length(q)));
        col = mix(col, wcol, wa);
        if (wa < 0.5) { tp = tg; td = tg; }
    } else {
        col = mix(skyOf(d), wcol, wa);
    }
    }
    o = vec4(col, 1.0);
    gl_FragDepth = td > 1e8 ? 1.0 : viewDepth(td * dot(d, uFw));
}
"""
    }
}
