package app.kite.probe.obd

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.core.ObdLogPolicy
import app.kite.probe.core.RateGate
import app.kite.probe.domain.usecase.BtDeviceRules
import app.kite.probe.domain.usecase.ObdLinkText
import app.kite.probe.log.AppLog
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog
import app.kite.probe.obd.usb.UsbAccess
import app.kite.probe.obd.usb.UsbSerialRules
import app.kite.probe.obd.usb.UsbTransport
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
data class PidRow(val pid: Int, val label: String, val value: Double?, val unit: String, val hz: Double, val rttMs: Int?, val noData: Int, val key: String = label, val samples: Int = 0)

/**
 * Owns the OBD connection for the whole app: connect (real adapter or the
 * demo car), start-up, polling, reconnect with back-off, and the raw and
 * decoded logs. Screens read its Compose state; the dashboard reads [poller].
 */
object ObdManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + app.kite.probe.log.LogErrors)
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

    /** The last live table and source, kept after disconnecting, for the report. */
    var lastRows: List<PidRow> = emptyList()
        private set
    var lastSource: String? = null
        private set
    val lastWasDemo: Boolean get() = lastSource == DEMO

    /** The live poller while connected. The dashboard reads values from it. */
    @Volatile var poller: ObdPoller? = null
        private set

    val isDemo: Boolean get() = source == DEMO
    private const val DEMO = "Demo car (simulated)"
    private val tail = ArrayDeque<String>()

    fun hasBluetoothPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** A paired device with what Android says it is (D79): major device class and Classic/LE type. */
    data class Paired(val name: String, val address: String, val major: Int?, val type: Int?) {
        val notAdapter: String? get() = BtDeviceRules.notAdapter(name, major)
        val bleOnly: Boolean get() = BtDeviceRules.bleOnly(type)
    }

    /** Paired Bluetooth devices, adapters that look like OBD first, devices Android calls headphones or phones last. Empty without permission. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<Paired> {
        if (!hasBluetoothPermission(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        // Android can still refuse here (permission taken away meanwhile): then no list, no crash (D72).
        return runCatching {
            adapter.bondedDevices.orEmpty()
                .map { Paired(it.name ?: "unnamed", it.address, runCatching { it.bluetoothClass?.majorDeviceClass }.getOrNull(), runCatching { it.type }.getOrNull()) }
                .sortedBy { if (looksLikeObd(it.name)) 0 else if (it.notAdapter == null) 1 else 2 }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    private fun pairedInfo(context: Context, address: String): Paired? = pairedDevices(context).firstOrNull { it.address == address }

    fun bluetoothState(context: Context): String? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return "This tablet has no Bluetooth."
        return if (!adapter.isEnabled) "Bluetooth is off. Turn it on in the tablet's settings." else null
    }

    fun looksLikeObd(name: String): Boolean = AdapterNames.looksLikeObd(name)

    /** True when an adapter was set up before (Bluetooth or USB), so Kite can connect by itself. */
    fun hasSavedAdapter(context: Context): Boolean {
        val p = context.getSharedPreferences("obd", Context.MODE_PRIVATE)
        return p.getString("kind", null) != null || p.getString("address", null) != null
    }

    /**
     * Called at app start: connects to the adapter used last time, else to the
     * only paired device that looks like an OBD adapter. Never starts the demo
     * car. Does nothing if already connected or nothing suitable is paired.
     */
    fun autoConnect(context: Context) {
        if (state != ObdState.OFF) return
        val saved = context.getSharedPreferences("obd", Context.MODE_PRIVATE)
        if (saved.getString("kind", null) == "usb") {
            // A cable adapter used last time (plan 2.10): connect if it is plugged in and Kite may use it.
            val ids = saved.getString("usb_ids", null)
            val hit = UsbTransport.devices(context).firstOrNull { (d, _) ->
                UsbSerialRules.ids(d.vendorId, d.productId) == ids && UsbAccess.has(context, d)
            }
            if (hit != null) {
                AppLog.i("obd", "Auto-connect to the USB adapter $ids")
                connectUsb(context, saved.getString("name", null) ?: "USB adapter", hit.first.deviceName)
                return
            }
            statusText = "The USB adapter is not plugged in, or Kite needs permission again. Open the OBD screen to connect."
            AppLog.i("obd", "Auto-connect: USB adapter $ids not found or not allowed")
            return
        }
        if (!hasBluetoothPermission(context)) {
            statusText = "Not connected: the Nearby devices permission is not given."
            return
        }
        bluetoothState(context)?.let {
            statusText = it
            AppLog.i("obd", "Auto-connect skipped: $it")
            return
        }
        val prefs = context.getSharedPreferences("obd", Context.MODE_PRIVATE)
        // A BLE adapter is never "paired": connect straight to the saved one if its name looks right.
        val savedName = prefs.getString("name", null)
        val savedAddress = prefs.getString("address", null)
        if (prefs.getString("kind", null) == "ble" && savedName != null && savedAddress != null && looksLikeObd(savedName)) {
            AppLog.i("obd", "Auto-connect to $savedName over BLE: the adapter used last time")
            connectBle(context, savedName, savedAddress)
            return
        }
        val paired = pairedDevices(context).map { it.name to it.address }
        when (val t = AdapterNames.autoTarget(paired, prefs.getString("address", null))) {
            is AdapterNames.AutoTarget.Skip -> {
                statusText = t.why.substringBefore(" Skipped") + if (t.why.startsWith("No OBD")) " Open the OBD screen to pair and connect one." else ""
                AppLog.i("obd", "Auto-connect: ${t.why} (${paired.size} paired devices)")
            }
            is AdapterNames.AutoTarget.Connect -> {
                AppLog.i("obd", "Auto-connect to ${t.name}: ${t.why}")
                connectBluetooth(context, t.name, t.address)
            }
        }
    }

    /**
     * A paired adapter over Bluetooth Classic (D79). A device Android calls
     * headphones, a phone and so on is not tried at all: Kite says what it is.
     * A paired device that only speaks BLE goes over BLE. A dual-mode adapter
     * whose serial link fails is tried over BLE as well (Vgate iCar Pro).
     */
    fun connectBluetooth(context: Context, name: String, address: String) {
        val app = context.applicationContext
        val info = pairedInfo(app, address)
        AppLog.i("obd", "Connect to $name: class ${info?.major?.let { "0x" + Integer.toHexString(it) } ?: "?"}, type ${info?.type ?: "?"}")
        info?.notAdapter?.let { what ->
            job?.cancel()
            poller = null
            source = "$name ($address)"
            startInfo = null
            rows = emptyList()
            state = ObdState.FAILED
            statusText = ObdLinkText.gaveUp(name, 0, "", what)
            log("link", "Not tried: Android says $name is $what")
            AppLog.i("obd", "Not connecting to $name: Android says it is $what")
            return
        }
        if (info?.bleOnly == true) {
            AppLog.i("obd", "$name is BLE only: connecting over BLE")
            connectBle(app, name, address)
            return
        }
        app.getSharedPreferences("obd", Context.MODE_PRIVATE).edit().putString("address", address).putString("name", name).putString("kind", "classic").apply()
        val dual = info?.type == BtDeviceRules.TYPE_DUAL
        run(app, "$name ($address)") {
            val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw ObdLinkException("no Bluetooth on this tablet")
            try {
                val (transport, how) = BluetoothTransport.connect(adapter, address) { log("link", it) }
                log("link", "Bluetooth open ($how)")
                transport
            } catch (e: ObdLinkException) {
                if (!dual) throw e
                log("link", "Serial link failed; $name also speaks BLE, trying that")
                val (transport, how) = BleTransport.connect(app, address)
                log("link", "Bluetooth open ($how)")
                transport
            }
        }
    }

    /** An adapter over Bluetooth Low Energy (plan step 2.5). No pairing needed. */
    fun connectBle(context: Context, name: String, address: String) {
        val app = context.applicationContext
        app.getSharedPreferences("obd", Context.MODE_PRIVATE).edit().putString("address", address).putString("name", name).putString("kind", "ble").apply()
        run(app, "$name ($address, BLE)") {
            val (transport, how) = BleTransport.connect(app, address)
            log("link", "Bluetooth open ($how)")
            transport
        }
    }

    /**
     * An ELM327 cable adapter on the USB port (plan 2.10, D65). Kite must already
     * have Android's permission for the device ([app.kite.probe.obd.usb.UsbAccess]).
     */
    fun connectUsb(context: Context, label: String, deviceName: String) {
        val app = context.applicationContext
        val ids = app.getSystemService(android.hardware.usb.UsbManager::class.java)?.deviceList?.get(deviceName)
            ?.let { UsbSerialRules.ids(it.vendorId, it.productId) }
        app.getSharedPreferences("obd", Context.MODE_PRIVATE).edit()
            .putString("address", deviceName).putString("name", label).putString("kind", "usb").putString("usb_ids", ids).apply()
        run(app, "$label (USB)") {
            val (transport, how) = UsbTransport.connect(app, deviceName)
            log("link", "USB open ($how)")
            transport
        }
    }

    /** The demo car (D41): simulated drive with the check-engine lamp on and two sample codes, so every screen has something to show. */
    fun connectDemo(context: Context) {
        run(context.applicationContext, DEMO) { SimulatedCar(checkEngineOn = true) }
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
            var failedTries = 0
            var everConnected = false
            // Some clones drop Bluetooth on ATZ (AndrOBD FAQ): after a start-up that broke the link, use ATD (D79).
            var softReset = false
            var lastReason = ""
            try {
                while (isActive) {
                    var transport: ElmTransport? = null
                    var opened = false
                    try {
                        // Before the first real link the state stays CONNECTING: never "lost", "reconnecting" or "Disconnect" (D79).
                        if (everConnected) {
                            state = ObdState.RETRYING
                            statusText = "Reconnecting to $name…"
                        } else {
                            state = ObdState.CONNECTING
                            statusText = if (failedTries == 0) "Connecting to $name…"
                            else "Connecting to $name, try ${failedTries + 1} of ${AdapterNames.MAX_FAILED_TRIES}. Last try: $lastReason."
                        }
                        // Both lines in the journal: a connect that never returns shows as the first one alone.
                        AppLog.i("obd", "Opening $name")
                        val asked = SystemClock.elapsedRealtime()
                        transport = open()
                        AppLog.i("obd", "Opened $name in ${SystemClock.elapsedRealtime() - asked} ms")
                        opened = true
                        connectedAtMs = SystemClock.elapsedRealtime()
                        state = ObdState.STARTING
                        statusText = "Link open. Checking that the adapter answers…"
                        val p = ObdPoller(ElmSession(transport) { r -> onExchange(r, raw, decoded) })
                        p.useMultiPid = multiPid
                        val info = p.start(softReset)
                        startInfo = info
                        everConnected = true
                        AppLog.i("obd", "Connected to $name. Adapter ${info.elmVersion}, protocol ${info.protocol}, ${info.supported.size} values supported, ${info.faultCodes.size} stored codes")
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
                        AppLog.i("obd", "Stopped by the read-only guard: ${e.message}")
                        break
                    } catch (e: Exception) {
                        poller = null
                        val reason = ObdLinkText.plainReason(e.message ?: e.javaClass.simpleName)
                        lastReason = reason
                        log("error", "${e.javaClass.simpleName}: ${e.message}")
                        if (opened && state == ObdState.STARTING && !softReset) {
                            softReset = true
                            AppLog.i("obd", "Start-up broke after the link opened: next try uses ATD instead of ATZ")
                        }
                        if (everConnected) {
                            state = ObdState.RETRYING
                            statusText = ObdLinkText.lost(reason, backoffMs / 1000)
                            AppLog.i("obd", "Link lost: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                        } else {
                            failedTries++
                            AppLog.i("obd", "Try $failedTries to $name failed: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
                            if (failedTries >= AdapterNames.MAX_FAILED_TRIES) {
                                // Field report 1: endless retries against a device that is not an adapter.
                                state = ObdState.FAILED
                                statusText = ObdLinkText.gaveUp(name.substringBefore(" ("), failedTries, reason, null)
                                AppLog.i("obd", "Stopped after $failedTries failed tries to $name")
                                break
                            }
                            state = ObdState.CONNECTING
                            statusText = ObdLinkText.notYet(name.substringBefore(" ("), reason, failedTries, AdapterNames.MAX_FAILED_TRIES, backoffMs / 1000)
                        }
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

    // Log volume (D34): everything for 2 minutes after connecting, then errors
    // and 1 in 20 plain answers in obd_raw.log; obd.csv at most 2 rows/s per PID.
    @Volatile private var connectedAtMs = 0L
    private var rawCounter = 0L
    private val decodedGates = Array(256) { RateGate(ObdLogPolicy.DECODED_PERIOD_NS) }

    private fun onExchange(r: ElmResult, raw: CsvWriter, decoded: CsvWriter) {
        val reply = r.raw.replace("\r", "|").replace(">", "").trim('|', ' ')
        val plain = r.reply is ElmReply.Lines && r.command.startsWith("01") && r.command.length >= 4
        if (ObdLogPolicy.logRaw(SystemClock.elapsedRealtime() - connectedAtMs, plain, rawCounter++)) {
            raw.row(r.command, r.rttMs, reply)
        }
        log(r.command, "$reply  (${r.rttMs} ms)")
        if (!plain) return
        val lines = (r.reply as ElmReply.Lines).lines
        val now = SystemClock.elapsedRealtimeNanos()
        for ((pid, data) in ObdDecode.mode01(lines)) {
            val def = Pids[pid] ?: continue
            if (data.size < def.bytes) continue
            if (!decodedGates[pid and 0xFF].accept(now)) continue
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
                key = def.key,
                samples = p.answers[def.pid],
            )
        }
        lastRows = rows
        lastSource = source
    }
}
