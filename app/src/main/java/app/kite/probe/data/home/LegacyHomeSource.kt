package app.kite.probe.data.home

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.snapshotFlow
import app.kite.probe.core.CarPapers
import app.kite.probe.core.Urgency
import app.kite.probe.domain.model.CarNow
import app.kite.probe.domain.model.Heading
import app.kite.probe.domain.model.HomeInputs
import app.kite.probe.domain.model.ObdLinkState
import app.kite.probe.domain.model.ServiceDue
import app.kite.probe.domain.repository.HomeSource
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.trip.DashState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.PapersStore
import app.kite.probe.trip.ServiceState
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow

/**
 * Home's readings from the older OBD, GPS and trip code (D48: moved step by step).
 * Car values follow Compose state; the clock, Bluetooth and the device
 * temperature are read every 5 seconds.
 */
class LegacyHomeSource(context: Context) : HomeSource {
    private val app = context.applicationContext
    private val bluetooth = app.getSystemService(BluetoothManager::class.java)?.adapter

    private data class Slow(val now: LocalDateTime, val bluetoothOn: Boolean?, val tempC: Double?)

    private val slow: Flow<Slow> = flow {
        while (true) {
            emit(Slow(LocalDateTime.now(), bluetoothOn(), deviceTempC()))
            delay(5_000)
        }
    }

    private val live = snapshotFlow { Live.read() }

    override val inputs: Flow<HomeInputs> = combine(live, slow) { l, s ->
        HomeInputs(
            now = s.now, car = l.car, obd = l.obd, demo = l.demo,
            gpsOn = l.gpsOn, gpsFix = l.gpsFix, satellites = l.sats,
            bluetoothOn = s.bluetoothOn, deviceTempC = s.tempC,
            papersOverdue = l.overdue, papersSoon = l.soon, papersSet = l.set,
            redlineRpm = l.redline, moving = l.moving, heading = l.heading,
        )
    }.conflate()

    private fun bluetoothOn(): Boolean? = runCatching { bluetooth?.isEnabled }.getOrNull()

    /** Battery temperature in tenths of a degree; a head unit without a battery reports nothing. */
    private fun deviceTempC(): Double? = runCatching {
        val i: Intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        if (!i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)) return null
        val tenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        if (tenths == Int.MIN_VALUE || tenths <= 0) null else tenths / 10.0
    }.getOrNull()

    private data class Live(
        val car: CarNow?, val obd: ObdLinkState, val demo: Boolean,
        val gpsOn: Boolean, val gpsFix: Boolean, val sats: Int?,
        val overdue: Int, val soon: Int, val set: Int, val redline: Int, val moving: Boolean,
        val heading: Heading?,
    ) {
        companion object {
            fun read(): Live {
                val papers = CarPapers.overview(PapersStore.dates, LocalDate.now())
                return Live(
                    car = Drive.dash?.let(::car),
                    obd = when (ObdManager.state) {
                        ObdState.OFF -> ObdLinkState.OFF
                        ObdState.CONNECTING, ObdState.STARTING -> ObdLinkState.CONNECTING
                        ObdState.RUNNING -> ObdLinkState.LIVE
                        ObdState.RETRYING -> ObdLinkState.RETRYING
                        ObdState.FAILED -> ObdLinkState.STOPPED
                    },
                    demo = ObdManager.isDemo,
                    gpsOn = GpsMonitor.running,
                    gpsFix = GpsMonitor.fix != null,
                    sats = GpsMonitor.satellitesUsed,
                    overdue = papers.count { it.urgency == Urgency.OVERDUE },
                    soon = papers.count { it.urgency == Urgency.SOON },
                    set = papers.count { it.due != null },
                    redline = Drive.profile.redlineRpm,
                    moving = Drive.isMoving(),
                    heading = HeadingMonitor.shown(ObdManager.isDemo),
                )
            }

            private fun car(d: DashState) = CarNow(
                speedObd = d.speedObd, speedGps = d.speedGps, rpm = d.rpm,
                coolantC = d.coolantC, fuelPct = d.fuelPct, voltage = d.voltage,
                engineRunning = d.engineRunning, checkEngineOn = d.checkEngineOn, storedCodes = d.storedCodes,
                tripKm = d.tripKm, rangeKm = d.rangeKm, odometerKm = d.odometerKm,
                oil = when (d.oil.state) {
                    ServiceState.UNKNOWN -> ServiceDue.UNKNOWN
                    ServiceState.OK -> ServiceDue.OK
                    ServiceState.SOON -> ServiceDue.SOON
                    ServiceState.OVERDUE -> ServiceDue.OVERDUE
                },
            )
        }
    }
}
