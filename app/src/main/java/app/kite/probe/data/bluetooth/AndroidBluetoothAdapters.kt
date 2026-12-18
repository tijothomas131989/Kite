package app.kite.probe.data.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.repository.BluetoothAdapters
import app.kite.probe.log.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Classic discovery and a BLE scan together, and pairing with a PIN sent by
 * Kite (plan steps 2.3 and 2.4). Field report 1: pairing in the car unit's
 * own Bluetooth settings failed, so Kite pairs by itself.
 *
 * Everything is logged under "obdpair", so a failed field test explains itself.
 * Permission checks happen before each call; lint cannot see them.
 */
@SuppressLint("MissingPermission")
class AndroidBluetoothAdapters(context: Context) : BluetoothAdapters {
    private val app = context.applicationContext
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val seen = LinkedHashMap<String, FoundDevice>()

    private val _found = MutableStateFlow<List<FoundDevice>>(emptyList())
    override val found: StateFlow<List<FoundDevice>> = _found
    private val _scanning = MutableStateFlow(false)
    override val scanning: StateFlow<Boolean> = _scanning

    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun canScan() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) has(Manifest.permission.BLUETOOTH_SCAN) && has(Manifest.permission.BLUETOOTH_CONNECT)
        else has(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun canConnect() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || has(Manifest.permission.BLUETOOTH_CONNECT)

    /** Android 10 and 11 find Bluetooth devices only while Location is switched on. */
    private fun locationOn(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        val lm = app.getSystemService(LocationManager::class.java) ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm.isLocationEnabled else true
    }

    override fun status(): BtStatus = when {
        adapter == null -> BtStatus.NO_BLUETOOTH
        !canScan() || !canConnect() -> BtStatus.NO_PERMISSION
        !adapter.isEnabled -> BtStatus.OFF
        !locationOn() -> BtStatus.LOCATION_OFF
        else -> BtStatus.READY
    }

    private fun publish() {
        _found.value = seen.values.toList()
    }

    private fun put(d: FoundDevice) {
        val old = seen[d.address]
        seen[d.address] = if (old == null) d else old.copy(
            name = d.name ?: old.name,
            rssi = d.rssi ?: old.rssi,
            kind = if (old.kind != d.kind && old.kind != BtKind.UNKNOWN && d.kind != BtKind.UNKNOWN) BtKind.DUAL else if (d.kind != BtKind.UNKNOWN) d.kind else old.kind,
            bonded = d.bonded || old.bonded,
        )
        if (old == null) AppLog.i("obdpair", "Found ${d.name ?: "unnamed"} ${d.address} ${d.kind} rssi ${d.rssi ?: "?"}${if (d.bonded) " (paired)" else ""}")
        publish()
    }

    private fun kindOf(device: BluetoothDevice): BtKind = when (runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)) {
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> BtKind.CLASSIC
        BluetoothDevice.DEVICE_TYPE_LE -> BtKind.BLE
        BluetoothDevice.DEVICE_TYPE_DUAL -> BtKind.DUAL
        else -> BtKind.UNKNOWN
    }

    private fun addBonded() {
        val a = adapter ?: return
        if (!canConnect() || !a.isEnabled) return
        runCatching { a.bondedDevices.orEmpty() }.getOrDefault(emptySet()).forEach { d ->
            put(FoundDevice(runCatching { d.name }.getOrNull(), d.address, kindOf(d), null, bonded = true))
        }
    }

    private val classicReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val d = device(intent) ?: return
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt().takeIf { it != Short.MIN_VALUE.toInt() }
                    val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: runCatching { d.name }.getOrNull()
                    put(FoundDevice(name, d.address, kindOf(d).let { if (it == BtKind.UNKNOWN) BtKind.CLASSIC else it }, rssi, d.bondState == BluetoothDevice.BOND_BONDED))
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> AppLog.i("obdpair", "Classic scan finished: ${seen.size} devices so far")
            }
        }
    }

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device
            val name = result.scanRecord?.deviceName ?: runCatching { d.name }.getOrNull()
            put(FoundDevice(name, d.address, BtKind.BLE, result.rssi, d.bondState == BluetoothDevice.BOND_BONDED))
        }

        override fun onScanFailed(errorCode: Int) {
            AppLog.i("obdpair", "BLE scan failed: error $errorCode")
        }
    }

    private var registered = false
    private val stopLater = Runnable { stopScan() }

    override fun startScan(): String? {
        val a = adapter ?: return "This device has no Bluetooth."
        when (status()) {
            BtStatus.NO_PERMISSION -> return "Allow \"Nearby devices\" (and Location on Android 11 and older) first."
            BtStatus.OFF -> return "Bluetooth is off. Turn it on first."
            BtStatus.LOCATION_OFF -> return "Turn on Location: Android ${Build.VERSION.RELEASE} finds Bluetooth devices only while Location is on. Kite does not use it for this."
            else -> Unit
        }
        stopScan()
        seen.clear()
        addBonded()
        if (!registered) {
            val f = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            ContextCompat.registerReceiver(app, classicReceiver, f, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        val classic = runCatching { a.startDiscovery() }.getOrElse { AppLog.i("obdpair", "Classic scan refused: ${it.javaClass.simpleName} ${it.message}"); false }
        val ble = runCatching {
            a.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), bleCallback) != null
        }.getOrElse { AppLog.i("obdpair", "BLE scan refused: ${it.javaClass.simpleName} ${it.message}"); false }
        AppLog.i("obdpair", "Scan started: classic=$classic, ble=$ble, ${seen.size} paired devices listed")
        if (!classic && !ble) return "Android refused to scan. Turn Bluetooth off and on, then try again."
        _scanning.value = true
        main.postDelayed(stopLater, SCAN_MS)
        return null
    }

    override fun stopScan() {
        main.removeCallbacks(stopLater)
        val a = adapter ?: return
        if (!_scanning.value) return
        runCatching { a.cancelDiscovery() }
        runCatching { a.bluetoothLeScanner?.stopScan(bleCallback) }
        _scanning.value = false
        AppLog.i("obdpair", "Scan stopped: ${seen.size} devices")
    }

    /** Pairing never closes the app: Android may refuse any Bluetooth call (permission taken away, Bluetooth off), D72. */
    override suspend fun pair(address: String, pin: String): PairOutcome = try {
        pairOnce(address, pin)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.i("obdpair", "Pairing stopped: ${e.javaClass.simpleName}: ${e.message}")
        PairOutcome.Failed("Android refused (${e.javaClass.simpleName})")
    }

    private suspend fun pairOnce(address: String, pin: String): PairOutcome {
        val a = adapter ?: return PairOutcome.Failed("no Bluetooth")
        if (!canConnect()) return PairOutcome.Failed("the Nearby devices permission is missing")
        stopScan()
        val device = runCatching { a.getRemoteDevice(address) }.getOrElse { return PairOutcome.Failed("bad address $address") }
        if (device.bondState == BluetoothDevice.BOND_BONDED) return PairOutcome.AlreadyPaired
        val done = CompletableDeferred<PairOutcome>()
        var sawBonding = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val d = device(intent) ?: return
                if (!d.address.equals(address, ignoreCase = true)) return
                when (intent.action) {
                    BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                        val variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                        AppLog.i("obdpair", "Pairing request from $address, variant $variant")
                        if (variant == BluetoothDevice.PAIRING_VARIANT_PIN || variant == VARIANT_PIN_16_DIGITS) {
                            val ok = runCatching { d.setPin(pin.toByteArray(Charsets.US_ASCII)) }.getOrElse { AppLog.i("obdpair", "setPin refused: ${it.message}"); false }
                            AppLog.i("obdpair", "Sent PIN $pin: ${if (ok) "accepted by Android" else "refused by Android"}")
                            // Hide Android's PIN box when Kite already answered; some units show it anyway.
                            if (ok && isOrderedBroadcast) runCatching { abortBroadcast() }
                        } else {
                            AppLog.i("obdpair", "The adapter asks to confirm a number: the user taps Pair on Android's prompt")
                        }
                    }
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                        val reason = intent.getIntExtra(EXTRA_REASON, -1)
                        AppLog.i("obdpair", "Bond state $address: ${bondName(state)}${if (reason >= 0) ", reason $reason" else ""}")
                        when (state) {
                            BluetoothDevice.BOND_BONDING -> sawBonding = true
                            BluetoothDevice.BOND_BONDED -> done.complete(PairOutcome.Paired)
                            BluetoothDevice.BOND_NONE -> if (sawBonding) done.complete(PairOutcome.Failed(reasonText(reason)))
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            priority = 999
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            AppLog.i("obdpair", "Pairing ${runCatching { device.name }.getOrNull() ?: address} with PIN $pin")
            if (!device.createBond()) {
                // createBond answers false when a bond is already being made; give it a moment.
                if (device.bondState == BluetoothDevice.BOND_BONDED) return PairOutcome.AlreadyPaired
                if (device.bondState != BluetoothDevice.BOND_BONDING) return PairOutcome.Failed("Android refused to start pairing")
                sawBonding = true
            }
            return withTimeoutOrNull(PAIR_TIMEOUT_MS) { done.await() } ?: PairOutcome.TimedOut
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
        }
    }

    @Suppress("DEPRECATION")
    private fun device(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

    private fun bondName(s: Int) = when (s) {
        BluetoothDevice.BOND_NONE -> "not paired"
        BluetoothDevice.BOND_BONDING -> "pairing"
        BluetoothDevice.BOND_BONDED -> "paired"
        else -> "state $s"
    }

    /** Android's hidden UNBOND_REASON_* codes, in plain words. */
    private fun reasonText(r: Int) = when (r) {
        1 -> "wrong PIN"
        2 -> "the adapter refused"
        3 -> "cancelled"
        4 -> "the adapter did not answer"
        5, 6 -> "no answer in time"
        7 -> "too many tries"
        8 -> "removed"
        9 -> "the adapter asked to repeat"
        else -> "pairing failed${if (r >= 0) " (code $r)" else ""}"
    }

    companion object {
        const val SCAN_MS = 15_000L
        const val PAIR_TIMEOUT_MS = 30_000L
        private const val VARIANT_PIN_16_DIGITS = 5
        private const val EXTRA_REASON = "android.bluetooth.device.extra.REASON"
    }
}
