package app.kite.probe.data

import app.kite.probe.data.map.LandCoverReader
import app.kite.probe.domain.model.LandCover
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The same layout tools/map/build_imagery.py writes (its self-test checks the Python side). */
class LandCoverReaderTest {
    private fun klc(w: Int, h: Int, box: DoubleArray, cells: ByteArray, magic: String = "KLC1"): ByteArray {
        val raw = ByteArrayOutputStream()
        DataOutputStream(raw).apply {
            write(magic.toByteArray())
            writeShort(w); writeShort(h)
            box.forEach { writeDouble(it) }
            write(cells)
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw.toByteArray()) }
        return out.toByteArray()
    }

    private val box = doubleArrayOf(9.5, 76.5, 9.6, 76.6)

    @Test fun readsClassesNorthWestFirst() {
        // 2 × 2: trees, built-up on the north row; water, crops on the south row.
        val lc = LandCoverReader.read(klc(2, 2, box, byteArrayOf(10, 50, 80, 40)).inputStream())
        assertEquals(LandCover.TREES, lc.classAt(9.59, 76.51))
        assertEquals(LandCover.BUILT_UP, lc.classAt(9.59, 76.59))
        assertEquals(LandCover.WATER, lc.classAt(9.51, 76.51))
        assertEquals(LandCover.CROPS, lc.classAt(9.51, 76.59))
        assertEquals(LandCover.NONE, lc.classAt(9.7, 76.55))
        assertEquals("fields and crops", LandCover.name(lc.classAt(9.51, 76.59)))
    }

    @Test fun classesAboveOneTwentySevenStayPositive() {
        val lc = LandCoverReader.read(klc(1, 1, box, byteArrayOf(200.toByte())).inputStream())
        assertEquals(200, lc.classAt(9.55, 76.55))
    }

    @Test fun everySecondCellForTheMapPage() {
        // 3 × 3, classes 1 to 9 row by row: the corners are what is kept.
        val lc = LandCoverReader.read(klc(3, 3, box, ByteArray(9) { (it + 1).toByte() }).inputStream(), step = 2)
        assertEquals(2, lc.width)
        assertEquals(2, lc.height)
        assertEquals(listOf(1, 3, 7, 9), lc.classes.map { it.toInt() })
    }

    @Test fun refusesBadFiles() {
        assertThrows(IOException::class.java) { LandCoverReader.read(klc(2, 2, box, ByteArray(4), magic = "KMAP").inputStream()) }
        assertThrows(IOException::class.java) { LandCoverReader.read(klc(2, 2, box, ByteArray(3)).inputStream()) }
        assertThrows(IOException::class.java) { LandCoverReader.read(klc(2, 2, doubleArrayOf(9.6, 76.5, 9.5, 76.6), ByteArray(4)).inputStream()) }
        assertThrows(IOException::class.java) { LandCoverReader.read(byteArrayOf(1, 2, 3).inputStream()) }
    }
}
