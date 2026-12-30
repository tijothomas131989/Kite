package app.kite.probe.data

import app.kite.probe.data.backup.BackupCodec
import app.kite.probe.data.backup.BackupContent
import app.kite.probe.data.backup.PrefValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCodecTest {
    private val codec = BackupCodec(setOf("papers", "ui"), setOf("expenses.json", "car_profile.json"))

    private val content = BackupContent(
        "2026-12-17T15:00:00Z", "Kite 1.0.0",
        mapOf(
            "papers" to mapOf("PUC" to PrefValue.Str("2027-01-10"), "INSURANCE" to PrefValue.Str("2027-06-01")),
            "ui" to mapOf(
                "welcomed_v1" to PrefValue.Bool(true), "count" to PrefValue.IntV(3), "big" to PrefValue.LongV(1L shl 40),
                "scale" to PrefValue.FloatV(1.25f), "set" to PrefValue.StrSet(setOf("b", "a")),
            ),
        ),
        mapOf("expenses.json" to "[{\"amount\":500}]".toByteArray(), "car_profile.json" to "{\"name\":\"Swift\"}".toByteArray()),
    )

    private fun same(a: BackupContent, b: BackupContent) {
        assertEquals(a.created, b.created)
        assertEquals(a.app, b.app)
        assertEquals(a.prefs, b.prefs)
        assertEquals(a.files.keys, b.files.keys)
        a.files.forEach { (k, v) -> assertArrayEquals(v, b.files[k]) }
    }

    @Test fun plainBackupIsAZipAndComesBack() {
        val bytes = codec.encode(content)
        assertEquals('P'.code.toByte(), bytes[0]) // "PK": opens on any computer
        assertFalse(BackupCodec.isSealed(bytes))
        same(content, codec.decode(bytes))
    }

    @Test fun passwordBackupComesBackOnlyWithThePassword() {
        val bytes = codec.encode(content, "kottayam 2026".toCharArray(), iterations = 10_000)
        assertTrue(BackupCodec.isSealed(bytes))
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Swift")) // sealed, not readable
        same(content, codec.decode(bytes, "kottayam 2026".toCharArray()))
        assertThrows(BackupCodec.NeedsPassword::class.java) { codec.decode(bytes) }
        assertThrows(BackupCodec.WrongPassword::class.java) { codec.decode(bytes, "wrong".toCharArray()) }
    }

    @Test fun aChangedByteIsRefused() {
        val bytes = codec.encode(content, "pw".toCharArray(), iterations = 10_000)
        val bad = bytes.copyOf().also { it[it.size - 5] = (it[it.size - 5].toInt() xor 1).toByte() }
        assertThrows(BackupCodec.WrongPassword::class.java) { codec.decode(bad, "pw".toCharArray()) }
        val badHeader = bytes.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() } // in the salt
        assertThrows(BackupCodec.WrongPassword::class.java) { codec.decode(badHeader, "pw".toCharArray()) }
    }

    @Test fun onlyKitesOwnNamesComeBack() {
        // A crafted zip: a path outside the app, an unknown settings file, and one real file.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry(BackupCodec.MANIFEST))
            z.write("""{"format":1,"created":"x","app":"y","prefs":{"papers":{"PUC":{"s":"2027-01-10"}},"obd":{"address":{"s":"evil"}}}}""".toByteArray())
            z.putNextEntry(ZipEntry("files/../../shared_prefs/x.xml"))
            z.write(byteArrayOf(1))
            z.putNextEntry(ZipEntry("files/expenses.json"))
            z.write("[]".toByteArray())
        }
        val c = codec.decode(out.toByteArray())
        assertEquals(setOf("papers"), c.prefs.keys)
        assertEquals(setOf("expenses.json"), c.files.keys)
    }

    @Test fun refusesJunkAndNewerFormats() {
        assertThrows(IOException::class.java) { codec.decode("not a zip".toByteArray()) }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry(BackupCodec.MANIFEST))
            z.write("""{"format":9}""".toByteArray())
        }
        assertThrows(IOException::class.java) { codec.decode(out.toByteArray()) }
    }
}
