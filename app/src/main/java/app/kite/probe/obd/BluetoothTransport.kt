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
         * Opens the link: secure RFCOMM first, then the insecure variant some
         * cheap stacks need. Returns the transport and which way worked.
         * The caller must hold BLUETOOTH_CONNECT (Android 12+).
         */
        @SuppressLint("MissingPermission")
        suspend fun connect(adapter: BluetoothAdapter, address: String): Pair<BluetoothTransport, String> =
            withContext(Dispatchers.IO) {
                // Discovery slows a connection down. Stopping it needs a permission we do not ask for, so ignore failure.
                runCatching { adapter.cancelDiscovery() }
                val device: BluetoothDevice = adapter.getRemoteDevice(address)
                var last: Exception? = null
                for (secure in listOf(true, false)) {
                    val socket = try {
                        if (secure) device.createRfcommSocketToServiceRecord(SPP) else device.createInsecureRfcommSocketToServiceRecord(SPP)
                    } catch (e: IOException) {
                        last = e
                        continue
                    }
                    try {
                        socket.connect()
                        return@withContext Pair(BluetoothTransport(socket), if (secure) "secure RFCOMM" else "insecure RFCOMM")
                    } catch (e: IOException) {
                        last = e
                        runCatching { socket.close() }
                    }
                }
                throw ObdLinkException("could not open the Bluetooth link (${last?.message ?: "unknown reason"})")
            }
    }
}
