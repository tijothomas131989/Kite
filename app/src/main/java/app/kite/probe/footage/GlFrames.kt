package app.kite.probe.footage

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import app.kite.probe.domain.usecase.DepthView
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.QuadRig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Decoded video frames read back through the GPU (D93), so every reader sees exactly the
 * picture the player shows, whatever the codec, bit depth or colour format of the file.
 * (Reading the decoder's raw brightness plane assumes 8 bits a pixel; a 10-bit or vendor
 * format then reads as noise, and the car seemed to reverse while it drove forward.)
 *
 * The decoder draws into [surface]; [await] waits for the frame, and [gray] shrinks it to
 * [FootageMotion.W] × [FootageMotion.H] brightness, top row first. All on the thread that made
 * this object: its own OpenGL ES 3 context, with no window. Buffers are made once (rule 7).
 * Call [release] when done.
 */
class GlFrames : FrameTarget {
    private val display: EGLDisplay
    private val context: EGLContext
    private val eglSurface: EGLSurface
    private val oes: Int
    private val st: SurfaceTexture
    override val surface: Surface
    private val callbacks = HandlerThread("footage-frames").apply { start() }
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private var pending = false
    private val texM = FloatArray(16)
    private val grayFbo: Int
    private val grayTex: Int
    private val prog: Int
    private val vao: Int
    private val uTex: Int
    private val uStep: Int
    private val packed = ByteBuffer.allocateDirect(FootageMotion.W * FootageMotion.H).order(ByteOrder.nativeOrder())

    // Flat views for the depth model (D93): one W × H RGBA target, drawn once per view.
    private val viewFbo: Int
    private val viewTex: Int
    private val viewProg: Int
    private val vu = IntArray(V_UNIFORMS.size)

    init {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize failed" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no EGL config for OpenGL ES 3" }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3 context" }
        eglSurface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "no pbuffer surface" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

        oes = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        st = SurfaceTexture(oes)
        st.setOnFrameAvailableListener({ lock.withLock { pending = true; arrived.signalAll() } }, Handler(callbacks.looper))
        surface = Surface(st)

