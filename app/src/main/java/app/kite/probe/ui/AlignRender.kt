package app.kite.probe.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.Pinhole
import app.kite.probe.domain.usecase.Point3
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.SurroundShape
import app.kite.probe.domain.usecase.TopView
import app.kite.probe.footage.FrameDecoder
import app.kite.probe.footage.FrameTarget
import app.kite.probe.footage.GlFrames
import app.kite.probe.log.AppLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What one drawing of the alignment editor shows: the 3D views' surface seen from above in [view],
 * or, with [lens] set, as that viewpoint sees it; from the cameras in [cameras] (bit i) placed by
 * [rig], stitched as the 3D views stitch them (D178). With [overlap] the camera [focus] is also
 * laid half over the rest, to compare two cameras where they meet.
 */
internal data class AlignShot(
    val rig: ManualAlign.Rig,
    val cameras: Int,
    val focus: Int,
    val view: TopView? = null,
    val lens: Pinhole? = null,
    val overlap: Boolean = false,
    /** How much of a new frame's colour matching is taken: 1 for a still, less while a video plays. */
    val ease: Float = 1f,
)

/**
 * The video's frame at [atMs] for the editor, 1280×720; null when it cannot be read. It is read
 * with the video decoder and the GPU, as the player shows it: Android's thumbnail reader gave
 * green pictures for every moment but the first on some phones.
 */
