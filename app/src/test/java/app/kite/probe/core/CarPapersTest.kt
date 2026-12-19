package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CarPapersTest {
    private val today = LocalDate.of(2026, 12, 11)

    @Test
    fun urgencyBands() {
        assertEquals(Urgency.NOT_SET, CarPapers.urgency(null, today))
        assertEquals(Urgency.OVERDUE, CarPapers.urgency(today.minusDays(1), today))
        assertEquals(Urgency.SOON, CarPapers.urgency(today, today))
        assertEquals(Urgency.SOON, CarPapers.urgency(today.plusDays(15), today))
        assertEquals(Urgency.UPCOMING, CarPapers.urgency(today.plusDays(16), today))
        assertEquals(Urgency.UPCOMING, CarPapers.urgency(today.plusDays(30), today))
        assertEquals(Urgency.OK, CarPapers.urgency(today.plusDays(31), today))
    }

    @Test
    fun overviewMostUrgentFirstUnsetLast() {
        val o = CarPapers.overview(
            mapOf(PaperKind.INSURANCE to today.plusDays(40), PaperKind.PUC to today.minusDays(3), PaperKind.SERVICE to today.plusDays(5)),
            today,
        )
        assertEquals(listOf(PaperKind.PUC, PaperKind.SERVICE, PaperKind.INSURANCE), o.take(3).map { it.kind })
        assertEquals(PaperKind.entries.size, o.size)
        assertTrue(o.drop(3).all { it.urgency == Urgency.NOT_SET })
        assertEquals(-3L, o[0].daysLeft)
    }

    @Test
    fun remindersOncePerStep() {
        val days = (40L downTo -30L).filter { CarPapers.remindToday(it) }
        assertEquals(listOf(30L, 15L, 7L, 3L, 1L, 0L, -7L, -14L, -21L, -28L), days)
        assertFalse(CarPapers.remindToday(2))
    }

    @Test
    fun textAndRenewal() {
        assertEquals("not set", CarPapers.text(null))
        assertEquals("due today", CarPapers.text(0))
        assertEquals("tomorrow", CarPapers.text(1))
        assertEquals("in 12 days", CarPapers.text(12))
        assertEquals("1 day overdue", CarPapers.text(-1))
        assertEquals("5 days overdue", CarPapers.text(-5))
        // Month-end: 31 Aug + 6 months clamps to the last day of February.
        assertEquals(LocalDate.of(2027, 2, 28), CarPapers.renewed(LocalDate.of(2026, 8, 31), 6))
    }

    @Test
    fun officialLinksAreHttpsGovOrNpci() {
        for (l in OfficialLinks.all) {
            assertTrue(l.url, l.url.startsWith("https://"))
            assertTrue(l.url, l.url.contains(".gov.in/") || l.url.contains("npci.org.in/"))
        }
    }

    @Test
    fun dueWithinCountsOverdueAndSoonOnly() {
        val o = CarPapers.overview(
            mapOf(
                PaperKind.PUC to today.plusDays(9),
                PaperKind.INSURANCE to today.plusDays(47),
                PaperKind.FASTAG to today.minusDays(2),
                PaperKind.RC to null,
            ),
            today,
        )
        assertEquals(2, CarPapers.dueWithin(o, 30))
        assertEquals(1, CarPapers.dueWithin(o, 0))
        assertEquals(3, CarPapers.dueWithin(o, 60))
    }

    @Test
    fun challanOncePerMonth() {
        val d = java.time.LocalDate.of(2026, 12, 17)
        assertTrue(CarPapers.challanNudgeToday(d, null, carSetUp = true))
        assertFalse("demo car never nags", CarPapers.challanNudgeToday(d, null, carSetUp = false))
        assertFalse(CarPapers.challanNudgeToday(d, java.time.LocalDate.of(2026, 12, 1), true))
        assertTrue(CarPapers.challanNudgeToday(java.time.LocalDate.of(2027, 1, 1), java.time.LocalDate.of(2026, 12, 17), true))
        assertTrue("same month, another year", CarPapers.challanNudgeToday(d, java.time.LocalDate.of(2025, 12, 20), true))
    }
}
