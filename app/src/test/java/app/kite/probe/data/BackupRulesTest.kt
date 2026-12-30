package app.kite.probe.data

import app.kite.probe.data.backup.BackupScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Android's automatic backup (plan 4.2) must hold exactly what the backup file holds. */
class BackupRulesTest {
    private fun xml(name: String): String {
        val f = listOf(File("src/main/res/xml/$name"), File("app/src/main/res/xml/$name")).first { it.exists() }
        return f.readText()
    }

    private val expected = BackupScope.PREFS.map { "sharedpref:$it.xml" }.toSet() + BackupScope.FILES.map { "file:$it" }

    private fun includes(text: String): List<String> =
        Regex("""<include domain="([a-z]+)" path="([^"]+)"""").findAll(text).map { "${it.groupValues[1]}:${it.groupValues[2]}" }.toList()

    @Test
    fun oldRulesMatch() {
        assertEquals(expected, includes(xml("backup_rules.xml")).toSet())
    }

    @Test
    fun newRulesMatchForCloudAndTransfer() {
        val text = xml("data_extraction_rules.xml")
        val cloud = text.substringAfter("<cloud-backup").substringBefore("</cloud-backup>")
        val transfer = text.substringAfter("<device-transfer").substringBefore("</device-transfer>")
        assertEquals(expected, includes(cloud).toSet())
        assertEquals(expected, includes(transfer).toSet())
        assertTrue("cloud backup only when encrypted", cloud.contains("disableIfNoEncryptionCapabilities=\"true\""))
    }
}
