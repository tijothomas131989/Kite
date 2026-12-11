package app.kite.probe.core

import java.util.Locale
import kotlin.math.atan
import kotlin.math.hypot

// Pure camera helpers: names for Camera2 constants, field of view, the
// connection guess and a reader for USB Video Class descriptors. No Android
// imports, so the unit tests can run them.

object CameraNames {
    /** CameraCharacteristics.LENS_FACING_*: 0 front, 1 back, 2 external. */
    fun facing(v: Int?): String = when (v) {
        0 -> "front"
        1 -> "back"
        2 -> "external"
        null -> "unknown"
        else -> "facing $v"
    }

    /** INFO_SUPPORTED_HARDWARE_LEVEL_*. */
    fun hardwareLevel(v: Int?): String? = when (v) {
        null -> null
        0 -> "LIMITED"
        1 -> "FULL"
        2 -> "LEGACY"
        3 -> "LEVEL_3"
        4 -> "EXTERNAL"
        else -> "level $v"
    }

    /** REQUEST_AVAILABLE_CAPABILITIES_*. */
    fun capability(v: Int): String = when (v) {
        0 -> "BACKWARD_COMPATIBLE"
        1 -> "MANUAL_SENSOR"
        2 -> "MANUAL_POST_PROCESSING"
        3 -> "RAW"
        4 -> "PRIVATE_REPROCESSING"
        5 -> "READ_SENSOR_SETTINGS"
        6 -> "BURST_CAPTURE"
        7 -> "YUV_REPROCESSING"
        8 -> "DEPTH_OUTPUT"
        9 -> "CONSTRAINED_HIGH_SPEED_VIDEO"
        10 -> "MOTION_TRACKING"
        11 -> "LOGICAL_MULTI_CAMERA"
        12 -> "MONOCHROME"
        13 -> "SECURE_IMAGE_DATA"
        14 -> "SYSTEM_CAMERA"
        15 -> "OFFLINE_PROCESSING"
        16 -> "ULTRA_HIGH_RESOLUTION_SENSOR"
        17 -> "REMOSAIC_REPROCESSING"
        18 -> "DYNAMIC_RANGE_TEN_BIT"
        19 -> "STREAM_USE_CASE"
        20 -> "COLOR_SPACE_PROFILES"
        else -> "capability $v"
    }

    /** android.graphics.ImageFormat values used by cameras. */
    fun format(v: Int): String = when (v) {
        0x100 -> "JPEG"
        0x23 -> "YUV_420_888"
        0x22 -> "PRIVATE"
        0x11 -> "NV21"
        0x32315659 -> "YV12"
        0x20 -> "RAW_SENSOR"
        0x24 -> "RAW_PRIVATE"
        0x25 -> "RAW10"
        0x26 -> "RAW12"
        0x44363159 -> "DEPTH16"
        0x101 -> "DEPTH_POINT_CLOUD"
        0x1002 -> "DEPTH_JPEG"
        0x1005 -> "JPEG_R"
        0x48454946 -> "HEIC"
        0x36 -> "YCBCR_P010"
        0x27 -> "YUV_422_888"
        0x28 -> "YUV_444_888"
        0x29 -> "FLEX_RGB_888"
        0x2A -> "FLEX_RGBA_8888"
        0x1 -> "RGBA_8888"
        else -> "format 0x" + Integer.toHexString(v)
    }
}

object CameraMath {
    /**
     * Field of view in degrees across [sensorMm] (one side of the sensor's
     * active area) for a lens of [focalMm]. Null if either is missing or zero.
     */
    fun fovDegrees(sensorMm: Double?, focalMm: Double?): Double? {
        if (sensorMm == null || focalMm == null || sensorMm <= 0 || focalMm <= 0) return null
        return Math.toDegrees(2 * atan(sensorMm / (2 * focalMm)))
    }

    /**
     * The part of the physical sensor the active array covers: physical size
     * scaled by activeArray / pixelArray. Returns [width, height] in mm.
     */
    fun activeSizeMm(physicalW: Double, physicalH: Double, pixelW: Int, pixelH: Int, activeW: Int?, activeH: Int?): Pair<Double, Double> {
        if (activeW == null || activeH == null || pixelW <= 0 || pixelH <= 0) return physicalW to physicalH
        return physicalW * activeW / pixelW to physicalH * activeH / pixelH
    }

    fun diagonalFovDegrees(w: Double?, h: Double?, focalMm: Double?): Double? =
        if (w == null || h == null) null else fovDegrees(hypot(w, h), focalMm)

