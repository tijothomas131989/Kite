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

@Serializable
data class CameraSensorGeom(
    /** Physical sensor size [width, height] in mm. */
    val physicalMm: List<Float>?,
    /** Full pixel array [width, height]. */
    val pixelArray: List<Int>?,
    /** Active array [width, height]: the part that makes pictures. */
    val activeArray: List<Int>? = null,
    /** Degrees the sensor is turned from the device's natural orientation. */
    val orientation: Int? = null,
)

@Serializable
data class CameraPose(
    /** Quaternion [x, y, z, w]. */
    val rotation: List<Float>?,
    /** Metres [x, y, z]. */
    val translation: List<Float>?,
    /** primary_camera, gyroscope, undefined, automotive. */
    val reference: String?,
)

@Serializable
data class CameraLens(
    val focalLengthsMm: List<Float>,
    val apertures: List<Float>,
    /** Dioptres. 0 means fixed focus. Null if not reported. */
    val minFocusDistance: Float?,
    /** Dioptres. */
    val hyperfocalDistance: Float? = null,
    /** Horizontal field of view of the shortest focal length, computed from sensor size. */
    val fovDegrees: Double?,
    val fovVerticalDegrees: Double? = null,
    val fovDiagonalDegrees: Double? = null,
    /** LENS_INTRINSIC_CALIBRATION [fx, fy, cx, cy, s]. Null: not provided. */
    val intrinsic: List<Float>?,
    /** LENS_DISTORTION [k1, k2, k3, p1, p2]. Null: not provided. */
    val distortion: List<Float>?,
    val pose: CameraPose?,
)

@Serializable
data class CameraStream(
    val format: String,
    val width: Int,
    val height: Int,
    /** The camera's auto-exposure target ranges, for example "15-30". */
    val fpsRanges: List<String>,
    /** From the minimum frame duration for this size. */
    val maxFps: Double? = null,
)

@Serializable
data class CameraInfo(
    val id: String,
    val physicalIds: List<String>,
    /** front, back, external. */
    val facing: String,
    val hardwareLevel: String?,
    val sensor: CameraSensorGeom,
    val lens: CameraLens,
    val streams: List<CameraStream>,
    val stillFile: String? = null,
    val clipFile: String? = null,
    val capabilities: List<String> = emptyList(),
    /** True for a physical camera behind a logical multi-camera. */
    val physical: Boolean = false,
    val notes: String = "",
)

@Serializable
data class UsbDeviceInfo(
    val vendorId: Int,
    val productId: Int,
    val name: String,
    /** Interface classes, for example ["video-control", "video-streaming"]. */
    val classes: List<String>,
    /** Raw configuration descriptors as hex. Null until permission is given. */
    val descriptorHex: String?,
    val manufacturer: String? = null,
    val product: String? = null,
    /** From the UVC descriptors, for example "MJPEG 1280x720 @30". */
    val videoFormats: List<String> = emptyList(),
)

@Serializable
data class CamerasSection(
    val status: Status,
    val notes: String,
    /** usb-uvc, camera2-external, single-multiplexed, unknown. */
    val connectionGuess: String,
    /** Camera id sets Android says can stream at the same time. Empty below Android 11. */
    val concurrentCameraSets: List<List<String>>,
    val list: List<CameraInfo>,
    val usbDevices: List<UsbDeviceInfo>,
    /** Whether the device declares android.hardware.camera.external. */
    val externalCameraFeature: Boolean? = null,
    /** Which road reaches the car cameras (D40). Null before this check existed. */
    val access: CameraAccessInfo? = null,
)

/** Every road a normal app has to the car's cameras, and which one works (D40). */
@Serializable
data class CameraAccessInfo(
    /** direct, hidden-ids, usb, screen-capture, try-screen-capture, none. */
    val road: String,
    val advice: String,
    /** Camera ids that answer although Android does not list them. */
    val hiddenIds: List<String>,
    /** /dev/video* nodes and their driver names from /sys/class/video4linux. Kite never opens them. */
    val videoNodes: List<VideoNode>,
    /** Launcher apps that look like the maker's camera or 360 app. */
    val cameraApps: List<CameraAppInfo>,
    /** System properties about cameras, AHD decoders, 360 and reverse gear. No identifiers. */
    val systemProps: Map<String, String>,
    val screenCapture: ScreenCaptureResult? = null,
)

@Serializable
data class VideoNode(val path: String, val name: String?, val exists: Boolean, val readable: Boolean, val writable: Boolean)

@Serializable
data class CameraAppInfo(val packageName: String, val label: String, val version: String?)