internal suspend fun alignFrame(context: Context, uri: Uri, atMs: Long): Bitmap? = GlFrames.onOwnThread {
    var gl: GlFrames? = null
    var decoder: FrameDecoder? = null
    val watch = watchSlow()
    try {
        AppLog.i("align", "Reading the frame at $atMs ms")
        gl = GlFrames()
        decoder = FrameDecoder(context, uri, gl)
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
            Bitmap.createBitmap(QuadRig.FRAME_W.toInt(), QuadRig.FRAME_H.toInt(), Bitmap.Config.ARGB_8888).also {
                gl.colour(it)
                AppLog.i("align", "Frame at $atMs ms read, ${decoder.missed} missed")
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

/** Says where this thread stands when reading a frame takes long: a stuck call logs nothing of its own. */
private fun watchSlow(): Job {
    val here = Thread.currentThread()
    return CoroutineScope(Dispatchers.Default).launch {
        delay(8_000)
        AppLog.i("align", "Still reading the frame after 8 s, at " + here.stackTrace.take(10).joinToString(" < "))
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
    /** The added dots' bend (D175), and the placing it holds. */
    private var bendTex = 0
    private var bent: ManualAlign.Rig? = null
    private var fbo = 0
    private var target = 0
    private var targetW = 0
    private var targetH = 0
    private var pixels: ByteBuffer? = null
    private var hasFrame = false
    private var statProgram = 0
    private var seamProgram = 0
    private val statTex = IntArray(2); private val statFbo = IntArray(2)
    private val seamTex = IntArray(2); private val seamFbo = IntArray(2)
    private var curStat = 0
    private var curSeam = 0
    /** True once a new frame came in; [matched] is the placing the cameras were last matched for. */
    private var newFrame = false
    private var matched: ManualAlign.Rig? = null

    /** The frame the next drawings show, with our own car's pixels ([mask], 640×360). */
    suspend fun setFrame(frame: Bitmap, mask: ByteArray) = onThread {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
        // Row 0 of the texture is the picture's top, as the shader's uv has it.
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, frame, 0)
        setMask(mask)
        hasFrame = true
        newFrame = true
        matched = null
    }

    /** The frame, our car's mask and the cameras as [rig] places them, for the program in use. */
    private fun place(program: Int, rig: ManualAlign.Rig) {
        fun loc(name: String) = GLES30.glGetUniformLocation(program, name)
        GLES30.glUniform4fv(loc("uCamA"), 4, CameraShader.lensA, 0)
        GLES30.glUniform4fv(loc("uCamB"), 4, CameraShader.lensB, 0)
        GLES30.glUniform3fv(loc("uCamD"), 4, rig.d, 0)
        GLES30.glUniform3fv(loc("uCamR"), 4, rig.r, 0)
        GLES30.glUniform3fv(loc("uCamU"), 4, rig.u, 0)
        GLES30.glUniform1f(loc("uFlat"), if (rig.fisheye) 1f else 0f)
        if (rig.fisheye) GLES30.glUniformMatrix3fv(loc("uRaw"), 4, true, rig.raw, 0)
        GLES30.glUniform1f(loc("uHasMask"), 1f)
        GLES30.glUniform1f(loc("uOcclOn"), 0f)
        bind(0, frameTex, loc("uFrame"))
        bind(1, maskTex, loc("uMask"))
        bind(2, bendTex, loc("uBend"))
        val bend = rig.bend
        if (bend != null && rig !== bent) {
            CameraShader.upload(bend)
            bent = rig
        }
        GLES30.glUniform1f(loc("uBent"), if (bend != null) 1f else 0f)
    }

    private fun bind(unit: Int, texture: Int, sampler: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(sampler, unit)
    }

    /**
     * The 3D views' two matching passes on the frame: what each camera is to be multiplied by
     * (D165), then the step left across each seam (D130). [rate]: how much of the new measure.
     */
    private fun match(rig: ManualAlign.Rig, rate: Float) {
        GLES30.glBindVertexArray(vao)
        var next = 1 - curStat
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, statFbo[next])
        GLES30.glViewport(0, 0, 4, 2)
        GLES30.glUseProgram(statProgram)
        fun stat(name: String) = GLES30.glGetUniformLocation(statProgram, name)
        place(statProgram, rig)
        GLES30.glUniform1f(stat("uGrade"), 0f)
        bind(3, statTex[curStat], stat("uStats"))
        bind(3, statTex[curStat], stat("uStatPrev"))
        GLES30.glUniform1f(stat("uStatRate"), rate)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        curStat = next
        next = 1 - curSeam
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, seamFbo[next])
        GLES30.glViewport(0, 0, 4, 1)
        GLES30.glUseProgram(seamProgram)
        fun seam(name: String) = GLES30.glGetUniformLocation(seamProgram, name)
        place(seamProgram, rig)
        GLES30.glUniform1f(seam("uGrade"), 1f)
        bind(3, statTex[curStat], seam("uStats"))
        bind(4, seamTex[curSeam], seam("uSeamPrev"))
        GLES30.glUniform1f(seam("uSeamRate"), rate)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        curSeam = next
    }

    private fun setMask(mask: ByteArray) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val buf = ByteBuffer.allocateDirect(mask.size).put(mask).also { it.position(0) }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, FootageMotion.W, FootageMotion.H, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
    }

    /**
     * Runs [block] on the drawing thread: a video whose frames go into the drawings ([video]) is
     * decoded there, because only that thread can take them in.
     */
    suspend fun <T> onDrawingThread(block: suspend () -> T): T = withContext(dispatcher) { block() }

    /**
     * Where a decoder draws a video so that the next drawings show its frames, with our own car's
     * pixels ([mask]); null when this device cannot. Used and closed on [onDrawingThread].
     */
    suspend fun video(mask: ByteArray): Video? = onThread {
        setMask(mask)
        Video()
    }

    /** A decoder's frames, copied on the GPU into the frame texture: nothing is read back. */
    inner class Video : FrameTarget, AutoCloseable {
        private val callbacks = HandlerThread("align-video").apply { start() }
        private val lock = ReentrantLock()
        private val arrived = lock.newCondition()
        private var pending = false
        private val texM = FloatArray(16)
        private val oes: Int
        private val st: SurfaceTexture
        override val surface: Surface
        private val copy: Int
        private val copyFbo: Int

        init {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0); oes = ids[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            st = SurfaceTexture(oes)
            st.setOnFrameAvailableListener({ lock.withLock { pending = true; arrived.signalAll() } }, Handler(callbacks.looper))
            surface = Surface(st)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, FRAME_W, FRAME_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glGenFramebuffers(1, ids, 0); copyFbo = ids[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, copyFbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, frameTex, 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "video frame buffer incomplete" }
            copy = link(GlFrames.VS, GlFrames.COLOUR_FS, position = "aPos")
        }

        /** Takes the decoded frame in and copies it to where the drawings read it. */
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
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, copyFbo)
            GLES30.glViewport(0, 0, FRAME_W, FRAME_H)
            GLES30.glUseProgram(copy)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(copy, "uVideo"), 0)
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(copy, "uTex"), 1, false, texM, 0)
            GLES30.glBindVertexArray(vao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            hasFrame = true
            newFrame = true
            return true
        }

        override fun close() {
            runCatching { surface.release() }
            runCatching { st.release() }
            callbacks.quitSafely()
        }
    }

    /** Draws [shot] into [into] (its size is the picture's); false when it could not. */
    suspend fun draw(shot: AlignShot, into: Bitmap): Boolean = onThread {
        if (!hasFrame) return@onThread false
        val w = into.width; val h = into.height
        // The cameras are matched to each other as in the 3D views, once for a frame and a placing.
        if (newFrame || shot.rig !== matched) {
            match(shot.rig, if (shot.rig !== matched) 1f else shot.ease)
            matched = shot.rig
            newFrame = false
        }
        sizeTarget(w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, w, h)
        val lens = shot.lens
        val view = shot.view
        val active = if (lens != null) bowlProgram else program
        GLES30.glUseProgram(active)
        fun loc(name: String) = GLES30.glGetUniformLocation(active, name)
        place(active, shot.rig)
        GLES30.glUniform1f(loc("uGrade"), 1f)
        bind(3, statTex[curStat], loc("uStats"))
        bind(4, seamTex[curSeam], loc("uSeam"))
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
        GLES30.glUniform1f(loc("uOverlap"), if (shot.overlap) 1f else 0f)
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

        val cameras = HEAD + "#define FRAME_TOP_FIRST\n" + CameraShader.source
        val surface = cameras + CameraShader.stitch + SURFACE
        program = link(HEAD + VS, surface + TOP_FS)
        bowlProgram = link(HEAD + VS, surface + BOWL_FS)
        statProgram = link(HEAD + VS, cameras + CameraShader.matching)
        seamProgram = link(HEAD + VS, cameras + BOWL_H + CameraShader.evening)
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
        bendTex = texture()
        CameraShader.storage()
        GLES30.glGenFramebuffers(1, ids, 0); fbo = ids[0]
        for (i in 0..1) {
            statTex[i] = texture()
            statFbo[i] = small(statTex[i], 4, 2)
            seamTex[i] = texture()
            seamFbo[i] = small(seamTex[i], 4, 1)
        }
        newFrame = true
        matched = null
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

    /** A framebuffer drawing into [tex], made [w]×[h] and cleared to "no difference". */
    private fun small(tex: Int, w: Int, h: Int): Int {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        GLES30.glClearColor(0.5f, 0.5f, 0.5f, 0.5f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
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

    private fun link(vs: String, fs: String, position: String? = null): Int {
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
        // GLSL ES 1.00 has no layout qualifier: its corner attribute is bound to 0 here.
        position?.let { GLES30.glBindAttribLocation(p, 0, it) }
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
        bent = null
    }

    private companion object {
        const val ES3_BIT = 0x40
        val FRAME_W = QuadRig.FRAME_W.toInt()
        val FRAME_H = QuadRig.FRAME_H.toInt()
        const val HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\n"
        const val VS = """
layout(location = 0) in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""
        // The surface the 3D views paint (their bowlH, D129): flat, then the gentle bowl (D178).
        val BOWL_H = """
float bowlH(vec2 xy) {
    float rr = length(max(abs(xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y}), 0.0));
    float far = max(rr - ${SurroundShape.FLAT_M}, 0.0);
    return ${SurroundShape.BOWL_RISE} * far * far;
}
"""
        val SURFACE = """
uniform vec2 uSize;
uniform sampler2D uSeam;
uniform vec4 uShow;
uniform int uFocus;
uniform float uOverlap;
out vec4 o;
const vec3 BACK = vec3(0.07, 0.08, 0.1);
$BOWL_H
// The colour of the surface at p: as the 3D view stitches the cameras; where our car stands, its
// shade; up where the view goes into the sky, dark. With uOverlap the selected camera lies half
// over the rest wherever it sees, so the two show double where they do not fit.
vec3 painted(vec3 p) {
    vec2 q = abs(p.xy) - vec2(${QuadRig.BODY_X}, ${QuadRig.BODY_Y});
    if (q.x < 0.0 && q.y < 0.0) return vec3(0.16, 0.17, 0.2);
    vec4 sm = texelFetch(uSeam, ivec2((p.x < 0.0 ? 0 : 1) + (p.y > 0.0 ? 0 : 2), 0), 0);
    vec4 c = stitched(p, sm.r, (sm.gba * 2.0 - 1.0) * 0.5, uShow);
    vec3 col = mix(BACK, c.rgb, smoothstep(0.0, mix(0.2, 0.9, smoothstep(0.4, 1.8, p.z)), c.a));
    if (uOverlap > 0.5 && uFocus >= 0) {
        vec2 uv; float edge; float len; float th;
        if (see(uFocus, p, uv, edge, len, th)) {
            vec3 own = pick(uFrame, uv);
            col = mix(col, grade(uFocus, lens(own, th)), 0.5 * smoothstep(0.0, 0.25, edge));
        }
    }
    return mix(col, BACK, smoothstep(${CameraShader.BOWL_SOFT_M}, ${CameraShader.BOWL_TOP_M}, p.z));
}
"""

        // From straight above: x right and y forward, as TopView has it. Row 0 is the picture's top.
        const val TOP_FS = """
uniform vec4 uView;
void main() {
    vec2 s = gl_FragCoord.xy - 0.5 * uSize;
    vec2 xy = vec2(uView.x + s.x * uView.z, uView.y - s.y * uView.z);
    o = vec4(painted(vec3(xy, bowlH(xy))), 1.0);
}
"""

        // The same surface from any side. Row 0 of the picture is its top, as Pinhole.
        val BOWL_FS = """
uniform vec3 uEye;
uniform vec3 uFw;
uniform vec3 uRt;
uniform vec3 uUp;
uniform vec2 uHalf;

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
    float tb = bowlHit(uEye, d);
    o = vec4(tb > 1e8 ? BACK : painted(uEye + tb * d), 1.0);
}
"""
    }
}
