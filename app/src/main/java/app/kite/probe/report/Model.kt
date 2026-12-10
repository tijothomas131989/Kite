package app.kite.probe.report

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The report.json data model. Source of truth: docs/PROBE-REPORT-SCHEMA.md.
// Field names are stable: add fields, never rename. Unknown values are null.
// Pure Kotlin, no Android imports.

@Serializable
enum class Status {
    @SerialName("ok") OK,
    @SerialName("partial") PARTIAL,
    @SerialName("failed") FAILED,
    @SerialName("not_run") NOT_RUN,
}

@Serializable
data class AndroidVersion(
    val release: String?,
    val sdk: Int?,
    val securityPatch: String?,
)

@Serializable
data class Cpu(
    val cores: Int?,
    /** Distinct maximum clock speeds of the core clusters, lowest first. */
    val maxFreqMhz: List<Int>,
    /** Core types from /proc/cpuinfo, for example ["4x Cortex-A55", "2x Cortex-A76"]. */
    val coreTypes: List<String> = emptyList(),
    /** CPU feature flags from /proc/cpuinfo, for example "asimd", "fp16", "dotprod". */
    val features: List<String> = emptyList(),
)

@Serializable
data class OsInfo(
    val fingerprint: String?,
    val buildId: String?,
    val incremental: String?,
    val buildType: String?,
    val kernel: String?,
    val device: String?,
    val product: String?,
    val hardware: String?,
    val bootloader: String?,
    /** Android media performance class (11, 12, 13...), 0 or null if the device declares none. */
    val mediaPerformanceClass: Int?,
)

@Serializable
data class Storage(
    val totalMb: Long?,
    val freeMb: Long?,
)

@Serializable
data class DisplayInfo(
    val widthPx: Int?,
    val heightPx: Int?,
    val densityDpi: Int?,
    val refreshRates: List<Float>,
)

@Serializable
data class Battery(
    /** False on units with no battery, such as many car head units. */
    val present: Boolean?,
    val percent: Int?,
    val charging: Boolean?,
)

@Serializable
data class DeviceSection(
    val status: Status,
    val notes: String,
    val manufacturer: String?,
    val model: String?,
    val soc: String?,
    val board: String?,
    val abis: List<String>,
    val android: AndroidVersion,
    val cpu: Cpu,
    val abis64: List<String> = emptyList(),
    val abis32: List<String> = emptyList(),
    val os: OsInfo? = null,
    val lowRamDevice: Boolean? = null,
    /** Every system feature the device declares, for example "android.hardware.usb.host". */
    val features: List<String> = emptyList(),
    val ramTotalMb: Long?,
    val ramAvailableMb: Long?,
    val memoryClassMb: Int?,
    val storage: Storage,
    val display: DisplayInfo,
    val battery: Battery,
    val usbHost: Boolean?,
    /** none, light, moderate, severe, critical, emergency, shutdown. Null below Android 10. */
    val thermalStatus: String?,
)

@Serializable
data class Gles(
    /** GL_VERSION string from a real context, for example "OpenGL ES 3.2 v1.r26p0". */
    val version: String?,
    val renderer: String?,
    val vendor: String?,
    /** Highest version the system declares (reqGlEsVersion), for example "3.2". */
    val maxSupported: String?,
)

@Serializable
data class Vulkan(
    /** For example "1.1.0". Null when the device reports no Vulkan. */
    val version: String?,
    /** Every vulkan system feature as "name=version". */
    val features: List<String>,
)

@Serializable
data class Codec(
    val name: String,
    val mime: String,
    val encoder: Boolean,
    val hardware: Boolean?,
    val maxWidth: Int?,
    val maxHeight: Int?,
    val maxFps: Int?,
    /** What the codec says it supports (getMaxSupportedInstances). */
    val maxInstances: Int?,
    /** Highest frame rate the codec claims at 1920x1080, null if 1080p is not supported. */
    val maxFps1080p: Int? = null,
    /** Measured: instances opened at once before one failed. Null until the test runs. */
    val instancesOpened: Int? = null,
    val instancesTestSize: String? = null,
    val instancesStopReason: String? = null,
)

@Serializable
data class GraphicsSection(
    val status: Status,
    val notes: String,
    val gles: Gles,
    val vulkan: Vulkan,
    val codecs: List<Codec>,
)

@Serializable
data class SensorInfo(
    /** Short type, for example "accelerometer", "gyroscope", "gravity". */
    val type: String,
    val typeId: Int,
    val name: String,
    val vendor: String,
    val version: Int,
    val range: Float,
    val resolution: Float,
    val powerMa: Float,
    /** 0 means the sensor reports only on change. */
    val minDelayUs: Int,
    val maxDelayUs: Int?,
    /** continuous, on_change, one_shot, special */
    val reportingMode: String?,
    val wakeUp: Boolean?,
    val fifoMaxEvents: Int?,
    /** Measured at the fastest rate. Null until measured. */
    val achievedHz: Float? = null,
    val file: String? = null,
)

@Serializable
data class SensorsSection(
    val status: Status,
    val notes: String,
    val list: List<SensorInfo>,
    /** Seconds the rate measurement ran, null if not run. */
    val rateTestSec: Int? = null,
)

@Serializable
data class InputDeviceInfo(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    /** For example ["touchscreen"], ["keyboard", "dpad"]. */
    val sources: List<String>,
    /** none, non_alphabetic, alphabetic */
    val keyboardType: String,
    val external: Boolean?,
    val virtual: Boolean,
)

@Serializable
data class InputsSection(
    val status: Status,
    val notes: String,
    /** From system features, for example "multi-touch, 5 or more points". */
    val touchscreen: String?,
    val devices: List<InputDeviceInfo>,
    /** Measured in the live touch test. Null until someone touches the test area. */
    val maxTouchPointsSeen: Int? = null,
    /** Distinct buttons pressed during the live test, for example "KEYCODE_VOLUME_UP (gpio-keys)". */
    val keysPressed: List<String> = emptyList(),
)

/** What the app showed when "Take reading" was tapped. */
@Serializable
data class CrossCheckApp(
    val speedObd: Double?,
    val speedGps: Double?,
    val rpm: Double?,
    val coolantC: Double?,
    val fuelPercent: Double?,
)

/** What the helper read off the car's own cluster. */
@Serializable
data class CrossCheckCar(
    val speed: Double?,
    val rpm: Double?,
    /** cold, middle, hot, no_gauge */
    val coolantPosition: String?,
    val fuelBars: Int?,
    val fuelBarsTotal: Int? = null,
)

@Serializable
data class CrossCheckEntry(
    val at: String,
    val app: CrossCheckApp,
    val car: CrossCheckCar,
    val photo: String? = null,
    val differenceNotes: String,
)
