package app.kite.probe.ui

import android.content.Context
import android.graphics.Bitmap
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
import app.kite.probe.domain.usecase.Pinhole
import app.kite.probe.domain.usecase.Point3
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.SurroundShape
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.footage.FrameDecoder
import app.kite.probe.footage.GlFrames
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What one drawing of the alignment editor shows: the road from above in [view], or, with [lens]
 * set, the 3D bowl as that viewpoint sees it; from the cameras in [cameras] (bit i) placed by
 * [rig]. [focus] is drawn half and half over the others where both see the same road, so a misfit
 * shows as a double; -1 for none.
 */
internal data class AlignShot(
    val rig: ManualAlign.Rig,
    val cameras: Int,
    val focus: Int,
    val view: TopView? = null,
    val lens: Pinhole? = null,
)

/**
 * The video's frame at [atMs] for the editor, 1280×720; null when it cannot be read. It is read
 * with the video decoder and the GPU, as the player shows it: Android's thumbnail reader gave
 * green pictures for every moment but the first on some phones.
 */
internal suspend fun alignFrame(context: Context, uri: Uri, atMs: Long): Bitmap? = GlFrames.onOwnThread {
    var gl: GlFrames? = null
    var decoder: FrameDecoder? = null
    val watch = watchSlow("Reading the frame")
    try {
        AppLog.i("align", "Reading the frame at $atMs ms")
        gl = GlFrames()
        AppLog.i("align", "Frame reader's graphics ready")
        decoder = FrameDecoder(context, uri, gl)
        AppLog.i("align", "Decoder ready: ${decoder.description}")
        // A little inside the end: there is no frame at the very last moment.
        val length = decoder.durationSec
        val at = (atMs / 1000.0).coerceIn(0.0, if (length > 0.5f) length - 0.2 else Double.MAX_VALUE)
        decoder.seekTo(at.toFloat())
        var found = decoder.next(null, notBefore = at - 0.04) >= 0
        if (!found) {
            // A short or cut-off video: the first frame after the key frame before it.
            decoder.seekTo(at.toFloat())
            found = decoder.next(null) >= 0
        }
        if (!found) {
            AppLog.i("align", "No frame at $atMs ms")
            null
        } else {
            AppLog.i("align", "Frame decoded (${decoder.missed} missed); reading its colours")
            Bitmap.createBitmap(QuadRig.FRAME_W.toInt(), QuadRig.FRAME_H.toInt(), Bitmap.Config.ARGB_8888).also {
                gl.colour(it)
                AppLog.i("align", "Frame at $atMs ms read")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.i("align", "Frame at $atMs ms not read: ${e.javaClass.simpleName}: ${e.message}")
        null
    } finally {
        watch.cancel()
        decoder?.close()
        gl?.release()
    }
}

/** Says where this thread stands when [what] takes long: a stuck call logs nothing of its own. */
private fun watchSlow(what: String): Job {
    val here = Thread.currentThread()
    return CoroutineScope(Dispatchers.Default).launch {
        for (seconds in listOf(8, 30)) {
            delay(if (seconds == 8) 8_000L else 22_000L)
            AppLog.i("align", "$what: still going after $seconds s, at " + here.stackTrace.take(10).joinToString(" < "))
        }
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
    /** The same pictures on the 3D bowl. */
    private var bowlProgram = 0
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
        AppLog.i("align", "Giving the frame to the editor")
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
        AppLog.i("align", "Editor has the frame")
    }

    /** Draws [shot] into [into] (its size is the picture's); false when it could not. */
    suspend fun draw(shot: AlignShot, into: Bitmap): Boolean = onThread {
        if (!hasFrame) return@onThread false
        val w = into.width; val h = into.height
        sizeTarget(w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, w, h)
        val lens = shot.lens
        val view = shot.view
        val active = if (lens != null) bowlProgram else program
        GLES30.glUseProgram(active)
        fun loc(name: String) = GLES30.glGetUniformLocation(active, name)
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
        if (lens != null) {
            fun vec(name: String, v: Point3) = GLES30.glUniform3f(loc(name), v.x, v.y, v.z)
            vec("uEye", lens.eye)
            vec("uFw", lens.forward)
            vec("uRt", lens.right)
            vec("uUp", lens.up)
            GLES30.glUniform2f(loc("uHalf"), lens.halfX, lens.halfY)
        } else if (view != null) {
            GLES30.glUniform4f(loc("uView"), view.x, view.y, view.mpp, 0f)
        }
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
            val watch = watchSlow("Drawing")
            try {
                if (program == 0) start()
                block()
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                AppLog.i("align", "Drawing off: $failure")
                null
            } finally {
                watch.cancel()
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
        AppLog.i("align", "Top view shader ready")
        bowlProgram = link(HEAD + VS, HEAD + CameraShader.source + BOWL_FS)
        AppLog.i("align", "3D bowl shader ready")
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
        bowlProgram = 0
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

        // The 3D bowl of the reality view (its bowlH, bowlHit and seams; D129, D130), seen from any
        // side. On the flat road the pictures are laid over one another as in the top view, so a
        // misfit shows double; on the wall, where the cameras' views differ anyway, one camera for
        // each direction, as the 3D view joins them. Row 0 of the picture is its top, as Pinhole.
        val BOWL_FS = """
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;
uniform vec2 uSize;
uniform vec4 uShow;
uniform int uFocus;
out vec4 o;

float bowlH(vec2 xy) {
    float rr = length(max(abs(xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0));
    float far = max(rr - ${SurroundShape.FLAT_M}, 0.0);
    return ${SurroundShape.BOWL_RISE} * far * far;
}
float bowlHit(vec3 e, vec3 d) {
    bool inside = e.z > bowlH(e.xy);
    if (inside && d.z < -1e-4) {
        // The bowl is convex: a straight way to flat road crosses nothing before it.
        float tg = -e.z / d.z;
        if (bowlH(e.xy + tg * d.xy) <= 0.0) return tg;
    }
    float t = 0.0;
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
void main() {
    vec2 ndc = vec2(2.0 * gl_FragCoord.x / uSize.x - 1.0, 1.0 - 2.0 * gl_FragCoord.y / uSize.y);
    vec3 d = normalize(uFw + ndc.x * uHalf.x * uRt + ndc.y * uHalf.y * uUp);
    vec3 back = vec3(0.07, 0.08, 0.1);
    float tb = bowlHit(uEye, d);
    if (tb > 1e8) { o = vec4(back, 1.0); return; }
    vec3 p = uEye + tb * d;
    vec2 q = abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y});
    // Where our car stands: no camera sees under it.
    if (q.x < 0.0 && q.y < 0.0) { o = vec4(0.16, 0.17, 0.2, 1.0); return; }
    float a = atan(max(q.x, 0.0), max(max(q.y, 0.0), 1e-3));
    float band = mix(${CameraShader.SEAM_RAD}, ${CameraShader.SEAM_HIGH_RAD}, smoothstep(0.5, 1.8, p.z));
    float ends = 1.0 - smoothstep(${CameraShader.seamAngle} - band, ${CameraShader.seamAngle} + band, a);
    float sector[4];
    sector[0] = p.y > 0.0 ? ends : 0.0;
    sector[1] = p.y > 0.0 ? 0.0 : ends;
    sector[2] = p.x < 0.0 ? 1.0 - ends : 0.0;
    sector[3] = p.x < 0.0 ? 0.0 : 1.0 - ends;
    // Flat road: as the top view. Wall: by direction.
    vec3 road = vec3(0.0), wall = vec3(0.0), own = vec3(0.0);
    float roadW = 0.0, wallW = 0.0, roadSeen = 0.0, wallSeen = 0.0, ownSeen = 0.0;
    for (int i = 0; i < 4; i++) {
        if (uShow[i] < 0.5) continue;
        vec2 uv;
        float edge, len, th;
        if (!see(i, p, uv, edge, len, th)) continue;
        vec3 c = look(lens(texture(uFrame, uv).rgb, th));
        float w = sector[i] * edge + 1e-3 * edge * edge * edge;
        wall += c * w;
        wallW += w;
        wallSeen = max(wallSeen, edge * (1.0 - smoothstep(1.20, 1.55, th)));
        float vis = smoothstep(0.0, 0.25, edge);
        if (i == uFocus) { own = c; ownSeen = vis; continue; }
        float k = edge / max(len * len, 0.5);
        road += c * k;
        roadW += k;
        roadSeen = max(roadSeen, vis);
    }
    vec3 ground = mix(back, roadW > 0.0 ? road / roadW : back, roadSeen);
    ground = mix(ground, own, ownSeen * mix(1.0, 0.5, roadSeen));
    vec3 up = wallW > 0.0 ? mix(back, wall / wallW, smoothstep(0.0, 0.2, wallSeen)) : back;
    vec3 col = mix(ground, up, smoothstep(0.05, 0.3, p.z));
    o = vec4(col, 1.0);
}
"""
    }
}
