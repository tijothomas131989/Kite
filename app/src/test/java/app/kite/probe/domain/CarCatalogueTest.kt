package app.kite.probe.domain

import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.CatalogueFill
import app.kite.probe.domain.usecase.PlateCheck
import app.kite.probe.domain.usecase.Plates
import app.kite.probe.domain.usecase.RtoList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CarCatalogueTest {
    private val head = "id\tbrand\tmodel\tvariant\tbody\tspec_year\tfuel\tgearbox\tdrive\tseats\ttank_l\tengine_cc\tkmpl\tbattery_kwh\ttyre_front\n"
    private val cat = CarCatalogue.parse(
        head +
            "S1\tMaruti Suzuki\tSwift\tZXi+ 1.2L MT\tHatchback\t2025\tPetrol\t5-Speed MT\tFWD\t5\t37\t1197\t24.8\t\t185/65 R15\n" +
            "W1\tMaruti Suzuki\tWagonR\tVXi 1.0L S-CNG\tHatchback\t2025\tPetrol + CNG\t5-Speed MT\tFWD\t5\t32\t998\t34.05\t\t155/80 R13\n" +
            "W2\tMaruti Suzuki\tWagonR\tZXi 1.2L MT\tHatchback\t2025\tPetrol\t5-Speed MT\tFWD\t5\t32\t1197\t23.56\t\t165/70 R14\n" +
            "N1\tTata\tNexon EV\tEmpowered+ 45 kWh\tSUV\t2025\tElectric\tSingle-Speed AT\tFWD\t5\t\t\t\t45\t215/60 R16\n" +
            "D1\tTata\tNexon\tFearless+ 1.5L Diesel MT\tSUV\t2025\tDiesel\t6-Speed MT\tFWD\t5\t44\t1497\t23.23\t\t215/60 R16\n" +
            "broken line without enough fields\n",
    )

    @Test
    fun parsesAndLists() {
        assertEquals(5, cat.cars.size)
        assertEquals(listOf("Maruti Suzuki", "Tata"), cat.brands())
        assertEquals(listOf("Swift", "WagonR"), cat.models("Maruti Suzuki"))
        assertEquals(listOf("W1", "W2"), cat.variants("Maruti Suzuki", "WagonR").map { it.id })
        val s = cat.byId("S1")!!
        assertEquals(37.0, s.tankLitres!!, 0.0)
        assertEquals(1197, s.engineCc)
        assertNull(s.batteryKwh)
        assertEquals("185/65 R15", s.tyreFront)
        assertNull("unknown column stays null", s.kerbKg)
    }

    @Test
    fun findsWhatWasTyped() {
        assertEquals("S1", cat.find("maruti", "swift", "")?.id)
        assertEquals("W2", cat.find("Maruti Suzuki", "Wagon R", "ZXi 1.2L MT")?.id)
        assertNull("two WagonR variants and no variant typed", cat.find("Maruti", "WagonR", null))
        assertNull(cat.find("", "Swift", null))
        assertNull(cat.find("Hyundai", "Swift", null))
    }

    @Test
    fun fillIn() {
        val petrol = CatalogueFill.from(cat.byId("S1")!!)
        assertEquals("petrol", petrol.fuel)
        assertEquals(37.0, petrol.tankLitres!!, 0.0)
        assertEquals(1.2, petrol.engineLitres!!, 1e-9)
        assertEquals(24.8, petrol.kmPerLitre!!, 0.0)
        assertEquals(listOf("fuel", "tank", "engine size", "economy"), petrol.filled)

        val cng = CatalogueFill.from(cat.byId("W1")!!)
        assertEquals("cng", cng.fuel)
        assertEquals(1.0, cng.engineLitres!!, 1e-9)
        assertNull("km per kg is not km per litre", cng.kmPerLitre)

        assertEquals("diesel", CatalogueFill.from(cat.byId("D1")!!).fuel)

        val ev = CatalogueFill.from(cat.byId("N1")!!)
        assertTrue(ev.filled.isEmpty())
        assertNull(ev.fuel)
        assertTrue(ev.notes.single().startsWith("Electric"))
    }

    private val rto = RtoList.parse(
        "KL05\tKL\tKottayam\tKottayam\tRTO\t\n" +
            "KL35\tKL\tKottayam\tPala\tSRTO\t\n" +
            "TN15\tTN\tKallakurichi\tUlundurpet\tRTO\t\n" +
            "TN15M\tTN\tKallakurichi\tKallakurichi\tUnit Office\t\n" +
            "TG09\tTS\tHyderabad\tHyderabad Central\tRTO\t\n" +
            "OD02\tOD\tKhordha\tBhubaneswar\tRTO\t\n" +
            "KL15\tKL\tThiruvananthapuram\tThiruvananthapuram (KSRTC)\tSpecial\tKSRTC Nationalised Sector\n" +
            "bad\n",
    )

    private fun office(plate: String) = rto.forPlate(Plates.check(plate) as PlateCheck.State)

    @Test
    fun rtoForPlate() {
        assertEquals(7, rto.offices.size)
        assertEquals("Kottayam", office("KL 05 AB 1234")?.office)
        assertEquals("Pala", office("kl-35-c-77")?.office)
        assertEquals("Ulundurpet", office("TN 15 A 1234")?.office)
        assertEquals("Kallakurichi", office("TN 15 M 1234")?.office)
        assertEquals("old letters find the same state", "Hyderabad Central", office("TS 09 EA 1234")?.office)
        assertEquals("Bhubaneswar", office("OR 02 AB 1234")?.office)
        assertNull(office("KL 99 A 1"))
        assertEquals("KL 05", office("KL05AB1234")?.code)
        assertEquals("TN 15M", office("TN 15 M 1234")?.code)
    }

    @Test
    fun describesOffices() {
        assertEquals("Kottayam RTO", RtoList.describe(office("KL 05 A 1")!!))
        assertEquals("Pala SRTO, Kottayam district", RtoList.describe(office("KL 35 A 1")!!))
        assertEquals(
            "Thiruvananthapuram (KSRTC). KSRTC Nationalised Sector",
            RtoList.describe(office("KL 15 A 1")!!),
        )
    }

    /** The files shipped in the APK parse and agree with the plate rules. */
    @Test
    fun shippedFiles() {
        val dir = listOf(File("src/main/assets/cars"), File("app/src/main/assets/cars")).first { it.exists() }
        val c = CarCatalogue.parse(File(dir, "catalogue.tsv").readText())
        assertEquals(136, c.cars.size)
        assertEquals(25, c.brands().size)
        assertEquals(c.cars.size, c.cars.map { it.id }.toSet().size)
        for (car in c.cars) {
            val f = CatalogueFill.from(car)
            if (!car.electric) assertNotNull("${car.id} has an engine size", f.engineLitres)
            if (!car.electric) assertNotNull("${car.id} has a tank", f.tankLitres)
        }
        val r = RtoList.parse(File(dir, "rto.tsv").readText())
        assertEquals(1356, r.offices.size)
        for (o in r.offices) assertNotNull("${o.code} letters are a plate code", Plates.stateOf(o.letters))
        for (o in r.offices) assertEquals("${o.code} state", Plates.stateOf(o.letters), o.state)
        assertEquals("Kottayam", office2(r, "KL 05 AB 1234"))
        assertEquals("Changanassery", office2(r, "KL 33 A 1"))
    }

    private fun office2(r: RtoList, plate: String) = r.forPlate(Plates.check(plate) as PlateCheck.State)?.office
}
