package app.kite.probe.data

import app.kite.probe.data.diagnostics.DiagnosticsStore
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun journalRollsOverAndKeepsTheNewest() {
        val store = DiagnosticsStore(temp.root, segmentBytes = 100, keepSegments = 3)
        for (i in 1..60) store.append("line number $i")
        store.sync()
        assertEquals(3, store.exportFiles().size)
        assertEquals(listOf("line number 59", "line number 60"), store.tail(2))
        // A tail longer than one part comes from several.
        assertEquals((49..60).map { "line number $it" }, store.tail(12))
    }

    @Test
    fun journalContinuesAfterARestart() {
        DiagnosticsStore(temp.root).append("first run")
        val again = DiagnosticsStore(temp.root)
        again.append("second run")
        assertEquals(listOf("first run", "second run"), again.tail(10))
    }

    @Test
    fun stateSurvives() {
        val store = DiagnosticsStore(temp.root)
        assertNull(store.readState())
        val s = RunState(run = 3, boot = 9, version = 5, pid = 100, foreground = true, screen = "SETTINGS", view = "BOWL", steps = setOf("view:BOWL"), beatMs = 42, memory = "a = b")
        store.writeState(s)
        assertEquals(s, DiagnosticsStore(temp.root).readState())
    }

    @Test
    fun problemsAreNumberedAndLimited() {
        val store = DiagnosticsStore(temp.root, keepProblems = 2)
        store.addProblem(ProblemKind.CRASH, 10, "one", "a")
        store.addProblem(ProblemKind.FREEZE, 20, "two", "b\n\nc")
        val third = store.addProblem(ProblemKind.CLOSED, 5, "three", "d")
        assertEquals(3L, third)
        // Ordered by number, not by the clock, and the oldest is gone.
        assertEquals(listOf("three", "two"), store.problems().map { it.title })
        store.updateProblem(2, title = "two, 9 s", more = "ended")
        val two = store.problems()[1]
        assertEquals("two, 9 s", two.title)
        assertEquals(ProblemKind.FREEZE, two.kind)
        assertTrue(two.details.startsWith("b\n\nc") && two.details.endsWith("ended"))
        store.deleteAll()
        assertTrue(store.problems().isEmpty() && store.tail(5).isEmpty())
    }

    @Test
    fun theReportZipHoldsTheSummaryAndStrikesOutPrivateThings() {
        val store = DiagnosticsStore(temp.root)
        store.append("2026-12-31 10:00:00.000Z r1 +1.0s log: owner@example.com at 10.123456, 76.123456")
        store.addProblem(ProblemKind.CRASH, 10, "Crash", "plate KL 05 AB 1234")
        assertEquals("plate <plate>", store.problems()[0].details)
        val out = java.io.ByteArrayOutputStream()
        store.writeZip(out, "the numbers")
        val entries = LinkedHashMap<String, String>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                entries[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals("the numbers", entries["summary.txt"])
        assertEquals(setOf("summary.txt", "diagnostics/journal-000001.log", "diagnostics/problems/000001-crash.txt"), entries.keys)
        assertTrue(entries.getValue("diagnostics/journal-000001.log").contains("<email> at <place>"))
    }
}
