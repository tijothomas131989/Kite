package app.kite.probe.obd

import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A pretend car behind a pretend ELM327, so every screen can be checked
 * without a car. It drives a one-minute loop: idle, pull away through the
 * gears, cruise at 60 km/h, brake, idle. It answers like a CAN car would.
 */
class SimulatedCar(
    private val nanoTime: () -> Long = System::nanoTime,
    private val latencyMs: Long = 25,
    private val checkEngineOn: Boolean = false,
) : ElmTransport {
    private val startNs = nanoTime()
    private var pending = ""
    private var closed = false

    val supported: Set<Int> = setOf(
        0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1C, 0x1F, 0x21, 0x2F, 0x31, 0x33, 0x42, 0x46, 0x51,
    )

    override suspend fun write(text: String) {
        if (closed) throw ObdLinkException("closed")
        val cmd = ObdGuard.normalise(text)
        delay(latencyMs)
        pending = answer(cmd) + "\r\r>"
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Long): Int {
        if (closed) return -1
        if (pending.isEmpty()) {
            delay(min(timeoutMs, 50))
            return 0
        }
        val n = min(buffer.size, pending.length)
        for (i in 0 until n) buffer[i] = pending[i].code.toByte()
        pending = pending.substring(n)
        return n
    }

    override fun close() {
        closed = true
    }

    /** Where the pretend car is in its one-minute loop. */
    class State(val speed: Double, val rpm: Double, val throttle: Double, val load: Double, val coolant: Double)

    fun state(): State {
        val t = (nanoTime() - startNs) / 1e9
        val c = t % 60.0
        val speed = when {
            c < 5 -> 0.0
            c < 20 -> (c - 5) / 15 * 60
            c < 40 -> 60.0
            c < 50 -> 60 - (c - 40) / 10 * 60
            else -> 0.0
        }
        val accelerating = c in 5.0..20.0
        val rpm = if (speed < 1) 800.0 else {
            // Pretend gears: 1st up to 15 km/h, 2nd to 30, 3rd to 45, then 4th.
            val ratio = when {
                speed < 15 -> 130.0
                speed < 30 -> 75.0
                speed < 45 -> 52.0
                else -> 38.0
            }
            max(1000.0, speed * ratio)
        }
        val throttle = if (accelerating) 35.0 else if (speed > 1 && c < 40) 14.0 else 0.0
        val load = if (accelerating) 70.0 else if (speed > 1) 35.0 else 20.0
        val coolant = min(90.0, 40.0 + t / 6)
        return State(speed, rpm, throttle, load, coolant)
    }

    private fun answer(cmd: String): String {
        if (!ObdGuard.isAllowed(cmd)) return "?"
        return when (cmd) {
            "ATZ" -> "\r\rELM327 v2.3"
            "ATI" -> "ELM327 v2.3"
            "AT@1" -> "Kite simulated car"
            "ATRV" -> "14.1V"
            "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            "ATDPN" -> "A6"
            "03" -> if (checkEngineOn) "430201330420" else "4300"
            "0902" -> "014\r0:490201314B49\r1:54453030303030\r2:30303030303031"
            else -> if (cmd.startsWith("AT")) "OK" else mode01(cmd)
        }
    }

    private fun mode01(cmd: String): String {
        val pids = (2 until cmd.length step 2).map { cmd.substring(it, it + 2).toInt(16) }
        val s = state()
        val out = StringBuilder("41")
        for (pid in pids) {
            val data = data(pid, s) ?: continue
            out.append(Pids.hex2(pid))
            data.forEach { out.append(Pids.hex2(it)) }
        }
        return if (out.length == 2) "NO DATA" else out.toString()
    }

    private fun data(pid: Int, s: State): IntArray? {
        if (pid % 0x20 == 0 && pid <= 0xC0) return bitmap(pid)
        if (pid !in supported) return null
        fun one(v: Double) = intArrayOf(v.roundToInt().coerceIn(0, 255))
        fun two(v: Double) = v.roundToInt().coerceIn(0, 65535).let { intArrayOf(it shr 8, it and 0xFF) }
        val maf = 2.0 + s.rpm / 1000 * (1.5 + s.throttle / 10)
        return when (pid) {
            0x01 -> intArrayOf(if (checkEngineOn) 0x82 else 0x00, 0x07, 0x65, 0x00)
            0x04 -> one(s.load * 255 / 100)
            0x05 -> one(s.coolant + 40)
            0x0B -> one(30 + s.load * 0.7)
            0x0C -> two(s.rpm * 4)
            0x0D -> one(s.speed)
            0x0F -> one(32.0 + 40)
            0x10 -> two(maf * 100)
            0x11 -> one(s.throttle * 255 / 100)
            0x1C -> one(6.0)
            0x1F -> two((nanoTime() - startNs) / 1e9)
            0x21 -> two(0.0)
            0x2F -> one(62.0 * 255 / 100)
            0x31 -> two(1234.0)
            0x33 -> one(100.0)
            0x42 -> two(14100.0)
            0x46 -> one(31.0 + 40)
            0x51 -> one(1.0)
            else -> null
        }
    }

    private fun bitmap(base: Int): IntArray? {
        val all = supported + (0x20..0xC0 step 0x20).filter { next -> supported.any { it > next } }
        val bytes = IntArray(4)
        var any = false
        for (pid in base + 1..base + 0x20) {
            if (pid in all) {
                val i = pid - base - 1
                bytes[i / 8] = bytes[i / 8] or (0x80 shr (i % 8))
                any = true
            }
        }
        return if (any || base == 0) bytes else null
    }
}
