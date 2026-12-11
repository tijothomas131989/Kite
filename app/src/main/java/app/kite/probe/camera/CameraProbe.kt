package app.kite.probe.camera

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import app.kite.probe.core.CameraAccess
import app.kite.probe.core.CameraMath
import app.kite.probe.core.CameraNames
import app.kite.probe.core.Findings
import app.kite.probe.report.CameraAccessInfo
import app.kite.probe.report.CameraInfo
import app.kite.probe.report.CameraLens
import app.kite.probe.report.CameraPose
import app.kite.probe.report.CameraSensorGeom
import app.kite.probe.report.CameraStream
import app.kite.probe.report.CamerasSection
import app.kite.probe.report.UsbDeviceInfo

/**
 * Lists every camera Android knows (logical, their physical cameras and
 * external ones) with sensor, lens and stream details, plus USB devices.
 * Reads characteristics only: opening cameras is the screen's job.
 * Needs no permission.
 */
class CameraProbe(private val context: Context) {

    fun collect(usb: List<UsbDeviceInfo>): CamerasSection {
        val f = Findings()
        val cm = context.getSystemService(CameraManager::class.java)
        val ids = f.read("Camera list") { cm.cameraIdList.toList() }.orEmpty()
        if (ids.isEmpty()) f.remark("Android lists no cameras. If the car cameras plug in by USB, see the USB devices below.")

        val list = ArrayList<CameraInfo>()
        val seen = HashSet<String>()
        for (id in ids) {
            val info = f.read("Camera $id details") { describe(cm, id, physical = false) } ?: continue
            list += info
            seen += id
            for (pid in info.physicalIds) {
                if (pid in seen) continue
                f.read("Physical camera $pid (inside $id)") { describe(cm, pid, physical = true) }?.let {
                    list += it
                    seen += pid
                }
            }
        }

        // Car head units sometimes answer for cameras they do not list (D40).
        val hidden = ArrayList<String>()
        for (id in CameraAccess.candidateIds(seen)) {
            val info = runCatching { describe(cm, id, physical = false) }.getOrNull() ?: continue
            list += info.copy(notes = ("Not in Android's camera list: found by asking for id $id.\n" + info.notes).trim())
            seen += id
            hidden += id
        }
        if (hidden.isNotEmpty()) f.remark("Cameras ${hidden.joinToString()} answer but Android does not list them.")

        val access = AccessProbe(context)
        val nodes = f.read("Video devices") { access.videoNodes() }.orEmpty()
        val apps = f.read("Camera apps") { access.cameraApps() }.orEmpty()
        val props = f.read("Camera system properties") { access.systemProps() }.orEmpty()
        val listed = list.count { !it.physical && it.id !in hidden }
        val usbVideo = usb.any { d -> d.classes.any { it.startsWith("video") } }
        val road = CameraAccess.road(listed, hidden.size, usbVideo, null, null)
        f.remark("Road to the cameras: ${road.title}.")

        val concurrent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            f.read("Cameras that can run at the same time") { cm.concurrentCameraIds.map { it.sorted() } }.orEmpty()
        } else {
            f.skipped("Cameras that can run at the same time", "Android 11 or newer needed to ask")
            emptyList()
        }

