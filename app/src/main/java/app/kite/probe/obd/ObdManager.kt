package app.kite.probe.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ObdState { OFF, CONNECTING, STARTING, RUNNING, RETRYING, FAILED }

/** One row of the live OBD table. */
data class PidRow(val pid: Int, val label: String, val value: Double?, val unit: String, val hz: Double, val rttMs: Int?, val noData: Int)

/**
 * Owns the OBD connection for the whole app: connect (real adapter or the
 * demo car), start-up, polling, reconnect with back-off, and the raw and
 * decoded logs. Screens read its Compose state; the dashboard reads [poller].
 */
object ObdManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    var state by mutableStateOf(ObdState.OFF)
        private set
    var statusText by mutableStateOf("Not connected")
        private set
    var source by mutableStateOf<String?>(null)
        private set
    var startInfo by mutableStateOf<ObdStartInfo?>(null)
        private set
    var rows by mutableStateOf<List<PidRow>>(emptyList())
        private set
    var rawTail by mutableStateOf<List<String>>(emptyList())
        private set
    var multiPid by mutableStateOf(false)
        private set
    var multiPidResult by mutableStateOf<Boolean?>(null)
        private set

    /** The live poller while connected. The dashboard reads values from it. */
    @Volatile var poller: ObdPoller? = null
        private set

    val isDemo: Boolean get() = source == DEMO
    private const val DEMO = "Demo car (simulated)"
    private val tail = ArrayDeque<String>()

    fun hasBluetoothPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Paired Bluetooth devices as (name, address), adapters that look like OBD first. Empty without permission. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<Pair<String, String>> {
        if (!hasBluetoothPermission(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices.orEmpty()
            .map { (it.name ?: "unnamed") to it.address }
            .sortedBy { (name, _) -> if (looksLikeObd(name)) 0 else 1 }
    }

    fun bluetoothState(context: Context): String? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return "This tablet has no Bluetooth."
        return if (!adapter.isEnabled) "Bluetooth is off. Turn it on in the tablet's settings." else null
    }

    fun looksLikeObd(name: String): Boolean {
        val n = name.lowercase()
        return listOf("vlink", "obd", "elm", "vgate", "icar", "v-link", "obdii").any { it in n }
    }

    fun connectBluetooth(context: Context, name: String, address: String) {
        val app = context.applicationContext
        run(app, "$name ($address)") {
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw ObdLinkException("no Bluetooth on this tablet")
            val (transport, how) = BluetoothTransport.connect(adapter, address)
            log("link", "Bluetooth open ($how)")
            transport
        }
    }

    fun connectDemo(context: Context) {
        run(context.applicationContext, DEMO) { SimulatedCar() }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        poller = null
        state = ObdState.OFF
        statusText = "Not connected"
        source = null
        rows = emptyList()
    }

    fun changeMultiPid(on: Boolean) {
        multiPid = on
        poller?.useMultiPid = on
    }

    private fun run(context: Context, name: String, open: suspend () -> ElmTransport) {
        job?.cancel()
        source = name
        startInfo = null
        rows = emptyList()
        val raw = SessionLog.csv(context, "obd_raw.log", "command,rtt_ms,reply")
        val decoded = SessionLog.csv(context, "obd.csv", "pid,name,value,unit,rtt_ms")
        job = scope.launch {
            var backoffMs = 1_000L
            try {
                while (isActive) {
                    var transport: ElmTransport? = null
                    try {
                        state = ObdState.CONNECTING
                        statusText = "Connecting to $name…"
                        transport = open()
                        state = ObdState.STARTING
                        statusText = "Starting the adapter and looking for the car…"
                        val p = ObdPoller(ElmSession(transport) { r -> onExchange(r, raw, decoded) })
                        p.useMultiPid = multiPid
                        val info = p.start()
                        startInfo = info
                        poller = p
                        state = ObdState.RUNNING
                        statusText = if (info.supported.isEmpty()) {
                            "Adapter OK, but the car is not answering. Is the ignition on?"
                        } else {
                            "Connected: ${info.protocol ?: "unknown protocol"}"
                        }
                        backoffMs = 1_000L
                        var lastPublish = 0L
                        while (isActive) {
                            p.cycle()
                            val now = System.nanoTime()
                            if (now - lastPublish > 250_000_000L) {
                                publish(p)
                                lastPublish = now
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ObdRefusedException) {
                        // A bug, never a car problem: stop rather than retry.
                        state = ObdState.FAILED
                        statusText = "Stopped: ${e.message}"
                        log("error", e.message ?: "refused")
                        break
                    } catch (e: Exception) {
                        poller = null
                        state = ObdState.RETRYING
                        statusText = "Link lost (${e.message ?: e.javaClass.simpleName}). Retrying in ${backoffMs / 1000} s…"
                        log("error", "${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        transport?.close()
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                }
            } finally {
                raw.close()
                decoded.close()
            }
        }
    }

    private fun onExchange(r: ElmResult, raw: CsvWriter, decoded: CsvWriter) {
        val reply = r.raw.replace("\r", "|").replace(">", "").trim('|', ' ')
        raw.row(r.command, r.rttMs, reply)
        log(r.command, "$reply  (${r.rttMs} ms)")
        val lines = (r.reply as? ElmReply.Lines)?.lines ?: return
        if (!r.command.startsWith("01") || r.command.length < 4) return
        for ((pid, data) in ObdDecode.mode01(lines)) {
            val def = Pids[pid] ?: continue
            if (data.size < def.bytes) continue
            decoded.row(Pids.request(pid), def.key, def.decode(data), def.unit, r.rttMs)
        }
    }

    @Synchronized
    private fun log(tag: String, text: String) {
        tail.addLast("$tag → $text")
        while (tail.size > 60) tail.removeFirst()
        rawTail = tail.toList()
    }

    private fun publish(p: ObdPoller) {
        multiPidResult = p.multiPidResult
        rows = Pids.ALL.filter { it.pid in p.supported }.map { def ->
            PidRow(
                pid = def.pid,
                label = def.label,
                value = p.fresh(def.pid, 10_000),
                unit = def.unit,
                hz = p.achievedHz(def.pid),
                rttMs = p.rttMedianMs(def.pid),
                noData = p.noData[def.pid],
            )
        }
    }
}
