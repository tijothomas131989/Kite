package app.kite.probe.data

import app.kite.probe.data.map.KmapReader
import app.kite.probe.data.world.WorldNative
import app.kite.probe.domain.usecase.Ground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * The Rust world core through its real JNI bridge (D58), on the build machine's
 * JVM. Gradle points java.library.path at core/target/release and builds the
 * library first; CI sets KITE_CORE_REQUIRED so a missing library fails there.
 * Same test file and numbers as core/tests/tiny.rs and KmapReaderTest.
 */
class WorldNativeTest {
    companion object {
        private var loaded = false

        @BeforeClass
        @JvmStatic
        fun load() {
            loaded = try {
                System.loadLibrary("kite_core")
                true
            } catch (e: UnsatisfiedLinkError) {
                if (System.getenv("KITE_CORE_REQUIRED") != null) throw e
                false
            }
        }
    }

    private fun tinyBytes(): ByteArray = javaClass.getResourceAsStream("/maps/tiny.kmap")!!.use { it.readBytes() }

    @Test
    fun answersLikeTheKotlinReader() {
        assumeTrue("libkite_core not built here", loaded)
        val bytes = tinyBytes()
        val h = WorldNative.open()
        try {
            assertEquals(1, WorldNative.add(h, byteArrayOf(1, 2, 3))) // not a Kite map file
            assertEquals(0, WorldNative.add(h, bytes))
            assertEquals(1, WorldNative.grounds(h))
            val g = KmapReader.read(bytes.inputStream()).ground!!
            for ((lat, lon) in listOf(9.51 to 76.51, 9.505 to 76.505, 9.514 to 76.516)) {
                assertEquals(Ground.heightM(g, lat, lon)!!.toDouble(), WorldNative.height(h, lat, lon), 1e-3)
            }
            assertTrue(WorldNative.height(h, 0.0, 0.0).isNaN())
            // The test hill (core/tests/tiny.rs): east 0.912 %, south 2.698 %.
            assertEquals(0.912f, WorldNative.grade(h, 9.51, 76.51, 90f, 200f, 200f), 0.02f)
            assertEquals(2.698f, WorldNative.grade(h, 9.51, 76.51, 180f, 200f, 200f), 0.02f)
            assertTrue(WorldNative.grade(h, 9.51, 76.51, Float.NaN, 60f, 40f).isNaN())
            val out = FloatArray(2)
            assertTrue(WorldNative.slope(h, 9.51, 76.51, 200f, out))
            assertEquals(2.848f, out[0], 0.03f)
            assertEquals(341.3f, out[1], 0.5f)
            assertFalse(WorldNative.slope(h, 9.51, 76.51, 200f, FloatArray(1)))
            // Land cover (tiny.klc: trees, built-up / water, crops over the same square).
            val klc = javaClass.getResourceAsStream("/maps/tiny.klc")!!.use { it.readBytes() }
            assertEquals(0, WorldNative.landCover(h, 9.505, 76.515))
            assertEquals(0, WorldNative.addLandCover(h, klc))
            assertEquals(1, WorldNative.addLandCover(h, bytes)) // a map file is not land cover
            assertEquals(40, WorldNative.landCover(h, 9.505, 76.515))
            assertEquals(10, WorldNative.landCover(h, 9.515, 76.505))
        } finally {
            WorldNative.close(h)
        }
        // A closed or missing world answers nothing and does not crash.
        assertTrue(WorldNative.height(0, 9.51, 76.51).isNaN())
        assertEquals(0, WorldNative.grounds(0))
    }

    /** Car motion through the bridge (MAP-PLAN M5): east at 10 m/s with no map. */
    @Test
    fun driveStepsWithoutAMap() {
        assumeTrue("libkite_core not built here", loaded)
        val d = WorldNative.driveOpen()
        try {
            val out = FloatArray(WorldNative.DRIVE_ROW)
            assertTrue(WorldNative.driveStep(d, 0L, 0.0, 9.5, 76.5, 10f, 90f, Float.NaN, out))
            assertTrue(WorldNative.driveStep(d, 0L, 1.0, 9.5, 76.50009, 10f, 90f, Float.NaN, out))
            assertEquals(90f, out[0], 0.01f)
            assertEquals(10f, out[1], 0.01f)
            assertEquals(0f, out[2], 0f)
            assertEquals(0f, out[4], 0f)
            assertEquals(15f, out[8], 0.5f)
            assertFalse("short array", WorldNative.driveStep(d, 0L, 2.0, 9.5, 76.5, 10f, 90f, Float.NaN, FloatArray(3)))
            assertFalse("no tracker", WorldNative.driveStep(0L, 0L, 2.0, 9.5, 76.5, 10f, 90f, Float.NaN, out))
        } finally {
            WorldNative.driveClose(d)
        }
    }
}
