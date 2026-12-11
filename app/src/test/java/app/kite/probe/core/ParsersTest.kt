package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersTest {

    @Test
    fun cpuinfoHardwareLine() {
        val text = "processor\t: 0\nBogoMIPS\t: 26.00\n\nHardware\t: Unisoc ums512\nRevision\t: 0000\n"
        assertEquals("Unisoc ums512", CpuInfo.hardwareLine(text))
        assertNull(CpuInfo.hardwareLine("processor : 0\n"))
        assertNull(CpuInfo.hardwareLine("Hardware\t:  \n"))
    }

    @Test
    fun cpuRanges() {
        assertEquals(8, CpuInfo.countCpus("0-7\n"))
        assertEquals(1, CpuInfo.countCpus("0"))
        assertEquals(6, CpuInfo.countCpus("0-3,6-7"))
        assertNull(CpuInfo.countCpus(""))
        assertNull(CpuInfo.countCpus("a-b"))
        assertNull(CpuInfo.countCpus("7-0"))
    }

    @Test
    fun cpuFrequency() {
        assertEquals(1800, CpuInfo.khzToMhz("1800000\n"))
        assertNull(CpuInfo.khzToMhz("0"))
        assertNull(CpuInfo.khzToMhz("fast"))
    }

    @Test
    fun glesVersion() {
        assertEquals("3.2", Versions.glesFromReq(0x00030002))
        assertEquals("2.0", Versions.glesFromReq(0x00020000))
        assertNull(Versions.glesFromReq(0))
    }

    @Test
    fun vulkanVersion() {
        assertEquals("1.1.0", Versions.vulkan((1 shl 22) or (1 shl 12)))
        assertEquals("1.3.0", Versions.vulkan(4206592))
        assertEquals("1.0.3", Versions.vulkan(4194307))
        assertNull(Versions.vulkan(0))
    }

    @Test
    fun thermalNames() {
        assertEquals("none", Thermal.name(0))
        assertEquals("severe", Thermal.name(3))
        assertEquals("shutdown", Thermal.name(6))
        assertEquals("unknown (9)", Thermal.name(9))
    }

    @Test
    fun battery() {
        assertEquals(50, BatteryMath.percent(50, 100))
        assertEquals(67, BatteryMath.percent(2, 3))
        assertNull(BatteryMath.percent(-1, 100))
        assertNull(BatteryMath.percent(50, 0))
        assertEquals(true, BatteryMath.charging(2))
        assertEquals(true, BatteryMath.charging(5))
        assertEquals(false, BatteryMath.charging(3))
        assertNull(BatteryMath.charging(1))
    }

    @Test
    fun refreshRateRounding() {
        assertEquals(60.0f, RefreshRate.roundRate(60.000004f))
        assertEquals(59.9f, RefreshRate.roundRate(59.94f))
    }

    @Test
    fun codecNames() {
        assertTrue(CodecNames.looksSoftware("OMX.google.h264.encoder"))
        assertTrue(CodecNames.looksSoftware("c2.android.avc.decoder"))
        assertFalse(CodecNames.looksSoftware("OMX.qcom.video.encoder.avc"))
        assertFalse(CodecNames.looksSoftware("c2.mtk.hevc.decoder"))
        assertEquals("HEVC (H.265)", CodecNames.shortMime("video/hevc"))
        assertEquals("VP9", CodecNames.shortMime("video/x-vnd.on2.vp9"))
        assertEquals("video/new", CodecNames.shortMime("video/new"))
        assertTrue(CodecNames.worthInstanceTest("video/avc"))
        assertFalse(CodecNames.worthInstanceTest("video/x-vnd.on2.vp8"))
    }

    @Test
    fun showValues() {
        assertEquals("not available", Show.value(null))
        assertEquals("not available", Show.value(" "))
        assertEquals("yes", Show.value(true))
        assertEquals("none reported", Show.value(emptyList<String>()))
        assertEquals("arm64-v8a, armeabi-v7a", Show.value(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("3712 MB", Show.mb(3712))
        assertEquals("not available", Show.mb(null))
    }
}
