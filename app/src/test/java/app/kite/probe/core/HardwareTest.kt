package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareTest {

    private val cpuinfo = """
        processor	: 0
        BogoMIPS	: 52.00
        Features	: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp
        CPU implementer	: 0x41
        CPU architecture: 8
        CPU variant	: 0x2
        CPU part	: 0xd05
        CPU revision	: 0

        processor	: 1
        CPU implementer	: 0x41
        CPU part	: 0xd05

        processor	: 2
        CPU implementer	: 0x41
        CPU part	: 0xd0b

        processor	: 3
        CPU implementer	: 0x51
        CPU part	: 0x805

        Hardware	: Unisoc T606
    """.trimIndent()

    @Test
    fun coreTypes() {
        val per = CpuCores.perCore(cpuinfo)
        assertEquals(listOf("Cortex-A55", "Cortex-A55", "Cortex-A76", "implementer 0x51 part 0x805"), per)
        assertEquals(listOf("2x Cortex-A55", "1x Cortex-A76", "1x implementer 0x51 part 0x805"), CpuCores.summary(per))
    }

    @Test
    fun unknownArmPartKeepsId() {
        assertEquals(listOf("Arm part 0xfff"), CpuCores.perCore("processor : 0\nCPU implementer : 0x41\nCPU part : 0xfff\n"))
    }

    @Test
    fun cpuFeatures() {
        val f = CpuCores.features(cpuinfo)
        assertTrue(f.containsAll(listOf("fp", "asimd", "asimddp")))
        assertEquals(emptyList<String>(), CpuCores.features("processor : 0\n"))
    }

    @Test
    fun sensorNames() {
        assertEquals("accelerometer", SensorNames.shortType("android.sensor.accelerometer", 1))
        assertEquals("com.vendor.sensor.light", SensorNames.shortType("com.vendor.sensor.light", 65536))
        assertEquals("type 99", SensorNames.shortType(null, 99))
        assertEquals("on_change", SensorNames.reportingMode(1))
        assertEquals("unknown (7)", SensorNames.reportingMode(7))
    }

    @Test
    fun inputSources() {
        assertEquals(listOf("touchscreen"), InputNames.sources(0x00001002))
        assertEquals(listOf("keyboard", "dpad"), InputNames.sources(0x00000301))
        assertEquals(listOf("keyboard"), InputNames.sources(0x00000101))
        assertEquals(emptyList<String>(), InputNames.sources(0))
        assertEquals("alphabetic", InputNames.keyboardType(2))
    }

    @Test
    fun tilt() {
        assertEquals(0f, MotionMath.pitchDeg(0f, 0f, 9.81f), 0.01f)
        assertEquals(0f, MotionMath.rollDeg(0f, 0f, 9.81f), 0.01f)
        assertEquals(90f, MotionMath.pitchDeg(0f, 9.81f, 0f), 0.01f)
        assertEquals(45f, MotionMath.pitchDeg(0f, 6.94f, 6.94f), 0.01f)
        assertEquals(90f, MotionMath.rollDeg(-9.81f, 0f, 0f), 0.01f)
        assertEquals(-30f, MotionMath.rollDeg(4.905f, 0f, 8.496f), 0.05f)
    }

    @Test
    fun turnRateFollowsGravityWhateverTheMount() {
        // Flat: turning is about z.
        assertEquals(28.65f, MotionMath.turnRateDegPerSec(0f, 0f, 0.5f, 0f, 0f, 9.81f), 0.01f)
        // Upright in portrait: turning is about y.
        assertEquals(28.65f, MotionMath.turnRateDegPerSec(0f, 0.5f, 0f, 0f, 9.81f, 0f), 0.01f)
        // Rotation about an axis at right angles to gravity is tilting, not turning.
        assertEquals(0f, MotionMath.turnRateDegPerSec(0.5f, 0f, 0f, 0f, 0f, 9.81f), 0.01f)
        // No gravity reading: report 0, not NaN.
        assertEquals(0f, MotionMath.turnRateDegPerSec(0f, 0f, 0.5f, 0f, 0f, 0f), 0f)
    }

    @Test
    fun heading() {
        assertEquals(90f, MotionMath.headingDeg((Math.PI / 2).toFloat()), 0.01f)
        assertEquals(270f, MotionMath.headingDeg((-Math.PI / 2).toFloat()), 0.01f)
    }

    @Test
    fun touchDescription() {
        assertEquals("multi-touch, 5 or more points", TouchFeatures.describe(true, true, true, true, true))
        assertEquals("single touch", TouchFeatures.describe(false, false, false, true, true))
        assertEquals("no touch screen", TouchFeatures.describe(false, false, false, false, false))
    }
}
