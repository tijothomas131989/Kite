package app.kite.probe.domain.repository

import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkStatus
import app.kite.probe.domain.model.ObdLive
import app.kite.probe.domain.model.PairOutcome
import app.kite.probe.domain.model.PairedDevice
import app.kite.probe.domain.model.UsbAdapter
import kotlinx.coroutines.flow.StateFlow

/** Bluetooth for the OBD helper: find adapters and pair them (plan step 2.3, 2.4). */
interface BluetoothAdapters {
    fun status(): BtStatus

    /** Paired devices plus everything seen since the last [startScan], in no order. */
    val found: StateFlow<List<FoundDevice>>
    val scanning: StateFlow<Boolean>

    /** Starts a Classic and a BLE scan together (about 15 s). Returns a problem in plain words, or null. */
    fun startScan(): String?
    fun stopScan()

    /** One pairing try with [pin] (sent by Kite if the adapter asks for a PIN). */
    suspend fun pair(address: String, pin: String): PairOutcome
}

/** The running OBD connection (read-only, Mode 01/03/09 only; rule 3). */
interface ObdLink {
    val status: StateFlow<LinkStatus>
    fun connectClassic(name: String, address: String)
    fun connectBle(name: String, address: String)
    fun connectUsb(label: String, deviceName: String)
}

/** The OBD connection with everything the OBD screen shows (plan 2.1). Still read-only. */
interface ObdRepository : ObdLink {
    val live: StateFlow<ObdLive>
    fun connectDemo()
    fun disconnect()
    fun setMultiPid(on: Boolean)

    /** Paired Bluetooth devices, OBD-looking names first. Empty without permission. */
    fun pairedDevices(): List<PairedDevice>

    /** Why Bluetooth cannot be used now, in plain words, or null. */
    fun bluetoothProblem(): String?
}

/** USB cable adapters (plan 2.10, D65). */
interface UsbAdapters {
    /** USB serial adapters plugged in now. */
    fun list(): List<UsbAdapter>

    /** Asks Android for access to one adapter (Android shows its own question once). */
    fun requestAccess(deviceName: String, onResult: (Boolean) -> Unit)
}
