package app.kite.probe.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import kotlin.math.min

/** An ELM327 adapter over Bluetooth Classic (Serial Port Profile), like the Vgate iCar Pro 2S. */
class BluetoothTransport private constructor(private val socket: BluetoothSocket) : ElmTransport {
    private val input = socket.inputStream
    private val output = socket.outputStream

    override suspend fun write(text: String) = withContext(Dispatchers.IO) {
        output.write(text.toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Long): Int = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        var result = 0
        while (true) {
            val available = try {
                input.available()
            } catch (e: IOException) {
                -1
            }
            if (available < 0) {
                result = -1
                break
            }
            if (available > 0) {
                result = input.read(buffer, 0, min(available, buffer.size))
                break
            }
            if (System.nanoTime() >= deadline) break
            delay(3)
        }
        result
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        /** The standard Serial Port Profile id. */
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /**
         * Opens the link (D79). Three ways, the fixes other ELM327 apps use for
         * "read failed, socket might closed or timeout, read ret: -1":
         * secure RFCOMM by the SPP id, the insecure variant some cheap stacks
         * need, then RFCOMM channel 1 directly (clones with a broken service
         * record). Discovery is stopped first, and Kite waits 600 ms after a
         * failed socket, because Android needs a moment before the next one.
         * [onTry] sees every attempt for the log. The caller must hold
         * BLUETOOTH_CONNECT (Android 12+).
         */
        @SuppressLint("MissingPermission")
        suspend fun connect(adapter: BluetoothAdapter, address: String, onTry: (String) -> Unit = {}): Pair<BluetoothTransport, String> =
            withContext(Dispatchers.IO) {
                // Discovery slows a connection down. Stopping it needs a permission we do not ask for, so ignore failure.
                runCatching { adapter.cancelDiscovery() }
                val device: BluetoothDevice = adapter.getRemoteDevice(address)
                var last: Exception? = null
                for ((i, way) in WAYS.withIndex()) {
                    if (i > 0) delay(GAP_MS)
                    val socket = try {
                        open(device, way)
                    } catch (e: Exception) {
                        // IOException, or a reflection error on stacks without channel sockets.
                        last = e
                        onTry("$way: no socket (${e.message ?: e.javaClass.simpleName})")
                        continue
                    }
                    try {
                        socket.connect()
                        onTry("$way: open")
                        return@withContext Pair(BluetoothTransport(socket), way)
                    } catch (e: IOException) {
                        last = e
                        onTry("$way: ${e.message ?: e.javaClass.simpleName}")
                        runCatching { socket.close() }
                    }
                }
                throw ObdLinkException("could not open the Bluetooth link (${last?.message ?: "unknown reason"})")
            }

        private val WAYS = listOf("secure RFCOMM", "insecure RFCOMM", "RFCOMM channel 1")
        private const val GAP_MS = 600L

        @SuppressLint("MissingPermission", "DiscouragedPrivateApi", "PrivateApi")
        private fun open(device: BluetoothDevice, way: String): BluetoothSocket = when (way) {
            "secure RFCOMM" -> device.createRfcommSocketToServiceRecord(SPP)
            "insecure RFCOMM" -> device.createInsecureRfcommSocketToServiceRecord(SPP)
            // Hidden API, but the long-standing fix for clones whose SDP record is wrong.
            else -> device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(device, 1) as BluetoothSocket
        }
    }
}
