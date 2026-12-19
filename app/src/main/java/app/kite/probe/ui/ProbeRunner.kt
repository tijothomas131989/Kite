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
import app.kite.probe.report.InputsSection
import app.kite.probe.report.SensorsSection
import app.kite.probe.report.Status
import app.kite.probe.sensors.InputsProbe
import app.kite.probe.sensors.SensorRateTester
import app.kite.probe.sensors.SensorsProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the checks off the main thread and keeps the latest results for the
 * screens. Lives as long as the app process, so a result survives rotation
 * and moving between screens.
 */
object ProbeRunner {
    private val scope = MainScope() + app.kite.probe.log.LogErrors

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

    var sensors by mutableStateOf<SensorsSection?>(null)
        private set
    var inputs by mutableStateOf<InputsSection?>(null)
        private set
    var sensorsRunning by mutableStateOf(false)
        private set
    var rateTestRunning by mutableStateOf(false)
        private set

    /** Live input test: distinct buttons pressed and the most fingers seen at once. */
    var keysPressed by mutableStateOf<List<String>>(emptyList())
        private set
    var maxTouchPoints by mutableStateOf(0)
        private set

    /** Sensors and inputs share one screen and one checklist row: the worse status wins. */
    val sensorsAndInputsStatus: Status?
        get() {
            val a = sensors?.status ?: return inputs?.status
            val b = inputs?.status ?: return a
            return if (a.ordinal >= b.ordinal) a else b
        }

    fun runAll(context: Context, withRateTest: Boolean = false) {
        runDevice(context)
        runGraphics(context)
        runSensors(context, thenRateTest = withRateTest)
    }

    fun runSensors(context: Context, thenRateTest: Boolean = false) {
        if (sensorsRunning || rateTestRunning) return
        sensorsRunning = true
        val app = context.applicationContext
        scope.launch {
            try {
                val s = withContext(Dispatchers.Default) { SensorsProbe(app).collect() }
                val i = withContext(Dispatchers.Default) { InputsProbe(app).collect() }
                sensors = s
                inputs = withLiveTests(i)
            } finally {
                sensorsRunning = false
            }
            if (thenRateTest) runRateTest(app)
        }
    }

    /** Runs every continuous sensor at full speed for 5 seconds and records the rates achieved. */
    fun runRateTest(context: Context) {
        val current = sensors ?: return
        if (rateTestRunning || sensorsRunning) return
        rateTestRunning = true
        val app = context.applicationContext
        scope.launch {
            try {
                sensors = withContext(Dispatchers.Default) { SensorRateTester(app).measure(current) }
            } finally {
                rateTestRunning = false
            }
        }
    }

    fun onKey(description: String) {
        if (description in keysPressed || keysPressed.size >= 40) return
        keysPressed = keysPressed + description
        inputs = inputs?.let { withLiveTests(it) }
    }

    fun onTouchPoints(count: Int) {
        if (count <= maxTouchPoints) return
        maxTouchPoints = count
        inputs = inputs?.let { withLiveTests(it) }
    }

    private fun withLiveTests(i: InputsSection) = i.copy(
        maxTouchPointsSeen = maxTouchPoints.takeIf { it > 0 },
        keysPressed = keysPressed,
    )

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
            c.hardware == true && CodecNames.worthInstanceTest(c.mime) && !CodecNames.isSecure(c.name)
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
