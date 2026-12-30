package app.kite.probe.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExpensesTest {
    private fun fuel(id: Long, date: String, rs: Double, l: Double, odo: Double?, full: Boolean) =
        Expense(id, date, ExpenseKind.FUEL, rs, litres = l, odometerKm = odo, fullTank = full)

    @Test
    fun mileageBetweenFullFills() {
        val list = listOf(
            fuel(1, "2026-11-01", 3000.0, 28.0, 10_000.0, true),
            fuel(2, "2026-11-10", 1000.0, 9.0, 10_200.0, false),
            fuel(3, "2026-11-20", 2200.0, 21.0, 10_600.0, true),
            fuel(4, "2026-12-01", 2000.0, 20.0, null, true), // no odometer: skipped as an end point
        )
        val m = ExpenseMath.mileages(list)
        assertEquals(1, m.size)
        assertEquals(600.0, m[0].km, 1e-9)
        assertEquals(30.0, m[0].litres, 1e-9)
        assertEquals(20.0, m[0].kmPerL, 1e-9)
    }

    @Test
    fun monthTotalsAndCostPerKm() {
        val list = listOf(
            fuel(1, "2026-11-01", 3000.0, 28.0, 10_000.0, true),
            Expense(2, "2026-11-05", ExpenseKind.TOLL, 150.0),
            Expense(3, "2026-11-06", ExpenseKind.TOLL, 95.0),
            fuel(4, "2026-11-20", 2200.0, 21.0, 10_600.0, true),
            Expense(5, "2026-12-02", ExpenseKind.WASH, 300.0),
        )
        val nov = ExpenseMath.monthTotals(list, "2026-11")
        assertEquals(ExpenseKind.FUEL to 5200.0, nov[0])
        assertEquals(ExpenseKind.TOLL to 245.0, nov[1])
        // 600 km; spend after the first fill: 150 + 95 + 2200 + 300 = 2745.
        assertEquals(2745.0 / 600.0, ExpenseMath.costPerKm(list)!!, 1e-9)
        assertNull(ExpenseMath.costPerKm(list.take(3)))
    }

    // The messages below are made up for the test, in the style of common Indian bank SMS.
    @Test
    fun fastagTollSms() {
        val s = SmsParser.parse("Rs.135.00 debited from your FASTag for KL07CD4321 at Paliyekkara Toll Plaza on 10-12-26 12:41. Avl Bal Rs.1,240.50")!!
        assertEquals(ExpenseKind.TOLL, s.kind)
        assertEquals(135.0, s.amountRs!!, 1e-9)
        assertEquals(1240.5, s.balanceRs!!, 1e-9)
        assertEquals("KL07CD4321", s.vehicle)
        assertEquals("Paliyekkara", s.place)
    }

    @Test
    fun fuelCardSms() {
        val s = SmsParser.parse("INR 2,500.00 spent on your card XX1234 at INDIAN OIL KOCHI on 2026-12-09. Available balance: INR 18,200.00")!!
        assertEquals(ExpenseKind.FUEL, s.kind)
        assertEquals(2500.0, s.amountRs!!, 1e-9)
        assertEquals(18200.0, s.balanceRs!!, 1e-9)
        assertEquals("INDIAN OIL KOCHI", s.place)
    }

    @Test
    fun upiSmsWithoutKnownMerchant() {
        val s = SmsParser.parse("Sent Rs.450 to SHREE CAR WASH on 08-12-26 via UPI Ref 123456789012")!!
        assertNull(s.kind)
        assertEquals(450.0, s.amountRs!!, 1e-9)
        assertEquals("SHREE CAR WASH", s.place)
    }

    @Test
    fun rechargeAndChatterAreIgnored() {
        assertNull(SmsParser.parse("Your FASTag has been recharged with Rs.1000. New balance Rs.1240"))
        assertNull(SmsParser.parse("Reach the toll plaza by 5 pm, see you there"))
        assertNull(SmsParser.parse("Happy birthday!"))
    }

    @Test fun lastFuelPriceAndCostPerKm() {
        val all = listOf(
            Expense(1, "2026-11-01", ExpenseKind.FUEL, 2000.0, litres = 20.0),
            Expense(2, "2026-12-01", ExpenseKind.FUEL, 1050.0, litres = 10.0),
            Expense(3, "2026-12-05", ExpenseKind.FUEL, 500.0), // no litres: skipped
            Expense(4, "2026-12-06", ExpenseKind.TOLL, 95.0),
        )
        assertEquals(105.0, ExpenseMath.lastFuelPrice(all)!!, 1e-9)
        assertNull(ExpenseMath.lastFuelPrice(emptyList()))
        assertEquals(7.0, ExpenseMath.fuelCostPerKm(105.0, 15.0)!!, 1e-9)
        assertNull(ExpenseMath.fuelCostPerKm(105.0, null))
        assertNull(ExpenseMath.fuelCostPerKm(null, 15.0))
    }
}
