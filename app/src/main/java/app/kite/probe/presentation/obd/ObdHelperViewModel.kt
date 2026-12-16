package app.kite.probe.presentation.obd

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.repository.BluetoothAdapters
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.domain.usecase.ObdNames
import app.kite.probe.domain.usecase.PairWithAutoPin
import app.kite.probe.domain.usecase.RankAdapters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The OBD connection helper (plan Phase 2): Bluetooth on → find → pair → connect.
 * State in, events out; Android stays behind [BluetoothAdapters] and [ObdLink].
 */
class ObdHelperViewModel(
    private val bt: BluetoothAdapters,
    private val link: ObdLink,
) : ViewModel() {
    enum class Step { BLUETOOTH, FIND, PAIR, CONNECT }

    data class State(
        val step: Step = Step.BLUETOOTH,
        val bt: BtStatus = BtStatus.NO_BLUETOOTH,
        val scanning: Boolean = false,
        /** Devices whose name looks like an OBD adapter, best first. */
        val adapters: List<FoundDevice> = emptyList(),
        /** Everything else that was found (phones, speakers, unnamed). */
        val others: List<FoundDevice> = emptyList(),
        val chosen: FoundDevice? = null,
        val pairing: Boolean = false,
        val pairLines: List<String> = emptyList(),
        val message: String? = null,
        val link: LinkStatus = LinkStatus(LinkState.OFF, ""),
    )

    private val rank = RankAdapters()
    private val autoPin = PairWithAutoPin(bt)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    init {
        refresh()
        viewModelScope.launch { bt.found.collect { list -> setDevices(list) } }
        viewModelScope.launch { bt.scanning.collect { s -> _state.update { it.copy(scanning = s) } } }
        viewModelScope.launch { link.status.collect { l -> _state.update { it.copy(link = l) } } }
    }

    private fun setDevices(list: List<FoundDevice>) {
        val ranked = rank(list)
        _state.update { s ->
            // Keep the chosen device up to date (it may have been paired meanwhile).
            val chosen = s.chosen?.let { c -> ranked.firstOrNull { it.address.equals(c.address, true) }?.let { n -> n.copy(bonded = n.bonded || c.bonded) } ?: c }
            s.copy(adapters = ranked.filter { ObdNames.looksLikeObd(it.name) }, others = ranked.filterNot { ObdNames.looksLikeObd(it.name) }, chosen = chosen).withStep()
        }
    }

    private fun State.withStep(): State = copy(
        step = when {
            bt != BtStatus.READY -> Step.BLUETOOTH
            chosen == null -> Step.FIND
            !chosen.bonded && chosen.kind != BtKind.BLE -> Step.PAIR
            else -> Step.CONNECT
        },
    )

    /** Reads Bluetooth again (after a permission, turning it on, or Location). Starts a scan when it becomes ready. */
    fun refresh() {
        val status = bt.status()
        val wasReady = _state.value.bt == BtStatus.READY
        _state.update { it.copy(bt = status).withStep() }
        if (status == BtStatus.READY && !wasReady && _state.value.chosen == null) scan()
    }

    fun scan() {
        val problem = bt.startScan()
        _state.update { it.copy(message = problem).withStep() }
    }

    fun choose(device: FoundDevice) {
        bt.stopScan()
        _state.update { it.copy(chosen = device, pairLines = emptyList(), message = null).withStep() }
    }

    fun chooseAgain() {
        _state.update { it.copy(chosen = null, pairLines = emptyList(), message = null).withStep() }
        scan()
    }

    fun pair() {
        val d = _state.value.chosen ?: return
        if (_state.value.pairing) return
        _state.update { it.copy(pairing = true, pairLines = emptyList(), message = null) }
        viewModelScope.launch {
            val r = autoPin(d.address) { pin, n ->
                _state.update { it.copy(pairLines = it.pairLines + "Trying PIN $pin ($n of ${PairWithAutoPin.PINS.size})…") }
            }
            _state.update { s ->
                s.copy(
                    pairing = false,
                    pairLines = s.pairLines + r.tries,
                    message = r.advice,
                    chosen = if (r.paired) s.chosen?.copy(bonded = true) else s.chosen,
                ).withStep()
            }
        }
    }

    fun connect() {
        val d = _state.value.chosen ?: return
        if (d.kind == BtKind.BLE) {
            _state.update { it.copy(message = "This adapter uses Bluetooth Low Energy only. Kite reads it from the next version. For now, use an adapter with Bluetooth Classic, or its other name (for example \"Android-Vlink\" instead of \"IOS-Vlink\").") }
            return
        }
        link.connectClassic(d.name ?: d.address, d.address)
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        bt.stopScan()
    }
}
