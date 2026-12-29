package app.kite.probe.check

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckRulesTest {
    @Test
    fun powerVerdictTellsRestartSleepAndAwakeApart() {
        val before = PowerCheck.Mark(bootCount = 4, sleptMs = 1_000, wallMs = 100_000)
        assertEquals("The unit restarted (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(5, 0, 160_000)))
        assertEquals("The unit slept 50 s and woke (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(4, 51_000, 160_000)))
        assertEquals("The unit stayed awake (away 60 s)", PowerCheck.verdict(before, PowerCheck.Mark(4, 2_000, 160_000)))
    }

    @Test
    fun summaryAsksAllNineQuestions() {
        val text = CheckSummary.text(mapOf("voice" to "Heard: yes\nEngine: x"), "build abc")
        assertEquals(9, CheckSummary.QUESTIONS.size)
        for ((_, q) in CheckSummary.QUESTIONS) assertTrue(q, q in text)
        assertTrue(text, "   Heard: yes\n   Engine: x" in text)
        assertEquals(8, Regex("   not done").findAll(text).count())
    }
}
