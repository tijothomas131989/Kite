package app.kite.probe.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * What one drawing of the alignment editor shows: the road from above in [view], from the cameras
 * in [cameras] (bit i) placed by [rig]. [focus] is drawn half and half over the others where both
 * see the same road, so a misfit shows as a double; -1 for none.
 */
internal data class AlignShot(val rig: ManualAlign.Rig, val view: TopView, val cameras: Int, val focus: Int)

/** One frame of the video for the editor, the moment asked for, 1280×720; null when it cannot be read. */
internal suspend fun alignFrame(context: Context, uri: Uri, atMs: Long): Bitmap? = withContext(Dispatchers.IO) {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(context, uri)
        val f = r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return@withContext null
        val soft = if (f.config == Bitmap.Config.ARGB_8888) f else f.copy(Bitmap.Config.ARGB_8888, false)
        val w = QuadRig.FRAME_W.toInt(); val h = QuadRig.FRAME_H.toInt()
        if (soft.width == w && soft.height == h) soft else Bitmap.createScaledBitmap(soft, w, h, true)
    } catch (e: Exception) {
        AppLog.i("align", "Frame at $atMs ms not read: ${e.javaClass.simpleName}: ${e.message}")
        null
    } finally {
        runCatching { r.release() }
    }
}

/**
 * Draws the alignment editor's pictures off screen (OpenGL ES 3), with the same camera shader as
 * the reality view ([CameraShader]), so a dot put right here is right there. All calls run on its
 * own thread. A failure is remembered in [failure] and every later drawing gives false.
 */
internal class AlignRenderer {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "kite-align-gl") }
    private val dispatcher = executor.asCoroutineDispatcher()

    @Volatile var failure: String? = null
        private set

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var vao = 0
    private var vbo = 0
    private var frameTex = 0
    private var maskTex = 0
    private var fbo = 0
    private var target = 0
    private var targetW = 0
    private var targetH = 0
    private var pixels: ByteBuffer? = null
    private var hasFrame = false

    /** The frame the next drawings show, with our own car's pixels ([mask], 640×360). */
    suspend fun setFrame(frame: Bitmap, mask: ByteArray) = onThread {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
        // Row 0 of the texture is the picture's top, as the shader's uv has it.
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, frame, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val buf = ByteBuffer.allocateDirect(mask.size).put(mask).also { it.position(0) }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, FootageMotion.W, FootageMotion.H, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
        hasFrame = true
    }

    /** Draws [shot] into [into] (its size is the picture's); false when it could not. */
    suspend fun draw(shot: AlignShot, into: Bitmap): Boolean = onThread {
        if (!hasFrame) return@onThread false
        val w = into.width; val h = into.height
        sizeTarget(w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(program)
        fun loc(name: String) = GLES30.glGetUniformLocation(program, name)
        GLES30.glUniform4fv(loc("uCamA"), 4, CameraShader.lensA, 0)
        GLES30.glUniform4fv(loc("uCamB"), 4, CameraShader.lensB, 0)
        GLES30.glUniform3fv(loc("uCamD"), 4, shot.rig.d, 0)
        GLES30.glUniform3fv(loc("uCamR"), 4, shot.rig.r, 0)
        GLES30.glUniform3fv(loc("uCamU"), 4, shot.rig.u, 0)
        GLES30.glUniform1f(loc("uFlat"), if (shot.rig.fisheye) 1f else 0f)
        if (shot.rig.fisheye) GLES30.glUniformMatrix3fv(loc("uRaw"), 4, true, shot.rig.raw, 0)
        GLES30.glUniform1f(loc("uHasMask"), 1f)
        GLES30.glUniform1f(loc("uGrade"), 0f)
        GLES30.glUniform1f(loc("uOcclOn"), 0f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
        GLES30.glUniform1i(loc("uFrame"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glUniform1i(loc("uMask"), 1)
        GLES30.glUniform4f(loc("uView"), shot.view.x, shot.view.y, shot.view.mpp, 0f)
        GLES30.glUniform2f(loc("uSize"), w.toFloat(), h.toFloat())
        val on = FloatArray(4) { if (shot.cameras and (1 shl it) != 0) 1f else 0f }
        GLES30.glUniform4f(loc("uShow"), on[0], on[1], on[2], on[3])
        GLES30.glUniform1i(loc("uFocus"), shot.focus)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        val buf = pixels!!
        buf.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        // Row 0 of the read is the shader's row 0, which it draws as the picture's top.
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "drawing error 0x${Integer.toHexString(error)}" }
        buf.position(0)
        into.copyPixelsFromBuffer(buf)
        true
    } ?: false

    /** Frees the GPU memory; the renderer is not used again. */
    fun close() {
        executor.execute { runCatching { release() } }
        executor.shutdown()
    }

    private suspend fun <T> onThread(block: () -> T): T? {
        if (failure != null || executor.isShutdown) return null
        return withContext(dispatcher) {
            try {
                if (program == 0) start()
                block()
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                AppLog.i("align", "Drawing off: $failure")
                null
            }
        }
    }

    private fun start() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "no display" }
        val wanted = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, ES3_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, n, 0) && n[0] > 0) { "no OpenGL ES 3" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3 context" }
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)) { "no drawing surface" }

        program = link(HEAD + VS, HEAD + CameraShader.source + FS)
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, ids, 0); vbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, quad, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        frameTex = texture()
        maskTex = texture()
        GLES30.glGenFramebuffers(1, ids, 0); fbo = ids[0]
    }

    private fun texture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun sizeTarget(w: Int, h: Int) {
        if (w == targetW && h == targetH) return
        val ids = IntArray(1)
        if (target != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(target), 0)
        GLES30.glGenRenderbuffers(1, ids, 0); target = ids[0]
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, target)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, target)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "no picture of $w×$h" }
        pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        targetW = w; targetH = h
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
        val v = compile(GLES30.GL_VERTEX_SHADER, vs)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return p
    }

    private fun release() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        // Destroying the context frees what it made; the display is shared with the other views.
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        display = EGL14.EGL_NO_DISPLAY
        program = 0
    }

    private companion object {
        const val ES3_BIT = 0x40
        const val HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\n"
        const val VS = """
layout(location = 0) in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        const val FS = """
uniform vec4 uView;
uniform vec2 uSize;
uniform vec4 uShow;
uniform int uFocus;
out vec4 o;
void main() {
    // Row 0 of the picture is its top: x right and y forward on the road, as TopView has it.
    vec2 s = gl_FragCoord.xy - 0.5 * uSize;
    vec3 p = vec3(uView.x + s.x * uView.z, uView.y - s.y * uView.z, 0.0);
    vec3 back = vec3(0.07, 0.08, 0.1);
    vec3 sum = vec3(0.0), own = vec3(0.0);
    float w = 0.0, seen = 0.0, ownSeen = 0.0;
    for (int i = 0; i < 4; i++) {
        if (uShow[i] < 0.5) continue;
        vec2 uv;
        float edge, len, th;
        if (!see(i, p, uv, edge, len, th)) continue;
        vec3 c = look(lens(texture(uFrame, uv).rgb, th));
        float vis = smoothstep(0.0, 0.25, edge);
        if (i == uFocus) { own = c; ownSeen = vis; continue; }
        float k = edge / max(len * len, 0.5);
        sum += c * k;
        w += k;
        seen = max(seen, vis);
    }
    vec3 col = mix(back, w > 0.0 ? sum / w : back, seen);
    col = mix(col, own, ownSeen * mix(1.0, 0.5, seen));
    o = vec4(col, 1.0);
}
"""
    }
}
