package app.kite.probe.presentation.obd

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.ObdLive
import app.kite.probe.domain.model.PairedDevice
import app.kite.probe.domain.model.UsbAdapter
import app.kite.probe.domain.repository.ObdRepository
import app.kite.probe.domain.repository.UsbAdapters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** The OBD screen (plan 2.1): live link, adapter info, values and the OBD LAB. Read-only (rule 3). */
class ObdViewModel(
    private val obd: ObdRepository,
    private val usb: UsbAdapters,
) : ViewModel() {
    data class Extra(
        val paired: List<PairedDevice> = emptyList(),
        val bluetoothProblem: String? = null,
        val usbList: List<UsbAdapter> = emptyList(),
        val usbNote: String? = null,
    )

    val live: StateFlow<ObdLive> = obd.live
    private val _extra = MutableStateFlow(Extra())
    val extra: StateFlow<Extra> = _extra

    /** Reads paired devices, Bluetooth and USB plugs again (they change outside the app). */
    fun refresh(bluetoothAllowed: Boolean) {
        val problem = if (bluetoothAllowed) obd.bluetoothProblem() else null
        _extra.update {
            it.copy(
                paired = if (bluetoothAllowed && problem == null) obd.pairedDevices() else emptyList(),
                bluetoothProblem = problem,
                usbList = usb.list(),
            )
        }
    }

    fun connectPaired(d: PairedDevice) = obd.connectClassic(d.name, d.address)

    fun connectUsb(a: UsbAdapter) {
        _extra.update { it.copy(usbNote = null) }
        usb.requestAccess(a.deviceName) { ok ->
            if (ok) obd.connectUsb(a.label, a.deviceName)
            else _extra.update { it.copy(usbNote = "Android did not allow USB access. Tap again and choose Allow.") }
        }
    }

    fun demo() = obd.connectDemo()
    fun disconnect() = obd.disconnect()
    fun setMultiPid(on: Boolean) = obd.setMultiPid(on)
}
