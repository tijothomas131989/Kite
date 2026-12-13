package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraMathTest {
    @Test
    fun fieldOfView() {
        // 6.17 mm wide sensor, 4.38 mm lens: a typical phone main camera, about 70°.
        assertEquals(70.3, CameraMath.fovDegrees(6.17, 4.38)!!, 0.2)
        // Sensor as wide as twice the focal length: exactly 90°.
        assertEquals(90.0, CameraMath.fovDegrees(4.0, 2.0)!!, 1e-9)
        assertNull(CameraMath.fovDegrees(null, 4.0))
        assertNull(CameraMath.fovDegrees(4.0, 0.0))
    }

    @Test
    fun activeAreaScalesPhysicalSize() {
        val (w, h) = CameraMath.activeSizeMm(6.4, 4.8, 4000, 3000, 3840, 2160)
        assertEquals(6.144, w, 1e-9)
        assertEquals(3.456, h, 1e-9)
        assertEquals(6.4 to 4.8, CameraMath.activeSizeMm(6.4, 4.8, 4000, 3000, null, null))
    }

    @Test
    fun names() {
        assertEquals("external", CameraNames.facing(2))
        assertEquals("FULL", CameraNames.hardwareLevel(1))
        assertEquals("EXTERNAL", CameraNames.hardwareLevel(4))
        assertEquals("JPEG", CameraNames.format(0x100))
        assertEquals("YUV_420_888", CameraNames.format(0x23))
        assertEquals("LOGICAL_MULTI_CAMERA", CameraNames.capability(11))
        assertEquals("video-streaming", CameraMath.usbClass(0x0E, 2))
    }

    @Test
    fun fpsFromFrameDuration() {
        assertEquals(30.0, CameraMath.fpsFromFrameDuration(33_333_333)!!, 0.01)
        assertNull(CameraMath.fpsFromFrameDuration(0))
    }

    @Test
    fun connectionGuess() {
        assertEquals("camera2-external", CameraMath.connectionGuess(listOf("back", "external"), emptyList()))
        assertEquals("usb-uvc", CameraMath.connectionGuess(listOf("back"), listOf(listOf("video-control", "video-streaming"))))
        assertEquals("unknown", CameraMath.connectionGuess(listOf("back", "front"), listOf(listOf("hid"))))
    }

    @Test
    fun hex() {
        assertEquals("00ff10", CameraMath.hex(byteArrayOf(0, -1, 16)))
    }

    @Test
    fun uvcFramesFromDescriptors() {
        fun le16(v: Int) = listOf(v and 0xFF, (v shr 8) and 0xFF)
        fun le32(v: Long) = listOf((v and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), ((v shr 16) and 0xFF).toInt(), ((v shr 24) and 0xFF).toInt())
        // Video streaming interface, MJPEG format, one 1280x720 frame at 30 fps (333333 x 100 ns).
        val itf = listOf(9, 0x04, 1, 0, 0, 0x0E, 0x02, 0, 0)
        val fmt = listOf(11, 0x24, 0x06, 1, 1, 0, 1, 0, 0, 0, 0)
        val frame = listOf(30, 0x24, 0x07, 1, 0) + le16(1280) + le16(720) + le32(1) + le32(2) + le32(3) + le32(333_333) + listOf(1) + le32(333_333)
        // A control interface first: its class-specific descriptors must be ignored.
        val ctl = listOf(9, 0x04, 0, 0, 1, 0x0E, 0x01, 0, 0) + listOf(13, 0x24, 0x07, 1, 0) + le16(640) + le16(480) + List(4) { 0 }
        val raw = (ctl + itf + fmt + frame).map { it.toByte() }.toByteArray()
        val frames = UvcDescriptors.frames(raw)
        assertEquals(1, frames.size)
        assertEquals(UvcDescriptors.Frame("MJPEG", 1280, 720, 1e7 / 333_333), frames[0])
        assertEquals(listOf("MJPEG 1280x720 @30"), UvcDescriptors.describe(frames))
    }

    @Test
    fun uvcStopsOnBadLength() {
        assertEquals(emptyList<UvcDescriptors.Frame>(), UvcDescriptors.frames(byteArrayOf(0, 0, 0, 0)))
    }
}
