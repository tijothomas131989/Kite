package app.kite.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The depth model in the app is exactly the file made by tools/depth/student (D107). */
class DepthModelFileTest {
    @Test fun modelFileMatchesItsChecksum() {
        val f = File("src/main/assets/depth/kite-depth-s50-256x192.tflite")
        assertTrue("model file missing: ${f.absolutePath}", f.isFile)
        val got = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(File("depth-model.sha256").readText().trim(), got)
    }
}
