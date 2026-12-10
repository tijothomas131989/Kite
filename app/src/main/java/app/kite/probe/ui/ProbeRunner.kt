package app.kite.probe.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.core.CodecNames
import app.kite.probe.device.DeviceProbe
import app.kite.probe.graphics.CodecInstanceTester
import app.kite.probe.graphics.GraphicsProbe
import app.kite.probe.report.DeviceSection
import app.kite.probe.report.GraphicsSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the checks off the main thread and keeps the latest results for the
 * screens. Lives as long as the app process, so a result survives rotation
 * and moving between screens.
 */
object ProbeRunner {
    private val scope = MainScope()

    var device by mutableStateOf<DeviceSection?>(null)
        private set
    var deviceRunning by mutableStateOf(false)
        private set

    var graphics by mutableStateOf<GraphicsSection?>(null)
        private set
    var graphicsRunning by mutableStateOf(false)
        private set

    var codecTestRunning by mutableStateOf(false)
        private set
    var codecTestProgress by mutableStateOf("")
        private set

    fun runAll(context: Context) {
        runDevice(context)
        runGraphics(context)
    }

    fun runDevice(context: Context) {
        if (deviceRunning) return
        deviceRunning = true
        val app = context.applicationContext
        scope.launch {
            try {
                device = withContext(Dispatchers.Default) { DeviceProbe(app).collect() }
            } finally {
                deviceRunning = false
            }
        }
    }

    fun runGraphics(context: Context) {
        if (graphicsRunning || codecTestRunning) return
        graphicsRunning = true
        val app = context.applicationContext
        scope.launch {
            try {
                graphics = withContext(Dispatchers.Default) { GraphicsProbe(app).collect() }
            } finally {
                graphicsRunning = false
            }
        }
    }

    /** Opens hardware AVC, HEVC and AV1 codecs until each fails. One codec at a time. */
    fun runCodecTest() {
        val start = graphics ?: return
        if (codecTestRunning || graphicsRunning) return
        val targets = start.codecs.indices.filter {
            val c = start.codecs[it]
            c.hardware == true && CodecNames.worthInstanceTest(c.mime)
        }
        if (targets.isEmpty()) {
            codecTestProgress = "No hardware AVC, HEVC or AV1 codec to test."
            return
        }
        codecTestRunning = true
        val tester = CodecInstanceTester()
        scope.launch {
            try {
                targets.forEachIndexed { n, index ->
                    val codec = graphics?.codecs?.getOrNull(index) ?: return@forEachIndexed
                    codecTestProgress = "Testing ${n + 1} of ${targets.size}: ${codec.name}"
                    val result = withContext(Dispatchers.IO) { tester.test(codec) }
                    graphics = graphics?.let { g ->
                        g.copy(codecs = g.codecs.toMutableList().also { it[index] = result })
                    }
                }
                codecTestProgress = "Done. Tested ${targets.size} codecs."
            } catch (e: Exception) {
                codecTestProgress = "Stopped: ${e.javaClass.simpleName} ${e.message.orEmpty()}"
            } finally {
                codecTestRunning = false
            }
        }
    }
}
