package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAccessTest {
    @Test
    fun cameraAppsAreRecognised() {
        assertTrue(CameraAccess.looksLikeCameraApp("com.syu.avm", "AVM"))
        assertTrue(CameraAccess.looksLikeCameraApp("com.example.unit", "360 Panorama"))
        assertTrue(CameraAccess.looksLikeCameraApp("com.ts.dvr", "DVR"))
        assertTrue(CameraAccess.looksLikeCameraApp("com.android.camera2", "Camera"))
        assertFalse(CameraAccess.looksLikeCameraApp("com.example.music", "Music"))
        assertFalse(CameraAccess.looksLikeCameraApp("com.example.maps", "Navigation"))
    }

    @Test
    fun propsAreFilteredAndPrivateOnesDropped() {
        val lines = listOf(
            "[ro.board.platform]: [mt6771]",
            "[persist.sys.avm.enable]: [1]",
            "[ro.vendor.camera.ahd.type]: [tp2825]",
            "[ro.serialno]: [ABC123]",
            "[persist.camera.serial]: [XYZ]",
            "[ro.boot.camera.mac]: [00:11]",
            "[sys.reverse.state]: [0]",
            "[empty.camera]: []",
            "not a prop line",
        )
        val p = CameraAccess.parseProps(lines)
        assertEquals(setOf("persist.sys.avm.enable", "ro.vendor.camera.ahd.type", "sys.reverse.state"), p.keys)
        assertEquals("tp2825", p["ro.vendor.camera.ahd.type"])
    }

    @Test
    fun propsAreCapped() {
        val lines = (1..200).map { "[vendor.camera.k$it]: [v]" }
        assertEquals(80, CameraAccess.parseProps(lines).size)
    }

    @Test
    fun candidateIdsSkipListed() {
        val ids = CameraAccess.candidateIds(listOf("0", "1"))
        assertFalse("0" in ids)
        assertTrue("2" in ids && "15" in ids && "100" in ids)
        assertEquals(18, ids.size)
    }

    @Test
    fun roadOrder() {
        assertEquals(AccessRoad.DIRECT, CameraAccess.road(2, 0, true, 30.0, 100.0))
        assertEquals(AccessRoad.HIDDEN, CameraAccess.road(0, 1, false, null, null))
        assertEquals(AccessRoad.USB, CameraAccess.road(0, 0, true, null, null))
        assertEquals(AccessRoad.SCREEN, CameraAccess.road(0, 0, false, 24.0, 90.0))
        assertEquals(AccessRoad.TRY_SCREEN, CameraAccess.road(0, 0, false, null, null))
        assertEquals(AccessRoad.TRY_SCREEN, CameraAccess.road(0, 0, false, null, null))
        // Captured, but black (protected layer) or too slow.
        assertEquals(AccessRoad.NONE, CameraAccess.road(0, 0, false, 25.0, 2.0))
        assertEquals(AccessRoad.NONE, CameraAccess.road(0, 0, false, 4.0, 90.0))
    }

    @Test
    fun screenCaptureNeedsSpeedAndPicture() {
        assertTrue(CameraAccess.screenCaptureWorks(15.0, 40.0))
        assertFalse(CameraAccess.screenCaptureWorks(9.9, 40.0))
        assertFalse(CameraAccess.screenCaptureWorks(30.0, 3.0))
        assertFalse(CameraAccess.screenCaptureWorks(null, 40.0))
    }

    @Test
    fun meanLumaOfBlackAndGrey() {
        val w = 32
        val h = 32
        val stride = w * 4 + 16 // padded rows, as ImageReader gives
        val black = ByteArray(stride * h)
        assertEquals(0.0, CameraAccess.meanLuma(black, w, h, stride, step = 4)!!, 0.001)
        val grey = ByteArray(stride * h) { 128.toByte() }
        assertEquals(128.0, CameraAccess.meanLuma(grey, w, h, stride, step = 4)!!, 1.0)
        assertNull(CameraAccess.meanLuma(grey, 0, h, stride))
    }

    @Test
    fun fpsFromFrames() {
        assertEquals(25.0, CameraAccess.fps(375, 15.0)!!, 0.001)
        assertNull(CameraAccess.fps(10, 0.0))
    }
}
