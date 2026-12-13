package app.kite.probe.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class PackagerTest {
    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                out[e.name] = z.readBytes()
            }
        }
        return out
    }

    @Test
    fun manifestHashesMatchTheZip() {
        val dir = createTempDir()
        val gps = File(dir, "gps.csv").apply {
            writeText("elapsed_ns,wall_iso,lat,lon,accuracy_m\n1,2026-01-01T00:00:00Z,42.441234567,19.262345678,3.5\n")
        }
        val raw = File(dir, "obd_raw.log").apply {
            writeText("elapsed_ns,wall_iso,command,rtt_ms,reply\n1,t,010C,40,410C1AF8\n2,t,0902,90,490201314B49|1KITE000000000001\n3,t,ATI,10,ELM327 v2.3\n")
        }
        val photo = File(dir, "cam0.jpg").apply { writeBytes(ByteArray(70_000) { (it % 251).toByte() }) }
        val vin = "1KITE000000000001"
        val buf = ByteArrayOutputStream()
        val manifest = Packager.pack(
            buf, "Kite-Probe-test", "2026-12-10T10:00:00Z",
            listOf(
                PackEntry.text("report.json", "{}"),
                PackEntry.lines("logs/s1/gps.csv", gps) { Redact.gpsLine(it) },
                PackEntry.lines("logs/s1/obd_raw.log", raw) { Redact.obdRawLine(it, vin) },
                PackEntry.file("media/s1/cam0.jpg", photo),
            ),
        )
        val files = unzip(buf.toByteArray())
        // Every manifest file is in the zip, with the same size and hash.
        assertEquals(4, manifest.files.size)
        for (m in manifest.files) {
            val data = files.getValue("Kite-Probe-test/${m.path}")
            assertEquals(m.bytes, data.size.toLong())
            assertEquals(m.sha256, Packager.sha256(data))
        }
        assertTrue(files.containsKey("Kite-Probe-test/manifest.json"))

        val gpsOut = String(files.getValue("Kite-Probe-test/logs/s1/gps.csv"))
        assertTrue(gpsOut.contains("42.441,19.262,3.5"))
        assertFalse(gpsOut.contains("42.4412"))
        val rawOut = String(files.getValue("Kite-Probe-test/logs/s1/obd_raw.log"))
        assertFalse(rawOut.contains(vin))
        assertFalse(rawOut.contains("49020131"))
        assertTrue(rawOut.contains("0902,90,VIN removed"))
        assertTrue(rawOut.contains("410C1AF8"))
        // The stored originals are untouched.
        assertTrue(gps.readText().contains("42.441234567"))
        assertTrue(raw.readText().contains(vin))
        dir.deleteRecursively()
    }

    @Test
    fun redactionLeavesOtherLinesAlone() {
        assertEquals("elapsed_ns,wall_iso,lat,lon", Redact.gpsLine("elapsed_ns,wall_iso,lat,lon"))
        assertEquals("1,t,-33.857,151.215,,", Redact.gpsLine("1,t,-33.85678,151.21499,,"))
        assertEquals("ATZ line", Redact.obdRawLine("ATZ line", null))
        assertEquals("seen [VIN removed] here", Redact.vinText("seen 1KITE000000000001 here", "1KITE000000000001"))
    }
}