    /** Max frames per second from a minimum frame duration in nanoseconds. */
    fun fpsFromFrameDuration(ns: Long): Double? = if (ns <= 0) null else 1e9 / ns

    /**
     * How the car's cameras most likely reach the tablet:
     * camera2-external if Android lists an external camera, usb-uvc if a
     * USB video-class device is attached but Android does not list it as a
     * camera, otherwise unknown. A single multiplexed stream cannot be told
     * apart automatically; the helper's notes decide that.
     */
    fun connectionGuess(facings: List<String>, usbClasses: List<List<String>>): String = when {
        facings.any { it == "external" } -> "camera2-external"
        usbClasses.any { classes -> classes.any { it.startsWith("video") } } -> "usb-uvc"
        else -> "unknown"
    }

    fun hex(bytes: ByteArray, max: Int = 4096): String {
        val sb = StringBuilder(minOf(bytes.size, max) * 2)
        for (i in 0 until minOf(bytes.size, max)) sb.append(String.format(Locale.ROOT, "%02x", bytes[i].toInt() and 0xFF))
        return sb.toString()
    }

    /** USB interface class names for the classes that matter here. */
    fun usbClass(cls: Int, subclass: Int): String = when (cls) {
        0x0E -> when (subclass) {
            1 -> "video-control"
            2 -> "video-streaming"
            else -> "video"
        }
        0x01 -> "audio"
        0x02, 0x0A -> "comms"
        0x03 -> "hid"
        0x06 -> "image"
        0x08 -> "mass-storage"
        0x09 -> "hub"
        0xE0 -> "wireless"
        0xFF -> "vendor-specific"
        else -> "class 0x" + Integer.toHexString(cls)
    }
}

/**
 * Reads the video formats a USB (UVC) camera offers from its raw
 * configuration descriptors: format descriptors (uncompressed, MJPEG,
 * frame-based such as H.264) and their frame descriptors (size and default
 * frame interval).
 */
object UvcDescriptors {
    private const val CS_INTERFACE = 0x24
    private const val VS_FORMAT_UNCOMPRESSED = 0x04
    private const val VS_FRAME_UNCOMPRESSED = 0x05
    private const val VS_FORMAT_MJPEG = 0x06
    private const val VS_FRAME_MJPEG = 0x07
    private const val VS_FORMAT_FRAME_BASED = 0x10
    private const val VS_FRAME_FRAME_BASED = 0x11

    data class Frame(val format: String, val width: Int, val height: Int, val fps: Double?)

    fun frames(raw: ByteArray): List<Frame> {
        val out = ArrayList<Frame>()
        var format = "unknown"
        var inVideoStreaming = false
        var i = 0
        while (i + 2 < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len < 2 || i + len > raw.size) break
            val type = raw[i + 1].toInt() and 0xFF
            if (type == 0x04 && len >= 9) {
                // Interface descriptor: class 0x0E subclass 2 = video streaming.
                inVideoStreaming = (raw[i + 5].toInt() and 0xFF) == 0x0E && (raw[i + 6].toInt() and 0xFF) == 0x02
            } else if (type == CS_INTERFACE && inVideoStreaming && len >= 3) {
                when (raw[i + 2].toInt() and 0xFF) {
                    VS_FORMAT_UNCOMPRESSED -> format = "uncompressed"
                    VS_FORMAT_MJPEG -> format = "MJPEG"
                    VS_FORMAT_FRAME_BASED -> format = "frame-based"
                    VS_FRAME_UNCOMPRESSED, VS_FRAME_MJPEG -> if (len >= 25) {
                        out += Frame(format, u16(raw, i + 5), u16(raw, i + 7), fps(u32(raw, i + 21)))
                    }
                    VS_FRAME_FRAME_BASED -> if (len >= 25) {
                        out += Frame(format, u16(raw, i + 5), u16(raw, i + 7), fps(u32(raw, i + 17)))
                    }
                }
            }
            i += len
        }
        return out
    }

    /** "MJPEG 1280x720 @30" lines, one per frame size. */
    fun describe(frames: List<Frame>): List<String> = frames.map { f ->
        "${f.format} ${f.width}x${f.height}" + (f.fps?.let { String.format(Locale.ROOT, " @%.0f", it) } ?: "")
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    /** Frame interval is in 100 ns units. */
    private fun fps(interval100ns: Long): Double? = if (interval100ns <= 0) null else 1e7 / interval100ns
}
