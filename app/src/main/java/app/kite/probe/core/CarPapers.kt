package app.kite.probe.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Documents and dates every car owner in India must keep up (D38). */
enum class PaperKind(val label: String, val hint: String, val renewMonths: List<Int>) {
    PUC("Pollution (PUC)", "Usually 6 or 12 months. A fine if it lapses.", listOf(6, 12)),
    INSURANCE("Insurance", "Third-party cover is compulsory.", listOf(12)),
    SERVICE("Next service", "From the service book or the workshop.", listOf(6, 12)),
    RC("Registration (RC)", "Private cars: 15 years from registration.", listOf(60, 180)),
    LICENCE("Driving licence", "Check the date on the licence.", listOf(120)),
    FASTAG("FASTag check", "A date to check FASTag KYC and balance.", listOf(3, 6)),
}

enum class Urgency { OVERDUE, SOON, UPCOMING, OK, NOT_SET }

data class PaperDue(val kind: PaperKind, val due: LocalDate?, val daysLeft: Long?, val urgency: Urgency)

object CarPapers {
    const val SOON_DAYS = 15
    const val UPCOMING_DAYS = 30

    fun daysLeft(due: LocalDate, today: LocalDate): Long = ChronoUnit.DAYS.between(today, due)

    fun urgency(due: LocalDate?, today: LocalDate): Urgency {
        if (due == null) return Urgency.NOT_SET
        val d = daysLeft(due, today)
        return when {
            d < 0 -> Urgency.OVERDUE
            d <= SOON_DAYS -> Urgency.SOON
            d <= UPCOMING_DAYS -> Urgency.UPCOMING
            else -> Urgency.OK
        }
    }

    /** How many papers are overdue or due within [days] days. */
    fun dueWithin(list: List<PaperDue>, days: Int): Int = list.count { it.daysLeft != null && it.daysLeft <= days }

    /** All kinds, most urgent first; kinds without a date last. */
    fun overview(dates: Map<PaperKind, LocalDate?>, today: LocalDate): List<PaperDue> =
        PaperKind.entries.map { k ->
            val due = dates[k]
            PaperDue(k, due, due?.let { daysLeft(it, today) }, urgency(due, today))
        }.sortedWith(compareBy<PaperDue>({ it.daysLeft == null }, { it.daysLeft ?: 0 }))

    /**
     * Whether to post a reminder today: 30, 15, 7, 3 and 1 days before, on
     * the day, then once a week while overdue. One check a day, so each
     * reminder comes once.
     */
    fun remindToday(daysLeft: Long): Boolean =
        daysLeft in REMIND_DAYS || (daysLeft < 0 && (-daysLeft) % 7 == 0L)

    private val REMIND_DAYS = setOf(30L, 15L, 7L, 3L, 1L, 0L)

    /**
     * The monthly "check challans" reminder (plan 4.6): once in each calendar
     * month, at the first daily check, and only for a set-up car (a plate or a
     * paper date), so the demo never nags.
     */
    fun challanNudgeToday(today: LocalDate, lastNudge: LocalDate?, carSetUp: Boolean): Boolean =
        carSetUp && (lastNudge == null || lastNudge.year != today.year || lastNudge.monthValue != today.monthValue)

    /** Hour of the daily check (plan 4.6): about 4 am, so reminders wait on the screen before the morning drive. */
    const val CHECK_HOUR = 4

    /** Posted before this hour, reminders make no sound. */
    const val QUIET_UNTIL_HOUR = 7

    /** "in 12 days", "today", "3 days overdue". */
    fun text(daysLeft: Long?): String = when {
        daysLeft == null -> "not set"
        daysLeft == 0L -> "due today"
        daysLeft == 1L -> "tomorrow"
        daysLeft > 0 -> "in $daysLeft days"
        daysLeft == -1L -> "1 day overdue"
        else -> "${-daysLeft} days overdue"
    }

    /** New due date after renewing today for [months]. */
    fun renewed(today: LocalDate, months: Int): LocalDate = today.plusMonths(months.toLong())
}

/**
 * Official pages, opened in the phone's browser (the app itself has no
 * internet permission). Addresses from the services' own sites as cited by
 * search on 11 Dec 2026; the field test confirms each opens.
 */
object OfficialLinks {
    data class Link(val label: String, val detail: String, val url: String)

    val all = listOf(
        Link("Parivahan", "All vehicle and licence services", "https://parivahan.gov.in/"),
        Link("e-Challan", "Check and pay traffic fines", "https://echallan.parivahan.gov.in/"),
        Link("PUC certificate", "Check or print your PUC", "https://puc.parivahan.gov.in/puc/"),
        Link("Sarathi", "Driving licence services", "https://sarathi.parivahan.gov.in/"),
        Link("FASTag status", "NPCI: is the tag active or blacklisted", "https://www.npci.org.in/what-we-do/netc-fastag/check-your-netc-fastag-status"),
    )
}
