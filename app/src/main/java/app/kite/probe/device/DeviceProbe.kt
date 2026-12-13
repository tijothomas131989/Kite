package app.kite.probe.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.view.Display
import app.kite.probe.core.BatteryMath
import app.kite.probe.core.CpuCores
import app.kite.probe.core.CpuInfo
import app.kite.probe.core.Findings
import app.kite.probe.core.RefreshRate
import app.kite.probe.core.Thermal
import app.kite.probe.report.AndroidVersion
import app.kite.probe.report.Battery
import app.kite.probe.report.Cpu
import app.kite.probe.report.DeviceSection
import app.kite.probe.report.DisplayInfo
import app.kite.probe.report.OsInfo
import app.kite.probe.report.Storage
import java.io.File

/** Reads what the tablet says about itself. Each reading is independent: one failure never stops the rest. */
class DeviceProbe(private val context: Context) {

    fun collect(): DeviceSection {
        val f = Findings()

        val manufacturer = f.read("Manufacturer") { Build.MANUFACTURER.known() }
        val model = f.read("Model") { Build.MODEL.known() }
        val board = f.read("Board") { Build.BOARD.known() }
        val soc = f.read("Chip (SoC)") { soc(f) }
        val abis = f.read("ABIs") { Build.SUPPORTED_ABIS.toList().ifEmpty { null } }.orEmpty()

        val android = AndroidVersion(
            release = f.read("Android version") { Build.VERSION.RELEASE.known() },
            sdk = Build.VERSION.SDK_INT,
            securityPatch = f.read("Security patch") { Build.VERSION.SECURITY_PATCH.known() },
        )

        val cpuinfo = runCatching { File("/proc/cpuinfo").readText() }.getOrNull()
        val cpu = Cpu(
            cores = f.read("CPU cores") {
                CpuInfo.countCpus(File("/sys/devices/system/cpu/possible").readText())
                    ?: Runtime.getRuntime().availableProcessors()
            },
            maxFreqMhz = f.read("CPU clock speeds") { cpuFrequencies().ifEmpty { null } }.orEmpty(),
            coreTypes = f.read("CPU core types") {
                cpuinfo?.let { CpuCores.summary(CpuCores.perCore(it)) }?.ifEmpty { null }
            }.orEmpty(),
            features = f.read("CPU features") { cpuinfo?.let { CpuCores.features(it) }?.ifEmpty { null } }.orEmpty(),
        )

        val os = OsInfo(
            fingerprint = Build.FINGERPRINT.known(),
            buildId = Build.ID.known(),
            incremental = Build.VERSION.INCREMENTAL.known(),
            buildType = Build.TYPE.known(),
            kernel = f.read("Kernel version") { System.getProperty("os.version").known() },
            device = Build.DEVICE.known(),
            product = Build.PRODUCT.known(),
            hardware = Build.HARDWARE.known(),
            bootloader = Build.BOOTLOADER.known(),
            mediaPerformanceClass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.VERSION.MEDIA_PERFORMANCE_CLASS
            } else {
                null
            },
        )
        val features = f.read("System features") {
            context.packageManager.systemAvailableFeatures.mapNotNull { it.name }.sorted()
        }.orEmpty()

        val am = context.getSystemService(ActivityManager::class.java)
        val mem = f.read("RAM") { ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) } }
        val memoryClass = f.read("App memory limit") { am.memoryClass }
        val lowRam = f.read("Low-RAM flag") { am.isLowRamDevice }

        val storage = f.read("Storage") {
            val stat = StatFs(context.filesDir.path)
            Storage(totalMb = stat.totalBytes / MB, freeMb = stat.availableBytes / MB)
        } ?: Storage(null, null)

        val display = f.read("Display") { display() } ?: DisplayInfo(null, null, null, emptyList())
        val battery = f.read("Battery") { battery(f) } ?: Battery(null, null, null)
        val usbHost = f.read("USB host") {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        }

        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            f.read("Thermal status") {
                Thermal.name(context.getSystemService(PowerManager::class.java).currentThermalStatus)
            }
        } else {
            f.skipped("Thermal status", "needs Android 10 or newer")
            null
        }

        return DeviceSection(
            status = f.status,
            notes = f.notes,
            manufacturer = manufacturer,
            model = model,
            soc = soc,
            board = board,
            abis = abis,
            android = android,
            cpu = cpu,
            abis64 = Build.SUPPORTED_64_BIT_ABIS.toList(),
            abis32 = Build.SUPPORTED_32_BIT_ABIS.toList(),
            os = os,
            lowRamDevice = lowRam,
            features = features,
            ramTotalMb = mem?.totalMem?.div(MB),
            ramAvailableMb = mem?.availMem?.div(MB),
            memoryClassMb = memoryClass,
            storage = storage,
            display = display,
            battery = battery,
            usbHost = usbHost,
            thermalStatus = thermal,
        )
    }

    /** Android 12+ names the chip. Older versions: the "Hardware" line of /proc/cpuinfo, then Build.HARDWARE. */
    private fun soc(f: Findings): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val name = listOfNotNull(Build.SOC_MANUFACTURER.known(), Build.SOC_MODEL.known()).joinToString(" ")
            if (name.isNotEmpty()) {
                f.remark("Chip name from Android (SOC_MANUFACTURER, SOC_MODEL)")
                return name
            }
        }
        val fromCpuinfo = runCatching { CpuInfo.hardwareLine(File("/proc/cpuinfo").readText()) }.getOrNull()
        if (fromCpuinfo != null) {
            f.remark("Chip name from the Hardware line of /proc/cpuinfo")
            return fromCpuinfo
        }
        val hardware = Build.HARDWARE.known()
        if (hardware != null) f.remark("Chip name guessed from Build.HARDWARE, may be a board code")
        return hardware
    }

    private fun cpuFrequencies(): List<Int> {
        val dirs = File("/sys/devices/system/cpu").listFiles { file -> CPU_DIR.matches(file.name) }
            ?: return emptyList()
        return dirs.mapNotNull { dir ->
            runCatching { CpuInfo.khzToMhz(File(dir, "cpufreq/cpuinfo_max_freq").readText()) }.getOrNull()
        }.distinct().sorted()
    }

    private fun display(): DisplayInfo {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display.mode
        return DisplayInfo(
            widthPx = mode.physicalWidth,
            heightPx = mode.physicalHeight,
            densityDpi = context.resources.displayMetrics.densityDpi,
            refreshRates = display.supportedModes.map { RefreshRate.roundRate(it.refreshRate) }.distinct().sorted(),
        )
    }

    private fun battery(f: Findings): Battery {
        // A sticky system broadcast: reading it registers no receiver.
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return Battery(null, null, null)
        val present = if (intent.hasExtra(BatteryManager.EXTRA_PRESENT)) {
            intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)
        } else {
            null
        }
        if (present == false) f.remark("No battery: normal for a unit powered by the car")
        return Battery(
            present = present,
            percent = BatteryMath.percent(
                intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            ),
            charging = BatteryMath.charging(intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)),
        )
    }

    private fun String?.known(): String? = this?.trim()?.takeIf { it.isNotEmpty() && it != Build.UNKNOWN }

    private companion object {
        const val MB = 1024L * 1024L
        val CPU_DIR = Regex("cpu[0-9]+")
    }
}
