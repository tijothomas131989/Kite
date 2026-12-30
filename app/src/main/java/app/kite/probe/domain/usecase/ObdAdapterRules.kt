package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.repository.BluetoothAdapters

/** Which names look like OBD-II adapters (ELM327 clones and known brands). */
object ObdNames {
    private val HINTS = listOf("obd", "elm", "vlink", "v-link", "vgate", "v-gate", "icar", "veepeak", "konnwei", "kiwi", "carista", "obdlink")

    fun looksLikeObd(name: String?): Boolean {
        val n = name?.lowercase() ?: return false
        return HINTS.any { it in n }
    }
}

/**
 * The helper's device list (plan step 2.3): one row per address (a dual-mode
 * adapter seen by both scans becomes one DUAL row), OBD-looking names first,
 * then paired ones, then the strongest signal.
 */
class RankAdapters {
    operator fun invoke(found: List<FoundDevice>): List<FoundDevice> =
        found.groupBy { it.address.uppercase() }.values.map { same ->
            val kinds = same.map { it.kind }.toSet()
            val kind = when {
                BtKind.DUAL in kinds || (BtKind.CLASSIC in kinds && BtKind.BLE in kinds) -> BtKind.DUAL
                BtKind.CLASSIC in kinds -> BtKind.CLASSIC
                BtKind.BLE in kinds -> BtKind.BLE
                else -> BtKind.UNKNOWN
            }
            FoundDevice(
                name = same.firstNotNullOfOrNull { it.name?.takeIf { n -> n.isNotBlank() } },
                address = same.first().address,
                kind = kind,
                rssi = same.mapNotNull { it.rssi }.maxOrNull(),
                bonded = same.any { it.bonded },
            )
        }.sortedWith(
            compareByDescending<FoundDevice> { ObdNames.looksLikeObd(it.name) }
                .thenByDescending { it.bonded }
                .thenByDescending { it.rssi ?: -999 }
                .thenBy { it.name ?: "\uFFFF" },
        )
}

/**
 * Pairing with the usual adapter PINs, one after the other (plan step 2.4).
 * Most ELM327 adapters use 1234, some 0000, a few 6789 or 1111.
 */
class PairWithAutoPin(private val bt: BluetoothAdapters) {
    data class Result(val paired: Boolean, val pin: String?, val tries: List<String>, val advice: String)

    suspend operator fun invoke(address: String, onTry: (pin: String, n: Int) -> Unit = { _, _ -> }): Result {
        val tries = ArrayList<String>()
        for ((i, pin) in PINS.withIndex()) {
            onTry(pin, i + 1)
            when (val o = bt.pair(address, pin)) {
                PairOutcome.Paired -> return Result(true, pin, tries + "$pin: paired", "Paired with PIN $pin.")
                PairOutcome.AlreadyPaired -> return Result(true, null, tries + "already paired", "Already paired.")
                PairOutcome.TimedOut -> {
                    tries += "$pin: no answer"
                    return Result(false, null, tries, "The adapter did not answer. Is it plugged in and the ignition on? If Android shows a PIN box, type 1234.")
                }
                is PairOutcome.Failed -> tries += "$pin: ${o.why}"
            }
        }
        return Result(false, null, tries, "None of the usual PINs worked. Type the PIN from the adapter's box or manual (often 1234) when Android asks.")
    }

    companion object {
        val PINS = listOf("1234", "0000", "6789", "1111")
    }
}