        val externalFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL)
        val guess = CameraMath.connectionGuess(list.map { it.facing }, usb.map { it.classes })
        f.remark("Connection guess: $guess.")
        list.filter { it.lens.intrinsic == null && !it.physical }.takeIf { it.isNotEmpty() }?.let {
            f.remark("No factory lens calibration from camera ${it.joinToString { c -> c.id }}: R3 calibration will measure it.")
        }

        return CamerasSection(
            status = if (list.isEmpty() && usb.none { d -> d.classes.any { it.startsWith("video") } }) app.kite.probe.report.Status.FAILED else f.status,
            notes = f.notes,
            connectionGuess = guess,
            concurrentCameraSets = concurrent,
            list = list,
            usbDevices = usb,
            externalCameraFeature = externalFeature,
            access = CameraAccessInfo(
                road = road.id,
                advice = CameraAccess.advice(road, listed, apps.size),
                hiddenIds = hidden,
                videoNodes = nodes,
                cameraApps = apps,
                systemProps = props,
            ),
        )
    }

    private fun describe(cm: CameraManager, id: String, physical: Boolean): CameraInfo {
        val c = cm.getCameraCharacteristics(id)
        val notes = ArrayList<String>()

        val physicalMm = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()
        val shortest = focal.minOrNull()?.toDouble()

        var fovH: Double? = null
        var fovV: Double? = null
        var fovD: Double? = null
        if (physicalMm != null && pixels != null) {
            val (w, h) = CameraMath.activeSizeMm(
                physicalMm.width.toDouble(), physicalMm.height.toDouble(),
                pixels.width, pixels.height, active?.width(), active?.height(),
            )
            fovH = CameraMath.fovDegrees(w, shortest)
            fovV = CameraMath.fovDegrees(h, shortest)
            fovD = CameraMath.diagonalFovDegrees(w, h, shortest)
        } else {
            notes += "Sensor size not reported, so no field of view."
        }

        val intrinsic = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)?.toList() else null
        val distortion = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> c.get(CameraCharacteristics.LENS_DISTORTION)?.toList()
            else -> null
        }
        val rotation = c.get(CameraCharacteristics.LENS_POSE_ROTATION)?.toList()
        val translation = c.get(CameraCharacteristics.LENS_POSE_TRANSLATION)?.toList()
        val reference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            when (c.get(CameraCharacteristics.LENS_POSE_REFERENCE)) {
                0 -> "primary_camera"
                1 -> "gyroscope"
                2 -> "undefined"
                3 -> "automotive"
                null -> null
                else -> "other"
            }
        } else {
            null
        }
        if (intrinsic == null) notes += "Lens calibration: not provided."
        if (distortion == null) notes += "Lens distortion: not provided."

        val aeRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { "${it.lower}-${it.upper}" }.orEmpty()
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val streams = ArrayList<CameraStream>()
        if (map != null) {
            for (format in map.outputFormats) {
                val sizes = runCatching { map.getOutputSizes(format) }.getOrNull() ?: continue
                for (s in sizes.sortedByDescending { it.width.toLong() * it.height }) {
                    val minNs = runCatching { map.getOutputMinFrameDuration(format, s) }.getOrDefault(0L)
                    streams += CameraStream(CameraNames.format(format), s.width, s.height, aeRanges, CameraMath.fpsFromFrameDuration(minNs))
                }
            }
        } else {
            notes += "No stream list (this camera may only be usable through its logical camera)."
        }

        val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) c.physicalCameraIds.toList().sorted() else emptyList()

        return CameraInfo(
            id = id,
            physicalIds = physicalIds,
            facing = CameraNames.facing(c.get(CameraCharacteristics.LENS_FACING)),
            hardwareLevel = CameraNames.hardwareLevel(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)),
            sensor = CameraSensorGeom(
                physicalMm = physicalMm?.let { listOf(it.width, it.height) },
                pixelArray = pixels?.let { listOf(it.width, it.height) },
                activeArray = active?.let { listOf(it.width(), it.height()) },
                orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION),
            ),
            lens = CameraLens(
                focalLengthsMm = focal,
                apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty(),
                minFocusDistance = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
                hyperfocalDistance = c.get(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE),
                fovDegrees = fovH,
                fovVerticalDegrees = fovV,
                fovDiagonalDegrees = fovD,
                intrinsic = intrinsic,
                distortion = distortion,
                pose = if (rotation == null && translation == null) null else CameraPose(rotation, translation, reference),
            ),
            streams = streams,
            capabilities = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.map { CameraNames.capability(it) }.orEmpty(),
            physical = physical,
            notes = notes.joinToString("\n"),
        )
    }
}
