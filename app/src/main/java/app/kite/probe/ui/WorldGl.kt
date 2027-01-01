package app.kite.probe.ui

import android.opengl.GLUtils
import android.graphics.BitmapFactory
import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import android.opengl.GLES30
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.CarModel
import app.kite.probe.domain.usecase.Mat
import app.kite.probe.domain.usecase.RoadGraph
import app.kite.probe.domain.usecase.ChaseCamera
import app.kite.probe.domain.usecase.Mat4
import app.kite.probe.domain.usecase.MeshBuilder
import app.kite.probe.domain.usecase.Terrain
import app.kite.probe.domain.usecase.WorldBuild
import app.kite.probe.domain.usecase.WorldGeometry
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.domain.usecase.WorldLighting
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max

/**
 * The realistic world view (D77): the map around the car drawn on the GPU with OpenGL ES 3 —
 * sunlight and shadows, a sky with clouds, haze, and materials painted by the shaders
 * (asphalt, lane paint, laterite, grass, plaster, roof tiles, palms, glossy paint). No image
 * files: every surface is drawn by code in `assets/world/`.
 *
 * Falls back to the Canvas view ([WorldCanvas]) on devices without ES 3, or after any GL error.
 */
object WorldGl {
    /** Set after a GL failure: the rest of this run uses the Canvas view. */
    var failed by mutableStateOf(false)
        private set

    fun supported(context: Context): Boolean {
        if (failed) return false
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }

    internal fun fail(why: String) {
        AppLog.i("World", "GPU view off, using the simple view: $why")
        Handler(Looper.getMainLooper()).post { failed = true }
    }
}

/**
 * A [TextureView] with its own GL thread that draws [renderer] on request. Not GLSurfaceView: on
 * Android 10 (the car unit) a SurfaceView can crash natively when it moves after its surface is
 * gone (seen in the crash check while swiping pages). A TextureView draws inside the view tree,
 * so the gauges over it, page swipes and scaling all behave like any other view.
 */
internal class WorldTextureView(context: Context, private val renderer: WorldRenderer) :
    TextureView(context), TextureView.SurfaceTextureListener {
    @Volatile private var thread: GlThread? = null

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    fun requestRender() {
        thread?.requestRender()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread = GlThread(st, renderer, w, h).also { it.start() }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        val w = scaled(width); val h = scaled(height)
        st.setDefaultBufferSize(w, h)
        thread?.resize(w, h)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val free = thread?.finish() ?: true
        thread = null
        // Still drawing after the wait: the thread frees the surface itself when it is done.
        return free
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    /** Draw at a lower resolution; the view scales it up. Kind to budget GPUs. */
    private fun scaled(px: Int) = (px * RENDER_SCALE).toInt().coerceAtLeast(1)

    companion object {
        const val RENDER_SCALE = 0.75f
    }
}

/** The GL thread: an EGL context on the TextureView's surface; draws when asked. */
private class GlThread(
    private val texture: SurfaceTexture,
    private val renderer: WorldRenderer,
    private var width: Int,
    private var height: Int,
) : Thread("world-gl") {
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var dirty = true
    private var resized = true
    private var exit = false
    private var done = false
    private var releaseSurface = false

    fun requestRender() = lock.withLock { dirty = true; wake.signalAll() }
    fun resize(w: Int, h: Int) = lock.withLock { width = w; height = h; resized = true; dirty = true; wake.signalAll() }

    /**
     * Stops the thread and waits for it, so the surface is released before Android frees it.
     * False when it has not stopped yet: then it releases [texture] itself.
     */
    fun finish(): Boolean {
        lock.withLock { exit = true; wake.signalAll() }
        try { join(2000) } catch (_: InterruptedException) { }
        return lock.withLock {
            if (!done) {
                releaseSurface = true
                AppLog.i("World", "The 3D view is slow to stop")
            }
            done
        }
    }

    override fun run() {
        AppLog.i("draw", "3D map drawing starts")
        var display = EGL14.EGL_NO_DISPLAY
        var context = EGL14.EGL_NO_CONTEXT
        var surface = EGL14.EGL_NO_SURFACE
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize failed" }
            val config = chooseConfig(display)
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
            )
            check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3 context: 0x${Integer.toHexString(EGL14.eglGetError())}" }
            surface = EGL14.eglCreateWindowSurface(display, config, texture, intArrayOf(EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE) { "no window surface: 0x${Integer.toHexString(EGL14.eglGetError())}" }
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed" }
            renderer.surfaceCreated()
            while (true) {
                var w = 0; var h = 0; var size = false
                lock.withLock {
                    while (!exit && !dirty) wake.await()
                    if (exit) return
                    dirty = false
                    if (resized) { resized = false; size = true; w = width; h = height }
                }
                if (size) renderer.surfaceChanged(w, h)
                renderer.drawFrame()
                if (!EGL14.eglSwapBuffers(display, surface)) {
                    val e = EGL14.eglGetError()
                    // A lost context or a gone surface: stop; the view starts a new thread if it comes back.
                    if (e == EGL14.EGL_CONTEXT_LOST || e == EGL14.EGL_BAD_SURFACE || e == EGL14.EGL_BAD_NATIVE_WINDOW) return
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            WorldGl.fail("GL thread: ${t.message}")
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
            AppLog.i("draw", "3D map drawing stopped")
            lock.withLock {
                done = true
                if (releaseSurface) texture.release()
            }
        }
    }

    /** RGB888 with a 24-bit depth buffer and 4× multisampling, or the best the device has. */
    private fun chooseConfig(display: EGLDisplay): EGLConfig {
        for (attribs in TRIES) {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0 && configs[0] != null) {
                return configs[0]!!
            }
        }
        throw IllegalStateException("no EGL config for OpenGL ES 3")
    }

    private companion object {
        const val ES3 = 0x40 // EGL_OPENGL_ES3_BIT_KHR
        val TRIES = arrayOf(
            intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 24,
                EGL14.EGL_RENDERABLE_TYPE, ES3, EGL14.EGL_SAMPLE_BUFFERS, 1, EGL14.EGL_SAMPLES, 4, EGL14.EGL_NONE),
            intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 24,
                EGL14.EGL_RENDERABLE_TYPE, ES3, EGL14.EGL_NONE),
            intArrayOf(EGL14.EGL_RED_SIZE, 5, EGL14.EGL_GREEN_SIZE, 6, EGL14.EGL_BLUE_SIZE, 5, EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, ES3, EGL14.EGL_NONE),
        )
    }
}

