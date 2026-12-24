package app.kite.probe.footage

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
import app.kite.probe.domain.usecase.FootageMotion
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
class GlFrames {
    private val display: EGLDisplay
    private val context: EGLContext
    private val eglSurface: EGLSurface
    private val oes: Int
    private val st: SurfaceTexture
    val surface: Surface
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
    fun await(timeoutMs: Long): Boolean {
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
        const val PACKED_W = FootageMotion.W / 4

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
