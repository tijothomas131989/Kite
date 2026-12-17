package app.kite.probe.domain.usecase

import java.util.Locale

/**
 * The supported-PID table of the OBD LAB (plan 2.11): Mode 01 PIDs in blocks of 32,
 * the same blocks the car reports with 0100, 0120, 0140 and 0160 (and later ones
 * if the car has them). The block markers themselves (20, 40, ...) are left out.
 */
object PidGrid {
    data class Block(val base: Int, val pids: List<Int>, val offered: List<Int>) {
        /** For example "01–20". */
        val range: String get() = String.format(Locale.ROOT, "%02X–%02X", base + 1, base + 0x20)
    }

    private val ALWAYS = listOf(0x00, 0x20, 0x40, 0x60)

    fun blocks(supported: Set<Int>): List<Block> {
        val bases = (ALWAYS + supported.filter { it in 1..0xFF }.map { (it - 1) / 0x20 * 0x20 }).distinct().sorted()
        return bases.map { base ->
            val pids = (base + 1..base + 0x20).filter { it <= 0xFF }
            Block(base, pids, pids.filter { it in supported && it % 0x20 != 0 })
        }
    }

    /** "010C" → 0x0C; null for anything else. */
    fun parse(request: String): Int? =
        request.trim().takeIf { it.length == 4 && it.startsWith("01") }?.substring(2)?.toIntOrNull(16)

    fun hex(pid: Int): String = String.format(Locale.ROOT, "%02X", pid)
}
