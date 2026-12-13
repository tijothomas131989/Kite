package app.kite.probe.graphics

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Build
import app.kite.probe.core.CodecNames
import app.kite.probe.core.Findings
import app.kite.probe.core.Versions
import app.kite.probe.report.Codec
import app.kite.probe.report.Gles
import app.kite.probe.report.GraphicsSection
import app.kite.probe.report.Vulkan

/** Reads OpenGL ES, Vulkan and every video codec. Safe and quick: it opens no codec. */
class GraphicsProbe(private val context: Context) {

    fun collect(): GraphicsSection {
        val f = Findings()

        val gl = f.read("OpenGL ES strings") { readGlStrings() }
        val glMax = f.read("OpenGL ES declared version") {
            Versions.glesFromReq(context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion)
        }
        val gles = Gles(version = gl?.get(0), renderer = gl?.get(1), vendor = gl?.get(2), maxSupported = glMax)

        val vulkanFeatures = f.read("Vulkan features") {
            context.packageManager.systemAvailableFeatures
                .filter { it.name?.contains(".vulkan.") == true }
                .map { "${it.name}=${it.version}" }
                .sorted()
        }.orEmpty()
        val vulkanVersion = f.read("Vulkan version") {
            context.packageManager.systemAvailableFeatures
                .firstOrNull { it.name == "android.hardware.vulkan.version" }
                ?.let { Versions.vulkan(it.version) }
        }

        val codecs = f.read("Video codecs") { codecs(f) }.orEmpty()

        return GraphicsSection(
            status = f.status,
            notes = f.notes,
            gles = gles,
            vulkan = Vulkan(version = vulkanVersion, features = vulkanFeatures),
            codecs = codecs,
        )
    }

    private fun codecs(f: Findings): List<Codec> {
        val out = ArrayList<Codec>()
        var guessedHardware = false
        for (info in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isAlias) continue
            for (type in info.supportedTypes) {
                if (!type.startsWith("video/", ignoreCase = true)) continue
                val hardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    guessedHardware = true
                    !CodecNames.looksSoftware(info.name)
                }
                out += codec(info, type, hardware)
            }
        }
        if (guessedHardware) f.remark("Hardware or software codec guessed from the name (Android 9 or older)")
        return out.sortedWith(compareBy<Codec>({ it.mime }, { !it.encoder }, { it.hardware != true }, { it.name }))
    }

    private fun codec(info: MediaCodecInfo, type: String, hardware: Boolean): Codec {
        val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull()
        val video = caps?.videoCapabilities
        val fps1080 = video?.let { v ->
            runCatching {
                if (v.isSizeSupported(1920, 1080)) v.getSupportedFrameRatesFor(1920, 1080).upper.toInt() else null
            }.getOrNull()
        }
        return Codec(
            name = info.name,
            mime = type,
            encoder = info.isEncoder,
            hardware = hardware,
            maxWidth = video?.supportedWidths?.upper,
            maxHeight = video?.supportedHeights?.upper,
            maxFps = video?.supportedFrameRates?.upper,
            maxInstances = caps?.maxSupportedInstances,
            maxFps1080p = fps1080,
        )
    }

    /** GL_VERSION, GL_RENDERER, GL_VENDOR from a tiny offscreen context. */
    private fun readGlStrings(): List<String?> {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        try {
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "no EGL config"
            }
            eglContext = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            surface = EGL14.eglCreatePbufferSurface(
                display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            check(surface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
            check(EGL14.eglMakeCurrent(display, surface, surface, eglContext)) { "eglMakeCurrent failed" }
            return listOf(
                GLES20.glGetString(GLES20.GL_VERSION),
                GLES20.glGetString(GLES20.GL_RENDERER),
                GLES20.glGetString(GLES20.GL_VENDOR),
            )
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            // No eglTerminate: the display is shared with the app's own UI rendering.
        }
    }
}
