package app.kite.probe.data.bluetooth

import android.content.Context
import androidx.compose.runtime.snapshotFlow
import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.ObdAdapterInfo
import app.kite.probe.domain.model.ObdLive
import app.kite.probe.domain.model.ObdValue
import app.kite.probe.domain.model.PairedDevice
import app.kite.probe.domain.repository.ObdRepository
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.obd.Pids
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** The existing OBD code behind the domain's ObdRepository (D48: moved step by step; plan 2.1). */
class ObdManagerLink(context: Context) : ObdRepository {
    private val app = context.applicationContext
    private val readable = Pids.ALL.map { it.pid }.toSet()

    override val status: StateFlow<LinkStatus> =
        snapshotFlow { now() }
            .stateIn(MainScope(), SharingStarted.Eagerly, now())

    override val live: StateFlow<ObdLive> =
        snapshotFlow { liveNow() }
            .stateIn(MainScope(), SharingStarted.WhileSubscribed(5_000), liveNow())

    override fun connectClassic(name: String, address: String) = ObdManager.connectBluetooth(app, name, address)
    override fun connectBle(name: String, address: String) = ObdManager.connectBle(app, name, address)
    override fun connectUsb(label: String, deviceName: String) = ObdManager.connectUsb(app, label, deviceName)
    override fun connectDemo() = ObdManager.connectDemo(app)
    override fun disconnect() = ObdManager.disconnect()
    override fun setMultiPid(on: Boolean) = ObdManager.changeMultiPid(on)

    override fun pairedDevices(): List<PairedDevice> =
        ObdManager.pairedDevices(app).map { PairedDevice(it.name, it.address, ObdManager.looksLikeObd(it.name), it.notAdapter, it.bleOnly) }

    override fun bluetoothProblem(): String? = ObdManager.bluetoothState(app)

    private fun now(): LinkStatus {
        val info = ObdManager.startInfo
        return LinkStatus(
            map(ObdManager.state), ObdManager.statusText, ObdManager.source,
            elmVersion = info?.elmVersion, voltage = info?.adapterVoltage?.toString(), protocol = info?.protocol,
            carAnswers = info?.supported?.isNotEmpty(),
            demo = ObdManager.isDemo,
        )
    }

    private fun liveNow(): ObdLive {
        val m = ObdManager
        val i = m.startInfo
        return ObdLive(
            link = now(),
            source = m.source,
            demo = m.isDemo,
            info = i?.let {
                ObdAdapterInfo(it.elmVersion, it.description, it.adapterVoltage, it.protocol, it.protocolNumber, it.supported, it.vin, it.faultCodes, it.notes)
            },
            values = m.rows.map { ObdValue(it.pid, it.label, it.value, it.unit, it.hz, it.rttMs, it.noData) },
            multiPid = m.multiPid,
            multiPidWorks = m.multiPidResult,
            rawTail = m.rawTail,
            readable = readable,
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
