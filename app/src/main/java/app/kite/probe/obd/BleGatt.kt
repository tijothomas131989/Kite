package app.kite.probe.obd

/**
 * Picking the serial-like pair of characteristics on a BLE OBD adapter
 * (plan step 2.5). Pure: tested in BleGattTest.
 *
 * BLE has no standard serial port. ELM327 clones use a few vendor layouts
 * (FFF0/FFF1/FFF2, FFE0/FFE1, 18F0/2AF0/2AF1, ...). Kite tries the known ones
 * first, then any service with one characteristic it can be told about
 * (notify or indicate) and one it can write to.
 *
 * Vgate adapters ("IOS-Vlink", iCar Pro BLE, vLinker BLE) also list 18F0, but
 * they answer only on their own service E7810A71 with one characteristic
 * BEF8D6C9 for both ways (field report 18 Dec 2026: writes to 2AF1 were never
 * confirmed; the same was reported by other developers). So that one comes
 * first, and [candidates] gives every usable layout in order: the transport
 * tries the next one when an adapter does not answer.
 */
object BleGatt {
    const val PROP_READ = 0x02
    const val PROP_WRITE_NO_RESPONSE = 0x04
    const val PROP_WRITE = 0x08
    const val PROP_NOTIFY = 0x10
    const val PROP_INDICATE = 0x20

    data class Characteristic(val uuid: String, val properties: Int)
    data class Service(val uuid: String, val characteristics: List<Characteristic>)

    /** The chosen pair, and why, for the log. */
    data class Pick(
        val service: String, val notify: String, val write: String,
        val writeNoResponse: Boolean, val indicate: Boolean, val why: String,
        val canWriteNoResponse: Boolean = writeNoResponse,
    )

    private fun short(uuid: String): String {
        val u = uuid.lowercase()
        return if (u.length == 36 && u.endsWith("-0000-1000-8000-00805f9b34fb") && u.startsWith("0000")) u.substring(4, 8) else u
    }

    /** Known layouts: service, notify characteristic, write characteristic (short ids). */
    private val KNOWN = listOf(
        Triple(VGATE_SERVICE, VGATE_DATA, VGATE_DATA),
        Triple("fff0", "fff1", "fff2"),
        Triple("ffe0", "ffe1", "ffe1"),
        Triple("18f0", "2af0", "2af1"),
        Triple("ffe0", "ffe1", "ffe2"),
    )

    /** Standard services that never carry the adapter's data. */
    private val SKIP = setOf("1800", "1801", "180a", "180f", "1805")

    private fun canNotify(p: Int) = p and (PROP_NOTIFY or PROP_INDICATE) != 0
    private fun canWrite(p: Int) = p and (PROP_WRITE or PROP_WRITE_NO_RESPONSE) != 0

    /** The best layout, or null when none is usable. */
    fun choose(services: List<Service>): Pick? = candidates(services).firstOrNull()

    /** Every usable layout, best first, each once: known layouts, then any other service with notify and write. */
    fun candidates(services: List<Service>): List<Pick> {
        val out = ArrayList<Pick>()
        fun add(p: Pick) { if (out.none { it.service == p.service && it.notify == p.notify && it.write == p.write }) out += p }
        for ((s, n, w) in KNOWN) {
            val svc = services.firstOrNull { short(it.uuid) == s } ?: continue
            val nc = svc.characteristics.firstOrNull { short(it.uuid) == n && canNotify(it.properties) } ?: continue
            val wc = svc.characteristics.firstOrNull { short(it.uuid) == w && canWrite(it.properties) } ?: continue
            add(pick(svc, nc, wc, "known layout ${label(s)}/${label(n)}/${label(w)}"))
        }
        for (svc in services) {
            if (short(svc.uuid) in SKIP) continue
            val nc = svc.characteristics.firstOrNull { canNotify(it.properties) } ?: continue
            // Prefer a separate write characteristic; else the same one if it can write too.
            val wc = svc.characteristics.firstOrNull { it.uuid != nc.uuid && canWrite(it.properties) }
                ?: nc.takeIf { canWrite(it.properties) } ?: continue
            add(pick(svc, nc, wc, "service with notify and write: ${label(short(svc.uuid))}"))
        }
        return out
    }

    /** Vgate's own data service and its one characteristic (notify and write). */
    const val VGATE_SERVICE = "e7810a71-73ae-499d-8c15-faa9aef0c3f2"
    const val VGATE_DATA = "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"

    private fun label(id: String) = when (id) {
        VGATE_SERVICE -> "Vgate e7810a71"
        VGATE_DATA -> "bef8d6c9"
        else -> id
    }

    private fun pick(svc: Service, n: Characteristic, w: Characteristic, why: String) = Pick(
        service = svc.uuid, notify = n.uuid, write = w.uuid,
        // Plain write (with answer) is slower but safer; use it when offered.
        // The transport falls back to write-without-answer when answers never come.
        writeNoResponse = w.properties and PROP_WRITE == 0,
        canWriteNoResponse = w.properties and PROP_WRITE_NO_RESPONSE != 0,
        indicate = n.properties and PROP_NOTIFY == 0,
        why = why,
    )

    /** Splits [bytes] into pieces of at most [size] bytes (BLE packets: MTU − 3). */
    fun chunks(bytes: ByteArray, size: Int): List<ByteArray> {
        require(size > 0)
        if (bytes.isEmpty()) return emptyList()
        return (bytes.indices step size).map { bytes.copyOfRange(it, minOf(it + size, bytes.size)) }
    }

    /** A one-line description of the service table, for the log. */
    fun describe(services: List<Service>): String = services.joinToString("; ") { s ->
        short(s.uuid) + "[" + s.characteristics.joinToString(",") { c -> short(c.uuid) + ":" + props(c.properties) } + "]"
    }

    private fun props(p: Int) = buildString {
        if (p and PROP_READ != 0) append('r')
        if (p and PROP_WRITE != 0) append('w')
        if (p and PROP_WRITE_NO_RESPONSE != 0) append('W')
        if (p and PROP_NOTIFY != 0) append('n')
        if (p and PROP_INDICATE != 0) append('i')
    }
}

/**
 * Bytes that arrived by notification, waiting to be read. Fixed size, no
 * allocation per packet (rule 7). Thread-safe.
 */
class ByteQueue(capacity: Int = 8192) {
    private val buf = ByteArray(capacity)
    private var head = 0
    private var size = 0

    @Synchronized
    fun put(bytes: ByteArray) {
        for (b in bytes) {
            if (size == buf.size) { head = (head + 1) % buf.size; size-- } // full: drop the oldest byte
            buf[(head + size) % buf.size] = b
            size++
        }
    }

    /** Moves up to [out].size bytes into [out]; returns how many. */
    @Synchronized
    fun take(out: ByteArray): Int {
        val n = minOf(size, out.size)
        for (i in 0 until n) out[i] = buf[(head + i) % buf.size]
        head = (head + n) % buf.size
        size -= n
        return n
    }

    @Synchronized
    fun available(): Int = size
}