/** The screen capture test: Kite records the screen while the maker's camera app shows the cameras. */
@Serializable
data class ScreenCaptureResult(
    val width: Int,
    val height: Int,
    val seconds: Double,
    val frames: Long,
    val fps: Double?,
    /** Average brightness 0..255 of the saved frame. Near 0 means black: a protected layer. */
    val meanLuma: Double?,
    /** The app opened for the test, if Kite opened one. */
    val appOpened: String?,
    val stillFile: String?,
    val problem: String?,
)

@Serializable
data class WriteSpeed(val avg: Double?, val min: Double?)

@Serializable
data class StressCamera(
    val id: String,
    /** For example "1920x1080". Null if the camera never started. */
    val size: String?,
    val targetFps: Int?,
    val frames: Long,
    val failedFrames: Long,
    val avgFps: Double?,
    val bytes: Long,
    /** Why it did not record, or a problem at the end. Null when fine. */
    val problem: String?,
)

@Serializable
data class StressSection(
    val status: Status,
    val notes: String,
    val durationSec: Int,
    val stoppedEarlyReason: String?,
    val camerasRecorded: Int,
    val droppedFrames: Long,
    /** Per camera that recorded, in the order of [cameras]. */
    val avgFps: List<Double>,
    val writeMBps: WriteSpeed,
    /** none, light, moderate, severe, critical, emergency, shutdown. Null below Android 10. */
    val peakThermalStatus: String?,
    /** This app's own memory (PSS) at its highest. */
    val memoryPeakMb: Int?,
    val file: String,
    val plannedSec: Int? = null,
    /** internal or usb */
    val target: String? = null,
    val cameras: List<StressCamera> = emptyList(),
    /** This app's CPU use at its highest, percent of all cores. Camera and encoder work in system processes is not counted. */
    val cpuPeakPercent: Float? = null,
    val batteryTempPeakC: Float? = null,
    val thermalHeadroomPeak: Float? = null,
)

@Serializable
data class LocationSection(
    val status: Status,
    val notes: String,
    val constellations: List<String>,
    val satellitesUsedMax: Int?,
    val accuracyMetersMedian: Double?,
    val rawMeasurements: Boolean?,
    val samples: Int,
    val file: String,
)

@Serializable
data class ObdAdapter(
    val name: String?,
    val voltage: Double?,
    val protocol: String?,
    /** ATI answer, for example "ELM327 v2.3". */
    val elmVersion: String? = null,
    val protocolNumber: String? = null,
    /** Whether several-PIDs-per-request worked. Null if not tried. */
    val multiPidWorks: Boolean? = null,
)

@Serializable
data class ObdPidStat(
    /** For example "010C". */
    val pid: String,
    val name: String,
    val unit: String,
    val supported: Boolean,
    val samples: Int,
    val achievedHz: Double?,
    val roundTripMsMedian: Int?,
    val noDataCount: Int = 0,
)

@Serializable
data class ObdSection(
    val status: Status,
    val notes: String,
    val adapter: ObdAdapter,
    /** Null when left out by the export option, or not read. */
    val vin: String?,
    val supportedPids: List<String>,
    val pids: List<ObdPidStat>,
    val faultCodes: List<String>,
    val file: String,
    val rawFile: String,
    /** True when the values came from the built-in demo car, not a real car. */
    val demo: Boolean = false,
)

@Serializable
data class AppInfo(val version: String, val commit: String?)

@Serializable
data class ReportOptions(
    val reduceLocation: Boolean,
    val omitVin: Boolean,
    val omitMedia: Boolean,
    /** False: only the newest [runsIncluded] app runs go in the zip. */
    val allRuns: Boolean = false,
    val runsIncluded: Int? = null,
)

/** green, amber or red for each of the five questions, with the reason in plain words. */
@Serializable
data class Answers(
    val q1Tablet: String,
    val q2Cameras: String,
    val q3Obd: String,
    val q4GpsSensors: String,
    val q5Stress: String,
    /** One plain sentence per question, same order. */
    val why: List<String> = emptyList(),
)

/** The whole report.json. A section whose check never ran is null. */
@Serializable
data class ProbeReport(
    val schema: Int = 1,
    val createdAt: String,
    val app: AppInfo,
    val options: ReportOptions,
    val device: DeviceSection?,
    val graphics: GraphicsSection?,
    val cameras: CamerasSection?,
    val location: LocationSection?,
    val sensors: SensorsSection?,
    val inputs: InputsSection?,
    val obd: ObdSection?,
    val crossCheck: List<CrossCheckEntry>,
    val stress: StressSection?,
    val answers: Answers,
    /** Recorded crashes, newest first. Each is a file in diagnostics/problems/. */
    val crashes: List<String> = emptyList(),
    /** The other recorded problems: frozen screen, closed by itself, native crash. */
    val unexpectedStops: List<String> = emptyList(),
    /** Car settings as entered (no location, no VIN). */
    val carProfile: String? = null,
    /** What each step of the last "Run all" gave. */
    val testRun: List<String> = emptyList(),
)
