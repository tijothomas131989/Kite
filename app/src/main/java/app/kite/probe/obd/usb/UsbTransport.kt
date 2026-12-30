package app.kite.probe.obd.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ElmSession
import app.kite.probe.obd.ElmTransport
import app.kite.probe.obd.ObdLinkException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An ELM327 cable adapter over USB (plan 2.10, D65): Kite's own small driver for
 * FTDI, CH340/CH341, CP210x, PL2303 and standard CDC serial chips. 8N1 only, no
 * flow control: all an ELM327 needs. No library and no INTERNET permission.
 * Every step is logged, so a failed field test explains itself.
 */
class UsbTransport private constructor(
    private val manager: UsbManager,
    private val device: UsbDevice,
    private val conn: UsbDeviceConnection,
    private val claimed: List<UsbInterface>,
    private val inEp: UsbEndpoint,
    private val outEp: UsbEndpoint,
    val chip: UsbChip,
) : ElmTransport {
    private val raw = ByteArray(maxOf(inEp.maxPacketSize, 64) * 8)
    private val stripped = ByteArray(raw.size)
    private var lastPresenceCheck = 0L

    @Volatile private var closed = false

    override suspend fun write(text: String) = withContext(Dispatchers.IO) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        var off = 0
        while (off < bytes.size) {
            val n = conn.bulkTransfer(outEp, bytes, off, bytes.size - off, WRITE_TIMEOUT_MS)
            if (n <= 0) throw ObdLinkException("USB write failed (${device.deviceName})")
            off += n
        }
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Long): Int = withContext(Dispatchers.IO) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!closed) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return@withContext 0
            val n = conn.bulkTransfer(inEp, raw, raw.size, left.coerceIn(5, 100).toInt())
            if (n > 0) {
                val got = if (chip == UsbChip.FTDI) UsbSerialRules.ftdiStrip(raw, n, inEp.maxPacketSize, stripped) else n
                if (got > 0) {
                    val src = if (chip == UsbChip.FTDI) stripped else raw
                    val c = minOf(got, buffer.size)
                    System.arraycopy(src, 0, buffer, 0, c)
                    return@withContext c
                }
            } else if (!stillAttached()) {
                return@withContext -1
            }
        }
        -1
    }

    override fun close() {
        if (closed) return
        closed = true
        for (i in claimed) runCatching { conn.releaseInterface(i) }
        runCatching { conn.close() }
    }

    /** bulkTransfer gives -1 both for "nothing yet" and "unplugged"; ask Android once a second. */
    private fun stillAttached(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPresenceCheck < 1_000) return true
        lastPresenceCheck = now
        return manager.deviceList.containsKey(device.deviceName)
    }

    // ------------------------------------------------------------ chip set-up

    private fun out(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray? = null) {
        val r = conn.controlTransfer(requestType, request, value, index, data, data?.size ?: 0, CONTROL_TIMEOUT_MS)
        if (r < 0) throw ObdLinkException("USB set-up step failed (${chip.label}: request 0x${request.toString(16)})")
    }

    private fun inByte(requestType: Int, request: Int, value: Int, index: Int) {
        val b = ByteArray(2)
        conn.controlTransfer(requestType, request, value, index, b, b.size, CONTROL_TIMEOUT_MS)
    }

    private val iface get() = claimed.first().id

    private fun open() {
        when (chip) {
            UsbChip.FTDI -> {
                out(0x40, 0, 0, 1) // reset
                out(0x40, 1, 0x0303, 1) // DTR and RTS on
                out(0x40, 2, 0, 1) // no flow control
                out(0x40, 4, 8, 1) // 8 data bits, no parity, 1 stop
                out(0x40, 9, 4, 1) // 4 ms latency: short ELM replies arrive sooner
            }
            UsbChip.CH34X -> {
                inByte(0xC0, 0x5F, 0, 0) // version (logged by the chip only)
                out(0x40, 0xA1, 0, 0) // serial init
                out(0x40, 0x9A, 0x2518, 0xC3) // receive and send on, 8 data bits
                out(0x40, 0xA4, 0xFFFF xor ((1 shl 5) or (1 shl 6)), 0) // DTR and RTS on (active low)
            }
            UsbChip.CP210X -> {
                out(0x41, 0x00, 1, iface) // enable the interface
                out(0x41, 0x03, 0x0800, iface) // 8 data bits, no parity, 1 stop
                out(0x41, 0x07, 0x0303, iface) // DTR and RTS on
            }
            UsbChip.PL2303 -> {
                // The vendor start-up sequence every PL2303 driver sends.
                inByte(0xC0, 1, 0x8484, 0); out(0x40, 1, 0x0404, 0); inByte(0xC0, 1, 0x8484, 0)
                inByte(0xC0, 1, 0x8383, 0); inByte(0xC0, 1, 0x8484, 0); out(0x40, 1, 0x0404, 1)
                inByte(0xC0, 1, 0x8484, 0); inByte(0xC0, 1, 0x8383, 0)
                out(0x40, 1, 0, 1); out(0x40, 1, 1, 0)
                out(0x40, 1, 2, if (device.deviceClass == 0x02) 0x24 else 0x44)
                out(0x21, 0x22, 0x03, 0) // DTR and RTS on
            }
            UsbChip.CDC -> out(0x21, 0x22, 0x03, iface) // DTR and RTS on
        }
    }

    private fun speed(baud: Int) {
        when (chip) {
            UsbChip.FTDI -> UsbSerialRules.ftdiDivisor(baud).let { out(0x40, 3, it and 0xFFFF, it shr 16) }
            UsbChip.CH34X -> UsbSerialRules.ch34xBaud(baud).let { (a, b) ->
                out(0x40, 0x9A, 0x1312, a)
                out(0x40, 0x9A, 0x0F2C, b)
            }
            UsbChip.CP210X -> out(0x41, 0x1E, 0, iface, UsbSerialRules.cp210xBaud(baud))
            UsbChip.PL2303 -> out(0x21, 0x20, 0, 0, UsbSerialRules.lineCoding(baud))
            UsbChip.CDC -> out(0x21, 0x20, 0, iface, UsbSerialRules.lineCoding(baud))
        }
    }

    /** Clears bytes left from before (a boot banner, an old prompt). */
    private fun drain() {
        repeat(5) { if (conn.bulkTransfer(inEp, raw, raw.size, 30) <= 0) return }
    }

    companion object {
        private const val WRITE_TIMEOUT_MS = 1_000
        private const val CONTROL_TIMEOUT_MS = 1_000

        /** USB serial devices attached now that Kite can drive: (device, chip). */
        fun devices(context: Context): List<Pair<UsbDevice, UsbChip>> {
            val um = context.getSystemService(UsbManager::class.java) ?: return emptyList()
            return um.deviceList.values.sortedBy { it.deviceName }.mapNotNull { d ->
                UsbSerialRules.chipFor(d.vendorId, d.productId, hasCdcData(d))?.let { d to it }
            }
        }

        private fun hasCdcData(d: UsbDevice) = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }

        /**
         * Opens the adapter, sets 8N1 and finds its speed by asking "ATI" (read-only,
         * through the guard) at the usual speeds. Kite must already have USB permission.
         * Returns the transport and a line for the log.
         */
        suspend fun connect(context: Context, deviceName: String): Pair<UsbTransport, String> = withContext(Dispatchers.IO) {
            val um = context.getSystemService(UsbManager::class.java) ?: throw ObdLinkException("no USB host on this tablet")
            val d = um.deviceList[deviceName] ?: throw ObdLinkException("the USB adapter is not plugged in")
            if (!um.hasPermission(d)) throw ObdLinkException("Kite has no permission for this USB device yet. Tap Connect and allow it.")
            val chip = UsbSerialRules.chipFor(d.vendorId, d.productId, hasCdcData(d))
                ?: throw ObdLinkException("${UsbSerialRules.ids(d.vendorId, d.productId)} is not a USB serial chip Kite knows")
            val conn = um.openDevice(d) ?: throw ObdLinkException("Android would not open the USB device")
            val ids = UsbSerialRules.ids(d.vendorId, d.productId)
            try {
                val dataIf = if (chip == UsbChip.CDC) {
                    (0 until d.interfaceCount).map { d.getInterface(it) }.first { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA }
                } else {
                    d.getInterface(0)
                }
                val controlIf = if (chip == UsbChip.CDC) {
                    (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
                } else {
                    null
                }
                val claim = listOfNotNull(controlIf, dataIf).distinct()
                for (i in claim) if (!conn.claimInterface(i, true)) throw ObdLinkException("could not claim USB interface ${i.id}")
                var inEp: UsbEndpoint? = null
                var outEp: UsbEndpoint? = null
                for (e in 0 until dataIf.endpointCount) {
                    val ep = dataIf.getEndpoint(e)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN) inEp = inEp ?: ep else outEp = outEp ?: ep
                }
                if (inEp == null || outEp == null) throw ObdLinkException("no data endpoints on $ids")
                // Control requests go to the control interface for CDC, the data interface otherwise.
                val t = UsbTransport(um, d, conn, listOfNotNull(controlIf ?: dataIf, dataIf).distinct(), inEp, outEp, chip)
                AppLog.i("obd", "USB $ids ${chip.label}: ${d.interfaceCount} interfaces, in ${inEp.address} (${inEp.maxPacketSize} B), out ${outEp.address}")
                t.open()
                for (baud in UsbSerialRules.BAUDS) {
                    t.speed(baud)
                    t.drain()
                    val r = ElmSession(t).send("ATI", 1_200)
                    AppLog.i("obd", "USB $ids at $baud baud: ATI -> ${r.raw.replace("\r", "|").take(60)}")
                    if (UsbSerialRules.looksLikeElm(r.raw)) return@withContext t to "USB ${chip.label} $ids at $baud baud"
                }
                t.close()
                throw ObdLinkException("the USB adapter did not answer at ${UsbSerialRules.BAUDS.joinToString()} baud")
            } catch (e: Exception) {
                runCatching { conn.close() }
                throw e
            }
        }
    }
}
