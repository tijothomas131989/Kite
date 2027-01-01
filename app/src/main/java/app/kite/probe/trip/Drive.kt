package app.kite.probe.trip

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.GpsDrive
import app.kite.probe.domain.usecase.MovingRule
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ObdManager
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Everything the dashboard shows, refreshed 4 times a second. Null means "not known now". */
data class DashState(
    val speedObd: Double?,
    val speedGps: Double?,
    /** GPS shows a real drive ([GpsDrive]), not one stray reading. */
    val gpsDriving: Boolean = false,
    val rpm: Double?,
    val coolantC: Double?,
    val fuelPct: Double?,
    val voltage: Double?,
    val oilTempC: Double?,
    val intakeC: Double?,
    val ambientC: Double?,
    val loadPct: Double?,
    val throttlePct: Double?,
    val mapKpa: Double?,
    val baroKpa: Double?,
    val checkEngineOn: Boolean?,
    val storedCodes: Int?,
    val litresPerHour: Double?,
    /** Where the fuel flow came from: "fuel rate PID", "air flow (MAF)", "manifold pressure estimate". */
    val fuelFlowSource: String?,
    val instantKmPerL: Double?,
    val tripKm: Double,
    val tripFuelL: Double,
    val tripAvgKmPerL: Double?,
    val tripAvgSpeed: Double?,
    val tripMaxSpeed: Double,
    val tripMovingSec: Double,
    val tripIdleSec: Double,
    val tripEngineSec: Double,
    val litresLeft: Double?,
    val rangeKm: Double?,
    val rangeBasis: String?,
    val odometerKm: Double?,
    val oil: OilService,
    val engineHours: Double,
    val engineRunning: Boolean,
)

/**
 * The car-side "backend" of the dashboard: every 250 ms it reads the latest
 * OBD values and GPS speed, works out fuel flow, economy, range and service,
 * adds up the trip, and keeps the car profile (with Kite's odometer) on disk.
 */
