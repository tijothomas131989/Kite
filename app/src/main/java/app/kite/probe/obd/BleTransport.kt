package app.kite.probe.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import app.kite.probe.log.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * An ELM327 adapter over Bluetooth Low Energy (plan step 2.5, D49: BLE first
 * on head units). Needs no pairing. The service table is read and logged; the
 * notify/write pairs from [BleGatt.candidates] are tried in turn until the
 * adapter answers "ATI" (D74). Replies arrive in small
 * packets and are put together in a [ByteQueue] until ElmSession sees '>'.
 */
@SuppressLint("MissingPermission") // the caller holds BLUETOOTH_CONNECT (Android 12+)
class BleTransport private constructor(
    private val gatt: BluetoothGatt,
    private val writeChar: BluetoothGattCharacteristic,
    @Volatile private var noResponse: Boolean,
    /** Whether the characteristic also takes writes without an answer: the fallback when answers never come. */
    private val canNoResponse: Boolean,
    private val packet: Int,
    private val queue: ByteQueue,
    private val writes: Channel<Int>,
    private val closed: () -> Boolean,
) : ElmTransport {

    override suspend fun write(text: String) {
        for (part in BleGatt.chunks(text.toByteArray(Charsets.US_ASCII), packet)) {
            if (closed()) throw ObdLinkException("BLE link closed")
            while (writes.tryReceive().isSuccess) Unit // a late answer to an earlier write must not count for this one
            val started = writeOnce(gatt, writeChar, part, noResponse)
            if (!started) throw ObdLinkException("BLE write refused")
            if (noResponse) {
                delay(8) // no answer comes; give the adapter a moment between packets
            } else {
                val status = withTimeoutOrNull(1_500) { writes.receive() }
                if (status == null) {
                    // Some adapters never confirm a write with answer, but take the bytes anyway
                    // or take writes without answer. Switch once, for the rest of this link.
                    if (!canNoResponse) throw ObdLinkException("BLE write not confirmed")
                    noResponse = true
                    AppLog.i("obdble", "Write not confirmed: switching to write without answer")
                    delay(8)
                } else if (status != BluetoothGatt.GATT_SUCCESS) throw ObdLinkException("BLE write failed (status $status)")
            }
        }
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Long): Int {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            if (queue.available() > 0) return queue.take(buffer)
            if (closed()) return -1
            if (System.nanoTime() >= deadline) return 0
            delay(3)
        }
    }

    /** Sends "ATI" and waits for any reply. Returns the text, or null when nothing came. Leaves the queue empty. */
    internal suspend fun probe(): String? {
        val buf = ByteArray(256)
        while (queue.available() > 0) queue.take(buf)
        try { write("ATI\r") } catch (e: ObdLinkException) { AppLog.i("obdble", "Probe: ${e.message}"); return null }
        val sb = StringBuilder()
        val deadline = System.nanoTime() + 2_500_000_000L
        while (System.nanoTime() < deadline) {
            val n = read(buf, 200)
            if (n < 0) return null
            if (n > 0) {
                sb.append(String(buf, 0, n, Charsets.US_ASCII))
                if (sb.contains('>')) break
            }
        }
        delay(50)
        while (queue.available() > 0) queue.take(buf)
        return sb.toString().takeIf { it.isNotBlank() }
    }

    override fun close() {
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
    }

    companion object {
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        @Suppress("DEPRECATION")
        private fun writeOnce(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, bytes: ByteArray, noResponse: Boolean): Boolean {
            val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            return if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(c, bytes, type) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                c.writeType = type
                c.value = bytes
                gatt.writeCharacteristic(c)
            }
        }

        @Suppress("DEPRECATION")
        private fun writeDescriptor(gatt: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean =
            if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(d, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            else { d.value = value; gatt.writeDescriptor(d) }

        private suspend fun subscribe(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, indicate: Boolean, done: Channel<Int>): Boolean {
            if (!gatt.setCharacteristicNotification(c, true)) return false
            val d = c.getDescriptor(CCCD) ?: return true // some adapters notify without a descriptor
            val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            while (done.tryReceive().isSuccess) Unit
            if (!writeDescriptor(gatt, d, value)) return false
            val ds = withTimeoutOrNull(3_000) { done.receive() }
            AppLog.i("obdble", "Subscribed (status ${ds ?: "no answer"})")
            return true
        }

        private suspend fun unsubscribe(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, done: Channel<Int>) {
            runCatching { gatt.setCharacteristicNotification(c, false) }
            val d = c.getDescriptor(CCCD) ?: return
            while (done.tryReceive().isSuccess) Unit
            if (runCatching { writeDescriptor(gatt, d, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) }.getOrDefault(false)) {
                withTimeoutOrNull(1_500) { done.receive() }
            }
        }

        /** Connects, reads the service table, subscribes to replies. Throws [ObdLinkException] with a plain reason. */
        suspend fun connect(context: Context, address: String): Pair<BleTransport, String> = withContext(Dispatchers.IO) {
            val manager = context.getSystemService(BluetoothManager::class.java) ?: throw ObdLinkException("no Bluetooth on this device")
            val device: BluetoothDevice = runCatching { manager.adapter.getRemoteDevice(address) }.getOrElse { throw ObdLinkException("bad address $address") }
            val queue = ByteQueue()
            val writes = Channel<Int>(Channel.CONFLATED)
            val connected = CompletableDeferred<Boolean>()
            val discovered = CompletableDeferred<Int>()
            val mtuDone = CompletableDeferred<Int>()
            val descriptorDone = Channel<Int>(Channel.CONFLATED)
            val isClosed = java.util.concurrent.atomic.AtomicBoolean(false)

            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    AppLog.i("obdble", "Connection state $newState (status $status)")
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) connected.complete(true)
                    if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        isClosed.set(true)
                        connected.complete(false)
                    }
                }
                override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { discovered.complete(status) }
                override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { mtuDone.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23) }
                override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { descriptorDone.trySend(status) }
                override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { writes.trySend(status) }
                override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { queue.put(value) }
                @Deprecated("Android 12 and older")
                override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                    @Suppress("DEPRECATION") c.value?.let { queue.put(it) }
                }
            }

            val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) ?: throw ObdLinkException("Android refused the BLE connection")
            try {
                if (withTimeoutOrNull(15_000) { connected.await() } != true) throw ObdLinkException("the adapter did not accept a BLE connection (is it on, and not connected to a phone?)")
                if (!gatt.discoverServices()) throw ObdLinkException("could not read the adapter's services")
                val st = withTimeoutOrNull(10_000) { discovered.await() } ?: throw ObdLinkException("the adapter did not list its services")
                if (st != BluetoothGatt.GATT_SUCCESS) throw ObdLinkException("reading services failed (status $st)")
                val table = gatt.services.map { s -> BleGatt.Service(s.uuid.toString(), s.characteristics.map { BleGatt.Characteristic(it.uuid.toString(), it.properties) }) }
                AppLog.i("obdble", "Services: ${BleGatt.describe(table)}")
                val picks = BleGatt.candidates(table)
                if (picks.isEmpty()) throw ObdLinkException("no serial-like service found: not an OBD adapter, or a layout Kite does not know yet (see the log)")

                // Bigger packets when the adapter allows; 20 bytes otherwise.
                val mtu = if (gatt.requestMtu(185)) withTimeoutOrNull(2_000) { mtuDone.await() } ?: 23 else 23
                AppLog.i("obdble", "MTU $mtu")

                // Try each layout until the adapter answers "ATI" (its name; read-only AT command).
                var chosen: Pair<BleTransport, String>? = null
                for ((i, pick) in picks.withIndex()) {
                    if (isClosed.get()) throw ObdLinkException("the adapter closed the BLE link")
                    AppLog.i("obdble", "Try ${i + 1}/${picks.size}: ${pick.why}: notify ${pick.notify}, write ${pick.write}${if (pick.writeNoResponse) " (no response)" else ""}")
                    val service = gatt.getService(UUID.fromString(pick.service)) ?: continue
                    val notifyChar = service.getCharacteristic(UUID.fromString(pick.notify)) ?: continue
                    val writeChar = service.getCharacteristic(UUID.fromString(pick.write)) ?: continue
                    if (!subscribe(gatt, notifyChar, pick.indicate, descriptorDone)) { AppLog.i("obdble", "Could not subscribe"); continue }
                    val t = BleTransport(gatt, writeChar, pick.writeNoResponse, pick.canWriteNoResponse, (mtu - 3).coerceIn(20, 180), queue, writes) { isClosed.get() }
                    val answer = t.probe()
                    if (answer != null) {
                        AppLog.i("obdble", "Adapter answered: ${answer.trim().replace("\r", " ").take(60)}")
                        chosen = t to "BLE, ${pick.why}, MTU $mtu"
                        break
                    }
                    AppLog.i("obdble", "No answer on this layout")
                    unsubscribe(gatt, notifyChar, descriptorDone)
                }
                chosen ?: throw ObdLinkException("the adapter took the BLE link but did not answer on any of its ${picks.size} channels (see the log)")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) { runCatching { gatt.close() }; throw e }
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
                throw if (e is ObdLinkException) e else ObdLinkException("BLE: ${e.javaClass.simpleName} ${e.message.orEmpty()}")
            }
        }
    }
}
