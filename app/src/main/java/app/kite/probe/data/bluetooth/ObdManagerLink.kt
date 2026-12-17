package app.kite.probe.data.bluetooth

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.repository.ObdLink
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** The existing OBD code behind the domain's ObdLink (D48: moved step by step). */
class ObdManagerLink(context: Context) : ObdLink {
    private val app = context.applicationContext

    override val status: StateFlow<LinkStatus> =
        snapshotFlow { now() }
            .stateIn(MainScope(), SharingStarted.Eagerly, now())

    override fun connectClassic(name: String, address: String) = ObdManager.connectBluetooth(app, name, address)
    override fun connectBle(name: String, address: String) = ObdManager.connectBle(app, name, address)
    override fun connectUsb(label: String, deviceName: String) = ObdManager.connectUsb(app, label, deviceName)

    private fun now(): LinkStatus {
        val info = ObdManager.startInfo
        return LinkStatus(
            map(ObdManager.state), ObdManager.statusText, ObdManager.source,
            elmVersion = info?.elmVersion, voltage = info?.adapterVoltage?.toString(), protocol = info?.protocol,
            carAnswers = info?.supported?.isNotEmpty(),
        )
    }

    private fun map(s: ObdState) = when (s) {
        ObdState.OFF -> LinkState.OFF
        ObdState.CONNECTING -> LinkState.CONNECTING
        ObdState.STARTING -> LinkState.STARTING
        ObdState.RUNNING -> LinkState.RUNNING
        ObdState.RETRYING -> LinkState.RETRYING
        ObdState.FAILED -> LinkState.FAILED
    }
}
