package app.kite.probe.ui

import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.CarModel
import app.kite.probe.domain.usecase.ChaseCamera
import app.kite.probe.domain.usecase.Mat4
import app.kite.probe.domain.usecase.MeshBuilder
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
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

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

/** Picks an RGB888 config with a 24-bit depth buffer and 4× multisampling, or the best it can get. */
internal class WorldConfigChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for (attribs in TRIES) {
            val count = IntArray(1)
            val configs = arrayOfNulls<EGLConfig>(1)
            if (egl.eglChooseConfig(display, attribs, configs, 1, count) && count[0] > 0 && configs[0] != null) {
                return configs[0]!!
            }
        }
        throw IllegalStateException("no EGL config for OpenGL ES 3")
    }

    private companion object {
        const val ES3 = 0x40 // EGL_OPENGL_ES3_BIT_KHR
        const val SAMPLE_BUFFERS = 0x3032
        const val SAMPLES = 0x3031
        val TRIES = arrayOf(
            intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                EGL10.EGL_RENDERABLE_TYPE, ES3, SAMPLE_BUFFERS, 1, SAMPLES, 4, EGL10.EGL_NONE),
            intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                EGL10.EGL_RENDERABLE_TYPE, ES3, EGL10.EGL_NONE),
            intArrayOf(EGL10.EGL_RED_SIZE, 5, EGL10.EGL_GREEN_SIZE, 6, EGL10.EGL_BLUE_SIZE, 5, EGL10.EGL_DEPTH_SIZE, 16,
                EGL10.EGL_RENDERABLE_TYPE, ES3, EGL10.EGL_NONE),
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
) : GLSurfaceView.Renderer {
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
        Thread(r, "world-build").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val ready = AtomicReference<WorldBuild?>(null)
    @Volatile private var building = false
    private var buildFailures = 0
    /** The build in the GPU buffers; kept to upload again if the GL context is lost. */
    private var current: WorldBuild? = null
    private var uploaded = false

    fun release() {
        worker.shutdownNow()
    }

    // GL objects (valid for the current context only).
    private lateinit var world: Prog
    private lateinit var shadow: Prog
    private lateinit var sky: Prog
    private var worldVao = 0; private var worldVbo = 0; private var worldCount = 0; private var flatCount = 0
    private var carVao = 0; private var carCount = 0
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

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        try {
            dead = false
            checked = false
            val common = asset("common.glsl")
            world = Prog(asset("world.vert"), common + asset("world.frag"))
            shadow = Prog(asset("shadow.vert"), common + asset("shadow.frag"))
            sky = Prog(asset("sky.vert"), common + asset("sky.frag"))

            val car = CarModel.build()
            carVao = meshVao(upload(0, car))
            carCount = car.size / MeshBuilder.STRIDE
            val chev = CarModel.chevrons()
            chevVao = meshVao(upload(0, chev))
            chevCount = chev.size / MeshBuilder.STRIDE
            worldVbo = genBuffer()
            worldVao = meshVao(worldVbo)
            worldCount = 0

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
            uploaded = false
            AppLog.i("World", "GPU view ready: ${GLES30.glGetString(GLES30.GL_RENDERER)}")
        } catch (t: Throwable) {
            die("setup: ${t.message}")
        }
    }

    override fun onSurfaceChanged(unused: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1); height = h.coerceAtLeast(1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(unused: GL10?) {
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
        ready.getAndSet(null)?.let { current = it; uploaded = false }
        val b = current
        if (b != null && !uploaded) uploadWorld(b)
        if (!building && (b == null || abs(x - b.ox) > REBUILD_M || abs(y - b.oy) > REBUILD_M)) startBuild(x, y)
        if (b == null) { clearToFog(); return }

        val ox = b.ox; val oy = b.oy
        cam.aim(x, y, h, width.toFloat(), height.toFloat(), hf, cf)
        cam.viewMatrix(view, ox, oy)
        cam.projectionMatrix(proj, NEAR, FAR)
        Mat4.multiply(vp, proj, view)
        Mat4.invert(inv, vp)
        val lx = x - ox; val ly = y - oy
        light.shadowMatrix(lvp, lx, ly)
        Mat4.car(carM, lx, ly, h)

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
        world.float("uLandHalf", b.land.half)
        world.float("uShadowTexel", 1f / SHADOW)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, landTex)
        world.int("uLand", 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        world.int("uShadow", 1)
        world.mat("uModel", ident)
        // Flat layers in order, without depth (they lie under everything else), then the rest.
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindVertexArray(worldVao)
        if (flatCount > 0) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, flatCount)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        if (worldCount > flatCount) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, flatCount, worldCount - flatCount)
        world.mat("uModel", carM)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        drawMesh(chevVao, chevCount)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        drawMesh(carVao, carCount)
        GLES30.glBindVertexArray(0)

        if (!checked) {
            checked = true
            val bits = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_DEPTH_BITS, bits, 0)
            GLES30.glGetIntegerv(GLES30.GL_SAMPLES, bits, 1)
            AppLog.i("World", "first frame ${width}x$height, depth ${bits[0]} bits, ${bits[1]}x samples, $worldCount vertices ($flatCount flat)")
            val e = GLES30.glGetError()
            if (e != GLES30.GL_NO_ERROR) die("GL error 0x${e.toString(16)} on the first frame")
        }
    }

    private fun startBuild(x: Float, y: Float) {
        building = true
        try {
            worker.execute {
                try {
                    val t0 = System.nanoTime()
                    val b = WorldGeometry.build(index, x, y)
                    ready.set(b)
                    buildFailures = 0
                    AppLog.i("World", "built ${b.vertices.size / MeshBuilder.STRIDE} vertices, ${b.buildings} buildings, ${b.trees} trees in ${(System.nanoTime() - t0) / 1_000_000} ms")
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

    private fun uploadWorld(b: WorldBuild) {
        val v = b.vertices
        val bytes = v.size * 4
        var buf = staging
        if (buf == null || buf.capacity() < bytes) {
            buf = ByteBuffer.allocateDirect(bytes + bytes / 4).order(ByteOrder.nativeOrder())
            staging = buf
        }
        buf!!.clear()
        buf.asFloatBuffer().put(v)
        buf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, worldVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, bytes, buf, GLES30.GL_STATIC_DRAW)
        worldCount = v.size / MeshBuilder.STRIDE
        flatCount = b.flatVertices.coerceIn(0, worldCount)
        val land = b.land
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, landTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, land.size, land.size, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(land.kind),
        )
        uploaded = true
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
        const val SHADOW = 2048
        const val NEAR = 0.8f
        const val FAR = 4000f
    }
}