object Drive {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + app.kite.probe.log.LogErrors)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private var started = false
    private lateinit var file: AtomicFile
    private val trip = TripComputer()
    private val gpsDrive = GpsDrive()
    private var wasMoving = false

    var profile by mutableStateOf(CarProfile())
        private set
    var dash by mutableStateOf<DashState?>(null)
        private set

    fun ensureStarted(context: Context) {
        if (started) return
        started = true
        file = AtomicFile(File(context.applicationContext.filesDir, "car_profile.json"))
        profile = load()
        scope.launch { loop() }
    }

    fun updateProfile(p: CarProfile) {
        profile = p
        save()
    }

    @Volatile private var resetRequested = false

    /** Asks the loop to zero the trip on its next tick, so the odometer and engine hours never step backwards. */
    fun resetTrip() {
        resetRequested = true
    }

    /** True when either speed source says the car is moving: editing is locked then. */
    fun isMoving(): Boolean {
        val d = dash ?: return false
        return MovingRule.isMoving(d.speedObd, d.gpsDriving, ObdManager.isDemo)
    }

    private suspend fun loop() {
        var lastSaveNs = SystemClock.elapsedRealtimeNanos()
        var lastDistance = 0.0
        var lastEngine = 0.0
        while (true) {
            val now = SystemClock.elapsedRealtimeNanos()
            val p = ObdManager.poller
            fun v(pid: Int) = p?.fresh(pid)

            val speedObd = v(0x0D)
            val speedGps = GpsMonitor.freshSpeedKmh()
            val fix = GpsMonitor.fix
            val gpsDriving = gpsDrive.update(now, speedGps, fix?.latitude ?: 0.0, fix?.longitude ?: 0.0, fix?.accuracyM)
            // Said at each change, so a report shows what locked the pages.
            val moving = MovingRule.isMoving(speedObd, gpsDriving, ObdManager.isDemo)
            if (moving != wasMoving) {
                wasMoving = moving
                AppLog.i(
                    "drive",
                    when {
                        !moving -> "Car standing: pages unlocked"
                        gpsDriving -> "Car moving by GPS (${speedGps?.toInt()} km/h, accuracy ${fix?.accuracyM?.toInt()} m): pages locked"
                        else -> "Car moving by its own speed (${speedObd?.toInt()} km/h): pages locked"
                    },
                )
            }
            val rpm = v(0x0C)
            val engineRunning = (rpm ?: 0.0) > 300
            val prof = profile

            // Fuel flow: the car's own fuel-rate PID, else air flow, else an estimate from manifold pressure.
            var source: String? = null
            val lph: Double? = v(0x5E)?.also { source = "fuel rate PID" }
                ?: v(0x10)?.let { maf -> FuelMath.litresPerHourFromMaf(maf, prof.fuelType) }?.also { source = "air flow (MAF)" }
                ?: run {
                    val map = v(0x0B)
                    val iat = v(0x0F)
                    if (rpm != null && map != null && iat != null) {
                        val maf = FuelMath.mafFromMap(map, iat, rpm, prof.displacementLitres, prof.volumetricEfficiency)
                        FuelMath.litresPerHourFromMaf(maf, prof.fuelType)?.also { source = "manifold pressure estimate" }
                    } else {
                        null
                    }
                }
            val flow = if (engineRunning) lph else if (rpm != null) 0.0 else null

            if (resetRequested) {
                resetRequested = false
                trip.reset()
                lastDistance = 0.0
                lastEngine = 0.0
            }
            trip.update(now, speedObd ?: speedGps, flow, engineRunning)

            // Kite's own odometer and engine hours, kept in the profile.
            val dKm = trip.distanceKm - lastDistance
            val dEngine = trip.engineSeconds - lastEngine
            lastDistance = trip.distanceKm
            lastEngine = trip.engineSeconds
            // The red line is learned from OBD (plan 4.5): keep the highest believable RPM of a real car.
            if (rpm != null && rpm in 1000.0..10000.0 && !ObdManager.isDemo && rpm > profile.highestRpmSeen + 50) {
                profile = profile.copy(highestRpmSeen = rpm)
            }
            if (dKm > 0 || dEngine > 0) {
                // Read the profile again here, so an edit saved from the settings screen is not overwritten.
                val current = profile
                profile = current.copy(
                    appDistanceKm = current.appDistanceKm + maxOf(0.0, dKm),
                    engineHours = current.engineHours + maxOf(0.0, dEngine) / 3600,
                )
            }
            if (now - lastSaveNs > 30_000_000_000L) {
                save()
                lastSaveNs = now
            }

            val fuelPct = v(0x2F)
            val avg = trip.averageKmPerLitre()
            val kmPerL = avg ?: prof.typicalKmPerLitre
            val odo = Service.odometerNow(profile, v(0xA6))
            dash = DashState(
                speedObd = speedObd,
                speedGps = speedGps,
                gpsDriving = gpsDriving,
                rpm = rpm,
                coolantC = v(0x05),
                fuelPct = fuelPct,
                voltage = v(0x42) ?: ObdManager.startInfo?.adapterVoltage?.takeIf { p != null },
                oilTempC = v(0x5C),
                intakeC = v(0x0F),
                ambientC = v(0x46),
                loadPct = v(0x04),
                throttlePct = v(0x11),
                mapKpa = v(0x0B),
                baroKpa = v(0x33),
                checkEngineOn = p?.checkEngineOn,
                storedCodes = p?.storedCodeCount ?: ObdManager.startInfo?.faultCodes?.size,
                litresPerHour = flow,
                fuelFlowSource = source,
                instantKmPerL = FuelMath.instantKmPerLitre(speedObd ?: speedGps, flow),
                tripKm = trip.distanceKm,
                tripFuelL = trip.fuelUsedLitres,
                tripAvgKmPerL = avg,
                tripAvgSpeed = trip.averageSpeedKmh(),
                tripMaxSpeed = trip.maxSpeedKmh,
                tripMovingSec = trip.movingSeconds,
                tripIdleSec = trip.idleSeconds,
                tripEngineSec = trip.engineSeconds,
                litresLeft = FuelMath.litresLeft(fuelPct, prof.tankLitres),
                rangeKm = FuelMath.rangeKm(fuelPct, prof.tankLitres, kmPerL),
                rangeBasis = if (avg != null) "this trip's average" else "your typical km/L",
                odometerKm = odo,
                oil = Service.oil(profile, odo, LocalDate.now()),
                engineHours = profile.engineHours,
                engineRunning = engineRunning,
            )
            delay(250)
        }
    }

    private fun load(): CarProfile = try {
        if (file.baseFile.exists()) json.decodeFromString(CarProfile.serializer(), String(file.readFully(), Charsets.UTF_8)) else CarProfile()
    } catch (e: Exception) {
        CarProfile()
    }

    @Synchronized
    private fun save() {
        val out = try {
            file.startWrite()
        } catch (e: Exception) {
            return
        }
        try {
            out.write(json.encodeToString(CarProfile.serializer(), profile).toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }
}