        // Four brightness values in each RGBA texel: a quarter as many texels across.
        grayTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, grayTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, PACKED_W, FootageMotion.H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        grayFbo = gen { GLES30.glGenFramebuffers(1, it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, grayFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, grayTex, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "frame buffer incomplete" }

        viewTex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, viewTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, DepthViews.W, DepthViews.H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        viewFbo = gen { GLES30.glGenFramebuffers(1, it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, viewFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, viewTex, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "view frame buffer incomplete" }
        viewProg = link(VS, VIEW_FS)
        for (i in V_UNIFORMS.indices) vu[i] = GLES30.glGetUniformLocation(viewProg, V_UNIFORMS[i])

        prog = link(VS, GRAY_FS)
        uTex = GLES30.glGetUniformLocation(prog, "uTex")
        uStep = GLES30.glGetUniformLocation(prog, "uStep")
        vao = gen { GLES30.glGenVertexArrays(1, it, 0) }
        GLES30.glBindVertexArray(vao)
        val vbo = gen { GLES30.glGenBuffers(1, it, 0) }
        val tri = floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)
        val fb = ByteBuffer.allocateDirect(tri.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(tri).also { it.position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, tri.size * 4, fb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, 0)
    }

    /** Waits up to [timeoutMs] for the frame the decoder just drew and takes it in; false if none came. */
    override fun await(timeoutMs: Long): Boolean {
        val got = lock.withLock {
            var left = timeoutMs * 1_000_000L
            while (!pending && left > 0) left = arrived.awaitNanos(left)
            val p = pending
            pending = false
            p
        }
        if (!got) return false
        st.updateTexImage()
        st.getTransformMatrix(texM)
        return true
    }

    /** The last frame's brightness, [FootageMotion.W] × [FootageMotion.H] bytes, top row first, into [out]. */
    fun gray(out: ByteArray) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, grayFbo)
        GLES30.glViewport(0, 0, PACKED_W, FootageMotion.H)
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uVideo"), 0)
        GLES30.glUniformMatrix4fv(uTex, 1, false, texM, 0)
        // Four linear taps a quarter of a target pixel off its centre: the mean of the block it covers.
        GLES30.glUniform2f(uStep, 0.25f / FootageMotion.W, 0.25f / FootageMotion.H)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        packed.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, PACKED_W, FootageMotion.H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, packed)
        packed.position(0)
        packed.get(out, 0, FootageMotion.W * FootageMotion.H)
    }

    /**
     * The last frame in full colour into [out] (ARGB_8888, [QuadRig.FRAME_W] × [QuadRig.FRAME_H],
     * a video of another size is stretched to it), top row first. The GPU converts the decoder's
     * colour format, so it is right on every device. For single pictures, not for every frame.
     */
    fun colour(out: Bitmap) {
        val w = QuadRig.FRAME_W.toInt()
        val h = QuadRig.FRAME_H.toInt()
        check(out.width == w && out.height == h && out.config == Bitmap.Config.ARGB_8888) { "picture must be $w×$h ARGB" }
        val tex = gen { GLES30.glGenTextures(1, it, 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        val fbo = gen { GLES30.glGenFramebuffers(1, it, 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "colour frame buffer incomplete" }
        val prog = link(VS, COLOUR_FS)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uVideo"), 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uTex"), 1, false, texM, 0)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val error = GLES30.glGetError()
        GLES30.glDeleteProgram(prog)
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
        check(error == GLES30.GL_NO_ERROR) { "colour read error 0x${Integer.toHexString(error)}" }
        buf.position(0)
        out.copyPixelsFromBuffer(buf)
    }

    /**
     * The last frame seen through flat view [v]: [DepthViews.W] × [DepthViews.H] RGBA into [out]
     * (direct, native order, W × H × 4 bytes), top row first. Pixels outside the fisheye picture or
     * behind our own car are mid grey, as the depth model was checked with (REALITY-PLAN V3.0),
     * with alpha 0 so the world builder leaves them out; seen pixels have alpha 255.
     */
    fun view(v: DepthView, out: ByteBuffer) {
        val c = v.cam
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, viewFbo)
        GLES30.glViewport(0, 0, DepthViews.W, DepthViews.H)
        GLES30.glUseProgram(viewProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glUniform1i(vu[0], 0)
        GLES30.glUniformMatrix4fv(vu[1], 1, false, texM, 0)
        GLES30.glUniform3f(vu[2], v.d[0], v.d[1], v.d[2])
        GLES30.glUniform3f(vu[3], v.r[0], v.r[1], v.r[2])
        GLES30.glUniform3f(vu[4], v.u[0], v.u[1], v.u[2])
        GLES30.glUniform1f(vu[5], v.fx)
        GLES30.glUniform3f(vu[6], c.d[0], c.d[1], c.d[2])
        GLES30.glUniform3f(vu[7], c.r[0], c.r[1], c.r[2])
        GLES30.glUniform3f(vu[8], c.u[0], c.u[1], c.u[2])
        GLES30.glUniform3f(vu[9], c.px, c.py, c.pz)
        GLES30.glUniform4f(vu[10], c.cx, c.cy, c.f, 0f)
        GLES30.glUniform2f(vu[11], c.offX, c.offY)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        out.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, DepthViews.W, DepthViews.H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, out)
        out.position(0)
    }

    fun release() {
        runCatching { surface.release() }
        runCatching { st.release() }
        callbacks.quitSafely()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, eglSurface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private inline fun gen(make: (IntArray) -> Unit): Int {
        val a = IntArray(1)
        make(a)
        check(a[0] != 0) { "could not create a GL object" }
        return a[0]
    }

    private fun link(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "compile: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glBindAttribLocation(p, 0, "aPos")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
        return p
    }

    companion object {
        /**
         * Runs [block] on a thread of its own, made for it and ended after. A [GlFrames] context
         * is current only on the thread that made it, so everything that makes and uses one
         * runs in here: a coroutine on a shared pool could go on on another thread after any
         * suspension, and its GPU calls would then read nothing.
         */
        suspend fun <T> onOwnThread(block: suspend () -> T): T {
            val d = Executors.newSingleThreadExecutor { r -> Thread(r, "kite-gl-frames") }.asCoroutineDispatcher()
            try {
                return withContext(d) { block() }
            } finally {
                d.close()
            }
        }

        const val PACKED_W = FootageMotion.W / 4
        private val V_UNIFORMS = arrayOf("uVideo", "uTex", "uD", "uR", "uU", "uFx", "uCd", "uCr", "uCu", "uCp", "uLens", "uOff")

        // Same lens model as QuadRig.project and QuadRig.blocked (tested in QuadRigTest); buffer
        // row 0 is the view's top row, so glReadPixels gives the picture top row first.
        const val VIEW_FS = """#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES uVideo;
uniform mat4 uTex;
uniform vec3 uD, uR, uU, uCd, uCr, uCu, uCp;
uniform float uFx;
uniform vec4 uLens;
uniform vec2 uOff;
bool blocked(vec3 o, vec3 dv) {
    vec3 lo = vec3(-${QuadRig.BODY_X}, -${QuadRig.BODY_Y}, ${QuadRig.BODY_Z0});
    vec3 hi = vec3(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}, ${QuadRig.BODY_Z1});
    float tmin = 0.0, tmax = 1.0;
    for (int i = 0; i < 3; i++) {
        float oi = i == 0 ? o.x : (i == 1 ? o.y : o.z);
        float di = i == 0 ? dv.x : (i == 1 ? dv.y : dv.z);
        float l = i == 0 ? lo.x : (i == 1 ? lo.y : lo.z);
        float h = i == 0 ? hi.x : (i == 1 ? hi.y : hi.z);
        if (abs(di) < 1e-9) { if (oi < l || oi > h) return false; continue; }
        float t1 = (l - oi) / di, t2 = (h - oi) / di;
        tmin = max(tmin, min(t1, t2)); tmax = min(tmax, max(t1, t2));
    }
    return tmin < tmax - 1e-6;
}
void main() {
    float x = (floor(gl_FragCoord.x) + 0.5 - ${DepthViews.W / 2}.0) / uFx;
    float y = (floor(gl_FragCoord.y) + 0.5 - ${DepthViews.H / 2}.0) / uFx;
    vec3 ray = normalize(uD + x * uR - y * uU);
    float a = dot(ray, uCr), b = dot(ray, uCu), z = dot(ray, uCd);
    float th = atan(length(vec2(a, b)), z);
    float ph = atan(b, a);
    float rad = uLens.z * th;
    vec2 q = vec2(uLens.x + rad * cos(ph), uLens.y - rad * sin(ph));
    bool ok = th < ${QuadRig.MAX_THETA} && q.x >= 1.0 && q.x < ${QuadRig.QUARTER_W} - 2.0 && q.y >= 1.0 &&
        q.y < ${QuadRig.QUARTER_H} - 2.0 && rad < ${QuadRig.MAX_RADIUS} && !blocked(uCp, ray * 10.0);
    vec2 f = q + uOff;
    vec2 uv = (uTex * vec4(f.x / ${QuadRig.FRAME_W}, 1.0 - f.y / ${QuadRig.FRAME_H}, 0.0, 1.0)).xy;
    gl_FragColor = ok ? vec4(texture2D(uVideo, uv).rgb, 1.0) : vec4(0.5, 0.5, 0.5, 0.0);
}
"""

        // Buffer row 0 is the picture's top row, as in GRAY_FS.
        val COLOUR_FS = """#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES uVideo;
uniform mat4 uTex;
void main() {
    vec2 p = vec2(gl_FragCoord.x / ${QuadRig.FRAME_W}, 1.0 - gl_FragCoord.y / ${QuadRig.FRAME_H});
    gl_FragColor = vec4(texture2D(uVideo, (uTex * vec4(p, 0.0, 1.0)).xy).rgb, 1.0);
}
"""

        // GLSL ES 1.00: the widest support for video textures (as RealityGl's copy pass).
        const val VS = """
attribute vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        // Texel (i, row) holds the brightness of pixels 4i..4i+3 of picture row [row], row 0 the top, so
        // glReadPixels (bottom row of the buffer first) gives the picture top row first.
        const val GRAY_FS = """#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform samplerExternalOES uVideo;
uniform mat4 uTex;
uniform vec2 uStep;
float lum(vec2 p) {
    vec2 a = (uTex * vec4(p, 0.0, 1.0)).xy;
    vec3 c = texture2D(uVideo, a + vec2(-uStep.x, -uStep.y)).rgb + texture2D(uVideo, a + vec2(uStep.x, -uStep.y)).rgb
        + texture2D(uVideo, a + vec2(-uStep.x, uStep.y)).rgb + texture2D(uVideo, a + vec2(uStep.x, uStep.y)).rgb;
    return dot(c * 0.25, vec3(0.299, 0.587, 0.114));
}
void main() {
    float row = floor(gl_FragCoord.y);
    float y = 1.0 - (row + 0.5) / ${FootageMotion.H}.0;
    float x0 = floor(gl_FragCoord.x) * 4.0;
    gl_FragColor = vec4(lum(vec2((x0 + 0.5) / ${FootageMotion.W}.0, y)), lum(vec2((x0 + 1.5) / ${FootageMotion.W}.0, y)),
                        lum(vec2((x0 + 2.5) / ${FootageMotion.W}.0, y)), lum(vec2((x0 + 3.5) / ${FootageMotion.W}.0, y)));
}
"""
    }
}
