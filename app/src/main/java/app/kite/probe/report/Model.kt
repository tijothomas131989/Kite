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
