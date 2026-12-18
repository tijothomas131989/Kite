package app.kite.probe.domain

import app.kite.probe.domain.model.CarColour
import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.CarColours
import app.kite.probe.domain.usecase.CatalogueFill
import app.kite.probe.domain.usecase.NewCarAi
import app.kite.probe.domain.usecase.PlateCheck
import app.kite.probe.domain.usecase.Plates
import app.kite.probe.domain.usecase.RtoList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewCarAiTest {
    private val answer = """
        Here are the figures:
        ```json
        {
          "brand": "Maruti Suzuki", "model": "Swift", "variant": "ZXi+ 1.2L AMT", "spec_year": 2027,
          "body": "Hatchback", "fuel": "petrol", "gearbox": "5-Speed AMT", "drive": "FWD", "seats": 5,
          "length_mm": 3860, "width_mm": 1735, "height_mm": 1520, "wheelbase_mm": 2450, "ground_mm": 163,
          "kerb_kg": 925, "turning_m": 4.8, "boot_l": 265, "tyre_front": "185/65 r15", "tyre_rear": "185/65R15",
          "tank_l": 37, "engine_cc": 1197, "cylinders": 3, "engine_code": "Z12E", "power_ps": 82, "torque_nm": 112,
          "kmpl": 25.75, "battery_kwh": null, "ev_range_km": null, "redline_rpm": 6,500,
          "oil_change_km": 10,000, "oil_change_months": 12,
          "colours": [{"name": "Novel Orange", "hex": "#e2682a"}, {"name": "Magma Grey", "hex": "grey"}, "Luster Blue"],
          "source": "Maruti Suzuki India brochure"
        }
        ```
    """.trimIndent()

    @Test
    fun promptAsksForEveryListField() {
        val q = NewCarAi.prompt("Maruti Suzuki", "Swift", "ZXi", "2027", "petrol")
        assertTrue(q.contains("Maruti Suzuki Swift ZXi, model year 2027, petrol"))
        for (col in CarCatalogue.COLUMNS - "id") assertTrue("asks for $col", q.contains("\"$col\""))
        for (k in listOf("redline_rpm", "oil_change_km", "oil_change_months")) assertTrue(q.contains("\"$k\""))
        assertFalse("nothing personal", q.contains("plate", ignoreCase = true))
    }

    @Test
    fun promptCopiesTheOwnersWords() {
        val q = NewCarAi.prompt("Maruti Suzuki", "WagonR", "ZXi 1.2L AMT", "2026", "petrol")
        assertTrue(q.contains("\"variant\": \"ZXi 1.2L AMT\" (copy exactly)"))
        assertTrue(q.contains("\"model\": \"WagonR\" (copy exactly)"))
        val empty = NewCarAi.prompt("Maruti Suzuki", "WagonR", "", "", "")
        assertTrue(empty.contains("\"variant\": \"the variant as the maker writes it"))
    }

    @Test
    fun keepsTheTypedVariant() {
        val c = NewCarAi.read(answer).car!!
        val mine = NewCarAi.asTyped(c, "Maruti Suzuki", "Swift", "ZXi AMT")
        assertEquals("ZXi AMT", mine.variant)
        assertEquals("USER_MARUTISUZUKI_SWIFT_ZXIAMT", mine.id)
        assertEquals(c.tankLitres, mine.tankLitres)
        assertEquals(c, NewCarAi.asTyped(c, "", "", ""))
    }

    @Test
    fun readsAFullAnswer() {
        val r = NewCarAi.read(answer)
        val c = r.car!!
        assertEquals("USER_MARUTISUZUKI_SWIFT_ZXI12LAMT", c.id)
        assertEquals("Petrol", c.fuel)
        assertEquals(2027, c.specYear)
        assertEquals("185/65 R15", c.tyreFront)
        assertEquals("185/65R15", c.tyreRear)
        assertEquals(37.0, c.tankLitres!!, 0.0)
        assertEquals(1197, c.engineCc)
        assertEquals(25.75, c.claimedKmpl!!, 0.0)
        assertNull(c.batteryKwh)
        assertTrue(c.addedByUser)
        assertEquals(listOf(CarColour("Novel Orange", "#E2682A"), CarColour("Magma Grey", null), CarColour("Luster Blue", null)), c.colours)
        assertEquals(6500, r.redlineRpm)
        assertEquals(10000.0, r.oilIntervalKm!!, 0.0)
        assertEquals(12, r.oilIntervalMonths)
        assertTrue(r.valueCount > 30)
        assertEquals(listOf("fuel", "tank", "engine size", "economy"), CatalogueFill.from(c).filled)
    }

    @Test
    fun skipsWrongValuesAndNeedsANameKey() {
        val r = NewCarAi.read("""{"brand":"Tata","model":"Sierra","variant":"Accomplished","tank_l":500,"tyre_front":"big","power_ps":"lots"}""")
        assertNotNull(r.car)
        assertNull(r.car!!.tankLitres)
        assertNull(r.car!!.tyreFront)
        assertEquals(3, r.notes.count { it.contains("skipped") })
        assertNull(NewCarAi.read("""{"brand":"Tata","model":"Sierra"}""").car)
        assertNull(NewCarAi.read("no json here").car)
    }

    @Test
    fun fuelWords() {
        assertEquals("Petrol + CNG", NewCarAi.normalFuel("CNG"))
        assertEquals("Electric", NewCarAi.normalFuel("EV"))
        assertEquals("Petrol + Strong Hybrid", NewCarAi.normalFuel("Petrol strong hybrid"))
        assertEquals("Diesel + Mild Hybrid", NewCarAi.normalFuel("diesel mild hybrid"))
        assertEquals("Diesel", NewCarAi.normalFuel("Diesel"))
    }

    @Test
    fun ownListRoundTripsAndSitsOnTop() {
        val mine = NewCarAi.read(answer).car!!
        val text = CarCatalogue.toTsv(listOf(mine))
        val back = CarCatalogue.parse(text, addedByUser = true).cars.single()
        assertEquals(mine, back)

        val shipped = CarCatalogue.parse(
            "id\tbrand\tmodel\tvariant\ttank_l\tcolours\n" +
                "S1\tMaruti Suzuki\tSwift\tZXi+ 1.2L AMT\t35\t\n" +
                "S2\tMaruti Suzuki\tSwift\tVXi\t37\tPearl White|Red\n",
        )
        val merged = shipped.withUserCars(listOf(back))
        assertEquals(2, merged.cars.size)
        assertEquals(37.0, merged.cars.single { it.variant == "ZXi+ 1.2L AMT" }.tankLitres!!, 0.0)
        assertEquals(listOf(CarColour("Pearl White"), CarColour("Red")), merged.byId("S2")!!.colours)

        // An update keeps the old id and the values the answer left out.
        val partial = NewCarAi.read("""{"brand":"Maruti Suzuki","model":"Swift","variant":"VXi","colours":[{"name":"Novel Orange","hex":"#E2682A"}]}""").car!!
        val updated = CarCatalogue.update(shipped.byId("S2"), partial)
        assertEquals("S2", updated.id)
        assertEquals(37.0, updated.tankLitres!!, 0.0)
        assertEquals(listOf(CarColour("Novel Orange", "#E2682A")), updated.colours)
        assertTrue(updated.addedByUser)
    }

    @Test
    fun colours() {
        assertEquals("#A1B2C3", CarColours.cleanHex("a1b2c3"))
        assertNull(CarColours.cleanHex("#12345"))
        assertEquals("#1B1C1E", CarColours.guess("Bluish Black"))
        assertEquals("#F2F2EE", CarColours.guess("Pearl Arctic White"))
        assertEquals("#6E7275", CarColours.guess("Magma Grey"))
        assertNull(CarColours.guess("Tropical Mist"))
        assertEquals("#E2682A", CarColours.hexFor(CarColour("Novel Orange", "#E2682A")))
        assertTrue(CarColours.isDark("#1B1C1E"))
        assertFalse(CarColours.isDark("#F2F2EE"))
        assertEquals(0xFFE2682AL, CarColours.argb("#E2682A"))
    }

    private val rto = RtoList.parse(
        "KL05\tKL\tKottayam\tKottayam\tRTO\t\nKL33\tKL\tKottayam\tChanganassery\tSRTO\t\nKL07\tKL\tErnakulam\tErnakulam\tRTO\t\n" +
            "TN15M\tTN\tKallakurichi\tKallakurichi\tUnit Office\t\n",
    )

    @Test
    fun rtoCodesOfTheProfileDistrict() {
        assertEquals(listOf("KL 05", "KL 33"), rto.officesIn("KL", "Kottayam").map { it.code })
        assertEquals("spelling is loose", 2, rto.officesIn("KL", "KOTTAYAM ").size)
        assertTrue(rto.officesIn("KL", "").isEmpty())
        assertTrue(rto.officesIn(null, "Kottayam").isEmpty())
    }

    @Test
    fun plateWithAnRtoCode() {
        val kl05 = rto.offices[0]
        assertEquals("KL 05 ", RtoList.plateWith(kl05, ""))
        assertEquals("KL 05 AB 1234", RtoList.plateWith(kl05, "KL 07 AB 1234"))
        assertEquals("KL 05 C 0077", RtoList.plateWith(kl05, "kl7c77"))
        val tn = rto.offices[3]
        val p = RtoList.plateWith(tn, "TN 15 MAB 1234")
        assertEquals("TN 15M AB 1234", p)
        assertEquals("Kallakurichi", rto.forPlate(Plates.check(p) as PlateCheck.State)?.office)
    }
}
