package app.kite.probe.domain

import app.kite.probe.domain.usecase.PinPlace
import app.kite.probe.domain.usecase.PlaceLists
import app.kite.probe.domain.usecase.ProfileRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlacesTest {
    private val lists = PlaceLists.parse(
        countries = "IN\tIndia\nME\tMontenegro\nbad line\n",
        states = "IN\tKL\tKerala\nIN\tTN\tTamil Nadu\nME\t02\tBar\n",
        districts = "KL\tErnakulam\nKL\tKottayam\nTN\tChennai\n",
        pins = "682011\t0\n686001\t1\n600001\t2\n123\t0\n686002\t99\n",
    )

    @Test
    fun countriesAndStates() {
        assertEquals(listOf("IN", "ME"), lists.countries.map { it.code })
        assertEquals("Kerala", lists.state("IN", "KL")?.name)
        assertEquals(listOf("Bar"), lists.statesOf("ME").map { it.name })
        assertTrue(lists.statesOf("XX").isEmpty())
    }

    @Test
    fun pinLookUp() {
        assertTrue(lists.hasPins)
        assertEquals(PinPlace("686001", "Kottayam", "KL"), lists.lookUp("686 001"))
        assertEquals("Chennai", lists.lookUp("600001")?.district)
        assertNull("district line out of range is dropped", lists.lookUp("686002"))
        assertNull(lists.lookUp("686009"))
        assertNull(lists.lookUp("068600"))
        assertEquals(listOf("Ernakulam", "Kottayam"), lists.districtsOf("KL"))
    }

    @Test
    fun withoutPinList() {
        val l = PlaceLists.parse("IN\tIndia\n", "IN\tKL\tKerala\n", null, null)
        assertFalse(l.hasPins)
        assertNull(l.lookUp("686001"))
        assertTrue(l.districtsOf("KL").isEmpty())
    }

    @Test
    fun rules() {
        assertEquals("9876543210", ProfileRules.cleanIndianMobile("+91 98765 43210"))
        assertEquals("9876543210", ProfileRules.cleanIndianMobile("09876543210"))
        assertNull(ProfileRules.cleanIndianMobile("12345 67890"))
        assertNull(ProfileRules.phoneProblem("", "IN"))
        assertNotNull(ProfileRules.phoneProblem("12345", "IN"))
        assertNull(ProfileRules.phoneProblem("+382 67 123 456", "ME"))
        assertNull(ProfileRules.emailProblem("a.b@example.com"))
        assertNotNull(ProfileRules.emailProblem("a@b"))
        assertNotNull(ProfileRules.emailProblem("a b@example.com"))
        assertNull(ProfileRules.pinProblem("686001", "IN"))
        assertNotNull(ProfileRules.pinProblem("68600", "IN"))
        assertNull("other countries are not checked", ProfileRules.pinProblem("81000", "ME"))
    }

    /** The lists shipped in the APK parse, and India has all 36 states and union territories. */
    @Test
    fun shippedLists() {
        val dir = listOf(File("src/main/assets/places"), File("app/src/main/assets/places")).first { it.exists() }
        val l = PlaceLists.parse(
            File(dir, "countries.tsv").readText(),
            File(dir, "states.tsv").readText(),
            File(dir, "in-districts.tsv").takeIf { it.exists() }?.readText(),
            File(dir, "in-pins.tsv").takeIf { it.exists() }?.readText(),
            File(dir, "in-districts-rto.tsv").takeIf { it.exists() }?.readText(),
        )
        assertTrue(l.countries.size > 240)
        assertEquals("India", l.country("IN")?.name)
        assertEquals("Montenegro", l.country("ME")?.name)
        assertEquals(36, l.statesOf("IN").size)
        assertEquals("Kerala", l.state("IN", "KL")?.name)
        if (l.hasPins) assertEquals("Kottayam", l.lookUp("686001")?.district)
    }

    /** Every Indian state code in the district list is one the state picker knows (D63). */
    @Test
    fun shippedDistrictsMatchStates() {
        val dir = listOf(File("src/main/assets/places"), File("app/src/main/assets/places")).first { it.exists() }
        val l = PlaceLists.parse(
            File(dir, "countries.tsv").readText(),
            File(dir, "states.tsv").readText(),
            null,
            null,
            File(dir, "in-districts-rto.tsv").readText(),
        )
        for (s in l.statesOf("IN")) assertTrue("${s.name} has districts", l.districtsOf(s.code).isNotEmpty())
        assertEquals(14, l.districtsOf("KL").size)
        assertTrue("Kottayam" in l.districtsOf("KL"))
        assertTrue("Telangana is TS in CLDR", l.districtsOf("TS").size > 30)
    }

    @Test
    fun districtsMergeWithoutDoubles() {
        val l = PlaceLists.parse("", "", "KL\tKottayam\n", null, "KL\tKOTTAYAM\nKL\tAlappuzha\nTN\tChennai\n")
        assertEquals(listOf("Alappuzha", "Kottayam"), l.districtsOf("KL"))
        assertEquals(listOf("Chennai"), l.districtsOf("TN"))
    }
}