/**
 * Draws the world. The main thread hands it the car's pose with [setPose]; the world mesh is
 * built on a worker thread whenever the car has moved [REBUILD_M] from the last build.
 */
internal class WorldRenderer(
    private val assets: AssetManager,
    private val index: WorldIndex,
    private val requestRender: () -> Unit,
) {
    // The pose, written by the main thread.
    private val lock = Any()
    private var pX = 0f; private var pY = 0f; private var pH = 0f
    private var pNight = false; private var pHas = false
    private var pColor = 0xFFB8BEC6.toInt()
    private var pHorizon = 0.3f; private var pCar = 0.56f

    fun setPose(x: Float, y: Float, heading: Float, night: Boolean, color: Int, horizonFrac: Float, carFrac: Float) {
        synchronized(lock) {
            pX = x; pY = y; pH = heading; pNight = night; pColor = color
            pHorizon = horizonFrac; pCar = carFrac; pHas = true
        }
    }

    // Building the world mesh off the GL thread.
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        // Just below normal: the lowest priority starved it on a busy device (the first picture came late).
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE); r.run() }, "world-build").apply { isDaemon = true }
    }
    private val ready = AtomicReference<WorldBuild?>(null)
    @Volatile private var building = false
    private var buildFailures = 0
    // What the GPU buffers hold (the mesh itself is dropped after the upload, to spare memory).
    private var shown = false
    private var shownOx = 0f; private var shownOy = 0f
    private var shownQuick = false
    private var shownLandHalf = 0f

    /** The route of the directions as x, y pairs in the map's metres, or null. */
    @Volatile private var route: FloatArray? = null
    private var routeDrawn: FloatArray? = null
    private var routeOx = 0f; private var routeOy = 0f
    private var routeVao = 0; private var routeVbo = 0; private var routeCount = 0

    fun setRoute(xy: FloatArray?) {
        route = xy
    }

    fun release() {
        worker.shutdownNow()
    }

    // GL objects (valid for the current context only).
    private lateinit var world: Prog
    private lateinit var shadow: Prog
    private lateinit var sky: Prog
    private var worldVao = 0; private var worldVbo = 0; private var worldCount = 0; private var flatCount = 0; private var groundCount = 0
    private var terrain = Terrain.flat()
    private var carVao = 0; private var carCount = 0
    private var carMask = 0
    private var chevVao = 0; private var chevCount = 0
    private var skyVao = 0
    private var landTex = 0
    private var shadowTex = 0; private var shadowFbo = 0
    private var width = 1; private var height = 1
    private var dead = false
    private var checked = false
    private var staging: ByteBuffer? = null

    // Per-frame scratch, allocated once.
    private val cam = ChaseCamera()
    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)
    private val inv = FloatArray(16)
    private val lvp = FloatArray(16)
    private val carM = FloatArray(16)
    private val ident = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    private var light = WorldLighting(false)

    /** A new GL context: create every GL object again (the world mesh is uploaded again too). */
    fun surfaceCreated() {
        try {
            dead = false
            checked = false
            val common = asset("common.glsl")
            world = Prog(asset("world.vert"), common + asset("world.frag"))
            shadow = Prog(asset("shadow.vert"), common + asset("shadow.frag"))
            sky = Prog(asset("sky.vert"), common + asset("sky.frag"))

            val car = CarModel.decode(assets.open(CarModel.ASSET).use { it.readBytes() })
            carVao = meshVao(upload(0, car))
            carCount = car.size / MeshBuilder.STRIDE
            carMask = gen { GLES30.glGenTextures(1, it, 0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, carMask)
            texParams(GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            val mask = assets.open(CarModel.MASK).use { BitmapFactory.decodeStream(it) } ?: error("no car mask")
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, mask, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            mask.recycle()
            val chev = CarModel.chevrons()
            chevVao = meshVao(upload(0, chev))
            chevCount = chev.size / MeshBuilder.STRIDE
            worldVbo = genBuffer()
            worldVao = meshVao(worldVbo)
            worldCount = 0
            routeVbo = genBuffer()
            routeVao = meshVao(routeVbo)
            routeCount = 0
            routeDrawn = null

            val tri = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
            val skyVbo = upload(0, tri)
            skyVao = gen { GLES30.glGenVertexArrays(1, it, 0) }
            GLES30.glBindVertexArray(skyVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
            GLES30.glBindVertexArray(0)

            landTex = gen { GLES30.glGenTextures(1, it, 0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, landTex)
            texParams(GLES30.GL_NEAREST)

            shadowTex = gen { GLES30.glGenTextures(1, it, 0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, SHADOW, SHADOW, 0,
                GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null,
            )
            texParams(GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
            shadowFbo = gen { GLES30.glGenFramebuffers(1, it, 0) }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowTex, 0)
            GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
            GLES30.glReadBuffer(GLES30.GL_NONE)
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "shadow framebuffer incomplete: 0x${status.toString(16)}" }
            shown = false // a new context has empty buffers: build again
            AppLog.i("World", "GPU view ready: ${GLES30.glGetString(GLES30.GL_RENDERER)}")
        } catch (t: Throwable) {
            die("setup: ${t.message}")
        }
    }

    fun surfaceChanged(w: Int, h: Int) {
        width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
        GLES30.glViewport(0, 0, width, height)
    }

    fun drawFrame() {
        if (dead) {
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        try {
            draw()
        } catch (t: Throwable) {
            die("draw: ${t.message}")
        }
    }

    private fun draw() {
        val x: Float; val y: Float; val h: Float; val night: Boolean; val color: Int; val hf: Float; val cf: Float
        synchronized(lock) {
            if (!pHas) { clearToFog(); return }
            x = pX; y = pY; h = pH; night = pNight; color = pColor; hf = pHorizon; cf = pCar
        }
        if (light.night != night) light = WorldLighting(night)
        ready.getAndSet(null)?.let { uploadWorld(it) }
        if (!building && (!shown || shownQuick || abs(x - shownOx) > REBUILD_M || abs(y - shownOy) > REBUILD_M)) {
            startBuild(x, y, quick = !shown)
        }
        if (!shown) { clearToFog(); return }

        val ox = shownOx; val oy = shownOy
        val lx = x - ox; val ly = y - oy
        cam.aim(x, y, h, width.toFloat(), height.toFloat(), hf, cf)
        // On real ground (D84): the car stands on the road and leans with it; the camera rides
        // behind at the ground's height and tilts with the road ahead.
        val t = terrain
        var carZ = 0f; var pitch = 0f; var roll = 0f; var tilt = 0f
        if (t.real) {
            val fx = cam.fx; val fy = cam.fy
            carZ = t.at(lx, ly) + WorldGeometry.TERRAIN_LIFT + 0.08f
            pitch = atanDeg(t.grade(lx, ly, fx, fy, 1.6f))
            roll = atanDeg(-t.grade(lx, ly, cam.rx, cam.ry, 0.8f))
            tilt = 0.55f * atanDeg(t.grade(lx + fx * 6f, ly + fy * 6f, fx, fy, 12f))
            val ex = cam.eyeX - ox; val ey = cam.eyeY - oy
            val under = t.at(ex, ey)
            cam.raise(max(0.5f * (carZ + under), under + 1.4f - 3f))
        }
        cam.viewMatrix(view, ox, oy)
        Mat4.tiltView(view, tilt)
        cam.projectionMatrix(proj, NEAR, FAR)
        Mat4.multiply(vp, proj, view)
        Mat4.invert(inv, vp)
        light.shadowMatrix(lvp, lx, ly, cz = carZ)
        Mat4.car(carM, lx, ly, h, carZ, pitch, roll)

        // 1. Shadow map: depth seen from the sun, around the car.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, SHADOW, SHADOW)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        shadow.use()
        shadow.mat("uLightVP", lvp)
        shadow.mat("uModel", ident)
        drawMesh(worldVao, worldCount)
        shadow.mat("uModel", carM)
        drawMesh(carVao, carCount)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)

        // 2. Sky.
        val f = light.fog
        GLES30.glClearColor(f[0], f[1], f[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        sky.use()
        sky.mat("uInvViewProj", inv)
        sky.vec3("uSunDir", light.sun)
        sky.vec3("uZenith", light.zenith)
        sky.vec3("uHorizon", light.horizon)
        sky.vec3("uSunColor", light.sunColor)
        sky.vec2("uCloudShift", ox, oy)
        sky.float("uNight", if (night) 1f else 0f)
        GLES30.glBindVertexArray(skyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // 3. The world, the arrows on the road, the car.
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        world.use()
        world.mat("uViewProj", vp)
        world.mat("uLightVP", lvp)
        world.vec3("uEye", cam.eyeX - ox, cam.eyeY - oy, cam.eyeZ)
        world.vec3("uSunDir", light.sun)
        world.vec3("uSunColor", light.sunColor)
        world.vec3("uSkyColor", light.skyLight)
        world.vec3("uBounce", light.bounce)
        world.vec3("uFogColor", light.fog)
        world.float("uFogDensity", light.fogDensity)
        world.vec3("uCarColor", ((color shr 16) and 255) / 255f, ((color shr 8) and 255) / 255f, (color and 255) / 255f)
        world.float("uNight", if (night) 1f else 0f)
        world.vec2("uOrigin", ox, oy)
        world.float("uLandHalf", shownLandHalf)
        world.float("uShadowTexel", 1f / SHADOW)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, landTex)
        world.int("uLand", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        world.int("uShadow", 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, carMask)
        world.int("uCarMask", 2)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        world.mat("uModel", ident)
        GLES30.glBindVertexArray(worldVao)
        if (groundCount > 0) {
            // Real ground (D84): the ground with depth, then shoulders and roads in order, tested
            // against it but not written, pulled a little toward the eye; hills hide roads behind them.
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, groundCount)
            if (flatCount > groundCount) {
                GLES30.glDepthMask(false)
                GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
                GLES30.glPolygonOffset(-1f, -4f)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, groundCount, flatCount - groundCount)
                GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
                GLES30.glDepthMask(true)
            }
        } else {
            // Flat map: flat layers in order, without depth (they lie under everything else), then the rest.
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            if (flatCount > 0) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, flatCount)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        }
        if (worldCount > flatCount) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, flatCount, worldCount - flatCount)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        val way = route
        if (way !== routeDrawn || ox != routeOx || oy != routeOy) buildRoute(way, ox, oy)
        if (routeCount > 0) {
            // The way ahead lies on the road; the arrows would only repeat it.
            drawMesh(routeVao, routeCount)
        }
        world.mat("uModel", carM)
        if (routeCount == 0) drawMesh(chevVao, chevCount)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        drawMesh(carVao, carCount)
        GLES30.glBindVertexArray(0)

        if (!checked) {
            checked = true
            val bits = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_DEPTH_BITS, bits, 0)
            GLES30.glGetIntegerv(GLES30.GL_SAMPLES, bits, 1)
            AppLog.i("World", "first frame ${width}x$height, depth ${bits[0]} bits, ${bits[1]}x samples, $worldCount vertices ($flatCount flat, $groundCount ground, terrain ${if (terrain.real) "real" else "flat"})")
            val e = GLES30.glGetError()
            if (e != GLES30.GL_NO_ERROR) die("GL error 0x${e.toString(16)} on the first frame")
        }
    }

    private fun startBuild(x: Float, y: Float, quick: Boolean) {
        building = true
        try {
            worker.execute {
                try {
                    val t0 = System.nanoTime()
                    val b = WorldGeometry.build(index, x, y, quick, WorldGeometry.maxReach(Runtime.getRuntime().maxMemory()))
                    ready.set(b)
                    buildFailures = 0
                    AppLog.i("World", "built${if (quick) " (quick)" else ""} ${b.mesh.vertices} vertices, ${b.buildings} buildings, ${b.trees} trees${if (b.terrain.real) ", real ground" else ""} in ${(System.nanoTime() - t0) / 1_000_000} ms")
                } catch (t: Throwable) {
                    if (++buildFailures >= 3) die("building the world: ${t.message}")
                } finally {
                    building = false
                    requestRender()
                }
            }
        } catch (t: Throwable) {
            building = false // the worker was shut down: the view is going away
        }
    }

    /** A ribbon along the route near the build origin, lying on the ground. Made only when either changes. */
    private fun buildRoute(way: FloatArray?, ox: Float, oy: Float) {
        routeDrawn = way
        routeOx = ox; routeOy = oy
        routeCount = 0
        if (way == null) return
        val mb = MeshBuilder(512)
        var i = 0
        while (i + 3 < way.size && mb.vertices < ROUTE_VERTICES) {
            val ax = way[i] - ox; val ay = way[i + 1] - oy
            val bx = way[i + 2] - ox; val by = way[i + 3] - oy
            i += 2
            if (minOf(abs(ax), abs(bx)) > ROUTE_REACH_M || minOf(abs(ay), abs(by)) > ROUTE_REACH_M) continue
            val len = RoadGraph.dist(ax, ay, bx, by)
            if (len < 0.05f) continue
            // Half a ribbon width sideways; short pieces so it follows the ground.
            val sx = (by - ay) / len * ROUTE_HALF_M; val sy = -(bx - ax) / len * ROUTE_HALF_M
            val pieces = (len / 8f).toInt() + 1
            for (k in 0 until pieces) {
                val t0 = k.toFloat() / pieces; val t1 = (k + 1).toFloat() / pieces
                val x0 = ax + (bx - ax) * t0; val y0 = ay + (by - ay) * t0
                val x1 = ax + (bx - ax) * t1; val y1 = ay + (by - ay) * t1
                val z0 = (if (terrain.real) terrain.at(x0, y0) + WorldGeometry.TERRAIN_LIFT else 0f) + 0.25f
                val z1 = (if (terrain.real) terrain.at(x1, y1) + WorldGeometry.TERRAIN_LIFT else 0f) + 0.25f
                mb.quad(
                    x0 + sx, y0 + sy, z0, 1f, 0f, x1 + sx, y1 + sy, z1, 1f, 1f,
                    x1 - sx, y1 - sy, z1, 0f, 1f, x0 - sx, y0 - sy, z0, 0f, 0f,
                    0f, 0f, 1f, Mat.ROUTE, 0f,
                )
            }
        }
        if (mb.vertices == 0) return
        val data = mb.toArray()
        val buf = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
        buf.asFloatBuffer().put(data)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, routeVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, buf, GLES30.GL_STATIC_DRAW)
        routeCount = mb.vertices
    }

    /** Uploads a build chunk by chunk through one small buffer, then forgets the mesh. */
    private fun uploadWorld(b: WorldBuild) {
        val mesh = b.mesh
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, worldVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices * MeshBuilder.STRIDE * 4, null, GLES30.GL_STATIC_DRAW)
        var offset = 0
        for (i in 0 until mesh.chunkCount) {
            val n = mesh.floatsIn(i)
            if (n == 0) continue
            var buf = staging
            if (buf == null || buf.capacity() < n * 4) {
                buf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
                staging = buf
            }
            buf!!.clear()
            buf.asFloatBuffer().put(mesh.chunk(i), 0, n)
            buf.position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, offset, n * 4, buf)
            offset += n * 4
        }
        worldCount = mesh.vertices
        flatCount = b.flatVertices.coerceIn(0, worldCount)
        groundCount = b.groundVertices.coerceIn(0, flatCount)
        terrain = b.terrain
        val land = b.land
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, landTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, land.size, land.size, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(land.kind),
        )
        shown = true
        shownOx = b.ox; shownOy = b.oy
        shownQuick = b.quick
        shownLandHalf = land.half
    }

    private fun clearToFog() {
        val f = light.fog
        GLES30.glClearColor(f[0], f[1], f[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
    }

    private fun die(why: String) {
        if (dead) return
        dead = true
        WorldGl.fail(why)
    }

    private fun atanDeg(grade: Float): Float = (atan(grade.toDouble()) * 180.0 / PI).toFloat()

    private fun drawMesh(vao: Int, count: Int) {
        if (count == 0) return
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
    }

    private fun asset(name: String): String = assets.open("world/$name").bufferedReader().use { it.readText() }

    private fun upload(buffer: Int, data: FloatArray): Int {
        val id = if (buffer != 0) buffer else genBuffer()
        val fb: FloatBuffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data).position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, fb, GLES30.GL_STATIC_DRAW)
        return id
    }

    private fun genBuffer(): Int = gen { GLES30.glGenBuffers(1, it, 0) }

    /** A vertex array for a mesh buffer: position, normal, uv, material, extra (10 floats). */
    private fun meshVao(vbo: Int): Int {
        val vao = gen { GLES30.glGenVertexArrays(1, it, 0) }
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val stride = MeshBuilder.STRIDE * 4
        val sizes = intArrayOf(3, 3, 2, 1, 1)
        var offset = 0
        for (i in sizes.indices) {
            GLES30.glEnableVertexAttribArray(i)
            GLES30.glVertexAttribPointer(i, sizes[i], GLES30.GL_FLOAT, false, stride, offset)
            offset += sizes[i] * 4
        }
        GLES30.glBindVertexArray(0)
        return vao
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

    /** A linked program with its uniform locations looked up once each. */
    private class Prog(vs: String, fs: String) {
        val id: Int
        private val loc = HashMap<String, Int>()

        init {
            val v = compile(GLES30.GL_VERTEX_SHADER, HEADER + vs)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, HEADER + fs)
            id = GLES30.glCreateProgram()
            GLES30.glAttachShader(id, v)
            GLES30.glAttachShader(id, f)
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(id) }
            GLES30.glDeleteShader(v)
            GLES30.glDeleteShader(f)
        }

        fun use() = GLES30.glUseProgram(id)
        private fun u(name: String): Int = loc[name] ?: GLES30.glGetUniformLocation(id, name).also { loc[name] = it }
        fun mat(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(u(name), 1, false, m, 0)
        fun vec3(name: String, v: FloatArray) = GLES30.glUniform3f(u(name), v[0], v[1], v[2])
        fun vec3(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(u(name), x, y, z)
        fun vec2(name: String, x: Float, y: Float) = GLES30.glUniform2f(u(name), x, y)
        fun float(name: String, x: Float) = GLES30.glUniform1f(u(name), x)
        fun int(name: String, x: Int) = GLES30.glUniform1i(u(name), x)

        private fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "compile: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }

        companion object {
            const val HEADER = "#version 300 es\nprecision highp float;\nprecision highp int;\n"
        }
    }

    companion object {
        /** Build the world again when the car is this far (metres, along x or y) from the last build. */
        const val REBUILD_M = 160f
        const val ROUTE_REACH_M = 700f
        const val ROUTE_HALF_M = 1.3f
        const val ROUTE_VERTICES = 6000
        const val SHADOW = 2048
        const val NEAR = 0.8f
        const val FAR = 4000f
    }
}
