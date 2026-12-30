package app.kite.probe.presentation.obd

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.repository.BluetoothAdapters
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.domain.repository.UsbAdapters
import app.kite.probe.domain.usecase.AdapterWay
import app.kite.probe.domain.usecase.ObdNames
import app.kite.probe.domain.usecase.ObdWizard
import app.kite.probe.domain.usecase.PairWithAutoPin
import app.kite.probe.domain.usecase.RankAdapters
import app.kite.probe.domain.usecase.WizardInput
import app.kite.probe.domain.usecase.WizardStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The OBD connect wizard (plan 2.6): type → allow → Bluetooth → plug in → find → pair →
 * connect → test. A USB cable skips allow, Bluetooth and pair. The step itself comes from
 * [ObdWizard] (pure, unit-tested); Android stays behind [BluetoothAdapters], [UsbAdapters] and [ObdLink].
 */
class ObdHelperViewModel(
    private val bt: BluetoothAdapters,
    private val link: ObdLink,
    private val usb: UsbAdapters,
) : ViewModel() {
    data class State(
        val way: AdapterWay? = null,
        val restart: Boolean = false,
        val bt: BtStatus = BtStatus.NO_BLUETOOTH,
        val pluggedIn: Boolean = false,
        val scanning: Boolean = false,
        /** Devices whose name looks like an OBD adapter, best first. */
        val adapters: List<FoundDevice> = emptyList(),
        /** Everything else that was found (phones, speakers, unnamed). */
        val others: List<FoundDevice> = emptyList(),
        val chosen: FoundDevice? = null,
        val usbList: List<UsbAdapter> = emptyList(),
        val chosenUsb: UsbAdapter? = null,
        val connectAsked: Boolean = false,
        val pairing: Boolean = false,
        val pairLines: List<String> = emptyList(),
        val message: String? = null,
        val link: LinkStatus = LinkStatus(LinkState.OFF, ""),
    ) {
        val input: WizardInput
            get() = WizardInput(way, bt, pluggedIn, chosen, chosenUsb, link.state, connectAsked, link.carAnswers, restart, link.demo)
        val step: WizardStep get() = ObdWizard.step(input)
        /** The "what to do" line when something is wrong on this step. */
        val advice: String? get() = ObdWizard.advice(input)
        val skipped: Set<WizardStep> get() = ObdWizard.skipped(way)
    }

    private val rank = RankAdapters()
    private val autoPin = PairWithAutoPin(bt)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    init {
        _state.update { it.copy(bt = bt.status()) }
        viewModelScope.launch { bt.found.collect { list -> setDevices(list) } }
        viewModelScope.launch { bt.scanning.collect { s -> _state.update { it.copy(scanning = s) } } }
        viewModelScope.launch { link.status.collect { l -> _state.update { it.copy(link = l) } } }
    }

    private fun setDevices(list: List<FoundDevice>) {
        // One adapter can be found by both the classic and the BLE scan: list it once (D72).
        val ranked = rank(list).distinctBy { it.address.uppercase() }
        _state.update { s ->
            // Keep the chosen device up to date (it may have been paired meanwhile).
            val chosen = s.chosen?.let { c -> ranked.firstOrNull { it.address.equals(c.address, true) }?.let { n -> n.copy(bonded = n.bonded || c.bonded) } ?: c }
            s.copy(adapters = ranked.filter { ObdNames.looksLikeObd(it.name) }, others = ranked.filterNot { ObdNames.looksLikeObd(it.name) }, chosen = chosen)
        }
    }

    /** Step 1: Bluetooth or USB cable. */
    fun chooseWay(way: AdapterWay) {
        _state.update { it.copy(way = way, restart = false, message = null) }
        refresh()
        if (way == AdapterWay.USB) refreshUsb()
    }

    /** Back to step 1, for another adapter or the other way. */
    fun startAgain() {
        bt.stopScan()
        _state.update {
            it.copy(way = null, restart = true, pluggedIn = false, chosen = null, chosenUsb = null, connectAsked = false, pairLines = emptyList(), message = null)
        }
    }

    /** Reads Bluetooth again (after a permission, turning it on, or Location). Starts a scan when it becomes ready. */
    fun refresh() {
        val status = bt.status()
        val wasReady = _state.value.bt == BtStatus.READY
        _state.update { it.copy(bt = status) }
        val s = _state.value
        if (status == BtStatus.READY && !wasReady && s.way == AdapterWay.BLUETOOTH && s.pluggedIn && s.chosen == null) scan()
    }

    /** Step 4: the adapter is in the port and the ignition is on. */
    fun plugged() {
        _state.update { it.copy(pluggedIn = true, message = null) }
        val s = _state.value
        when (s.way) {
            AdapterWay.BLUETOOTH -> if (s.bt == BtStatus.READY && s.chosen == null) scan()
            AdapterWay.USB -> refreshUsb()
            null -> Unit
        }
    }

    fun scan() {
        val problem = bt.startScan()
        _state.update { it.copy(message = problem) }
    }

    /** USB adapters plugged in now; a single one is chosen by itself. */
    fun refreshUsb() {
        val list = usb.list()
        _state.update { s ->
            val still = s.chosenUsb?.let { c -> list.firstOrNull { it.deviceName == c.deviceName } }
            s.copy(usbList = list, chosenUsb = still)
        }
    }

    fun choose(device: FoundDevice) {
        bt.stopScan()
        _state.update { it.copy(chosen = device, connectAsked = false, pairLines = emptyList(), message = null) }
    }

    fun chooseUsb(adapter: UsbAdapter) {
        _state.update { it.copy(chosenUsb = adapter, connectAsked = false, message = null) }
    }

    fun chooseAgain() {
        _state.update { it.copy(chosen = null, chosenUsb = null, connectAsked = false, pairLines = emptyList(), message = null) }
        when (_state.value.way) {
            AdapterWay.USB -> refreshUsb()
            else -> scan()
        }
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
                )
            }
        }
    }

    fun connect() {
        val s = _state.value
        if (s.way == AdapterWay.USB) {
            val a = s.chosenUsb ?: return
            _state.update { it.copy(message = null) }
            usb.requestAccess(a.deviceName) { ok ->
                if (ok) {
                    link.connectUsb(a.label, a.deviceName)
                    _state.update { it.copy(connectAsked = true) }
                } else {
                    _state.update { it.copy(message = "Android did not allow USB access. Tap Connect again and choose Allow.") }
                }
            }
            return
        }
        val d = s.chosen ?: return
        // BLE-only adapters need no pairing; dual-mode ones that are paired use Classic (faster, proven).
        if (d.kind == BtKind.BLE || (d.kind == BtKind.DUAL && !d.bonded)) link.connectBle(d.name ?: d.address, d.address)
        else link.connectClassic(d.name ?: d.address, d.address)
        _state.update { it.copy(connectAsked = true, message = null) }
    }

    override fun onCleared() {
        bt.stopScan()
    }
}
