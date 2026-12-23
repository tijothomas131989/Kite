package app.kite.probe.domain

import app.kite.probe.domain.model.FileCategory
import app.kite.probe.domain.model.FileEntry
import app.kite.probe.domain.model.FileGroup
import app.kite.probe.domain.model.FileKind
import app.kite.probe.domain.usecase.FileLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class FileLibraryTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun ms(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(zone).toInstant().toEpochMilli()

    private val files = listOf(
        FileEntry("1", "Policy 2026.pdf", FileCategory.INSURANCE, FileKind.PDF, 1_200_000, ms(2026, 12, 23), "library/1.pdf"),
        FileEntry("2", "IMG_2041.jpg", FileCategory.LICENCE, FileKind.IMAGE, 640_000, ms(2026, 11, 2), "library/2.jpg"),
        FileEntry("3", "PUC certificate.jpg", FileCategory.PUC, FileKind.IMAGE, 300_000, ms(2026, 6, 1), "library/3.jpg"),
        FileEntry("4", "Health 23 Dec.txt", FileCategory.HEALTH, FileKind.TEXT, 900, ms(2026, 12, 23), "library/4.txt"),
        FileEntry("5", "cam0.mp4", FileCategory.RECORDING, FileKind.VIDEO, 52_000_000, ms(2026, 12, 20), "sessions/x/media/cam0.mp4", found = true),
        FileEntry("6", "360-quad.mp4", FileCategory.FOOTAGE, FileKind.VIDEO, 6_500_000, ms(2026, 12, 22), "library/6.mp4"),
    )

    @Test fun kinds() {
        assertEquals(FileKind.PDF, FileLibrary.kindOf("application/pdf", "x"))
        assertEquals(FileKind.PDF, FileLibrary.kindOf(null, "Policy.PDF"))
        assertEquals(FileKind.IMAGE, FileLibrary.kindOf("image/heic", "a"))
        assertEquals(FileKind.VIDEO, FileLibrary.kindOf(null, "clip.mov"))
        assertEquals(FileKind.TEXT, FileLibrary.kindOf("text/plain", "a"))
        assertEquals(FileKind.OTHER, FileLibrary.kindOf("application/zip", "a.zip"))
    }

    @Test fun extensions() {
        assertEquals("pdf", FileLibrary.extensionFor("application/pdf", "scan"))
        assertEquals("png", FileLibrary.extensionFor("image/jpeg", "shot.PNG"))
        assertEquals("jpg", FileLibrary.extensionFor("image/jpeg", "no extension"))
        assertEquals("mp4", FileLibrary.extensionFor("video/x-unknown", "clip"))
        assertEquals("bin", FileLibrary.extensionFor(null, "weird.name with space"))
    }

    @Test fun cleanNames() {
        assertEquals("evil.pdf", FileLibrary.cleanName("../../evil.pdf"))
        assertEquals("a b.pdf", FileLibrary.cleanName("a:b?.pdf".replace(":", " ").replace("?", "")))
        assertEquals("File", FileLibrary.cleanName(""))
        assertEquals("File", FileLibrary.cleanName(null))
        assertEquals("hidden", FileLibrary.cleanName(".hidden"))
        assertEquals("x", FileLibrary.cleanName("x\u0000\n"))
        val long = "a".repeat(200) + ".pdf"
        val c = FileLibrary.cleanName(long)
        assertEquals(80, c.length)
        assertTrue(c.endsWith(".pdf"))
    }

    @Test fun guessesTheShelfFromTheName() {
        assertEquals(FileCategory.INSURANCE, FileLibrary.guess("car_insurance_2026.pdf"))
        assertEquals(FileCategory.RC, FileLibrary.guess("RC.jpg"))
        assertEquals(FileCategory.LICENCE, FileLibrary.guess("my DL front.jpg"))
        assertEquals(FileCategory.PUC, FileLibrary.guess("PCC.pdf"))
        assertEquals(FileCategory.FOOTAGE, FileLibrary.guess("360 drive.mp4"))
        assertNull(FileLibrary.guess("IMG_2041.jpg"))
        // "rc" inside another word is not the RC book.
        assertNull(FileLibrary.guess("march.jpg"))
    }

    @Test fun sizes() {
        assertEquals("12 bytes", FileLibrary.sizeText(12))
        assertEquals("640 KB", FileLibrary.sizeText(640_000))
        assertEquals("1.2 MB", FileLibrary.sizeText(1_200_000))
        assertEquals("2.0 GB", FileLibrary.sizeText(2_000_000_000))
    }

    @Test fun subtitle() {
        assertEquals("Insurance · PDF · 1.2 MB · 23 Dec 2026", FileLibrary.subtitle(files[0], zone))
    }

    @Test fun searchFindsByNameShelfAndWordsPeopleUse() {
        fun ids(q: String) = FileLibrary.search(files, q, zone = zone).map { it.id }
        assertEquals(listOf("1"), ids("policy"))
        assertEquals(listOf("1"), ids("insurance"))
        assertEquals(listOf("2"), ids("dl"))
        assertEquals(listOf("2"), ids("license"))
        assertEquals(listOf("3"), ids("pcc"))
        assertEquals(listOf("3"), ids("pollution"))
        assertEquals(listOf("6", "5"), ids("video"))
        assertEquals(listOf("4", "1"), ids("dec 2026").filter { it in setOf("1", "4") })
        // Every word must match.
        assertEquals(listOf("1"), ids("insurance pdf"))
        assertTrue(ids("insurance video").isEmpty())
        // Empty finds all, newest first.
        assertEquals(6, ids("  ").size)
        assertEquals("4", ids("").first()) // same day: by name
    }

    @Test fun searchByShelf() {
        assertEquals(3, FileLibrary.search(files, "", FileGroup.PAPERS).size)
        assertEquals(listOf("4"), FileLibrary.search(files, "", FileGroup.HEALTH).map { it.id })
        assertEquals(listOf("6", "5"), FileLibrary.search(files, "", FileGroup.RECORDINGS).map { it.id })
        assertEquals(listOf("3"), FileLibrary.search(files, "", category = FileCategory.PUC).map { it.id })
    }

    @Test fun counts() {
        val c = FileLibrary.counts(files)
        assertEquals(1, c[FileCategory.INSURANCE])
        assertNull(c[FileCategory.RC])
    }

    @Test fun replay() {
        assertTrue(FileLibrary.canReplay(files[5]))
        assertFalse(FileLibrary.canReplay(files[0]))
    }

    @Test fun slugsNeverChange() {
        // Stored in the index on the device: renaming one would lose people's shelves.
        assertEquals(
            listOf("rc", "licence", "insurance", "puc", "fastag", "service", "other", "health", "recording", "footage"),
            FileCategory.entries.map { it.slug },
        )
        assertEquals(FileCategory.OTHER, FileCategory.ofSlug("nope"))
        assertEquals(7, FileCategory.of(FileGroup.PAPERS).size)
    }
}
