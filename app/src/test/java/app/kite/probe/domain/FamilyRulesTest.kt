package app.kite.probe.domain

import app.kite.probe.domain.model.DeviceKind
import app.kite.probe.domain.model.FamilyMember
import app.kite.probe.domain.usecase.FamilyRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilyRulesTest {
    private fun m(id: String, name: String) = FamilyMember(id, name, "", DeviceKind.PHONE)

    @Test fun addsUpToSixAndRefusesDoubles() {
        var list = emptyList<FamilyMember>()
        for (i in 1..6) list = FamilyRules.save(list, m("$i", "Person $i")).getOrThrow()
        assertTrue(FamilyRules.save(list, m("7", "Person 7")).isFailure)
        assertTrue(FamilyRules.save(list.take(2), m("x", "person 1")).isFailure)
        assertTrue(FamilyRules.save(list, m("x", "  ")).isFailure)
        // Changing someone already in a full list works.
        val changed = FamilyRules.save(list, FamilyMember("3", "Anu", "daughter", DeviceKind.TABLET)).getOrThrow()
        assertEquals("Anu", changed[2].name)
        assertEquals(6, changed.size)
        assertEquals(5, FamilyRules.remove(changed, "3").size)
    }

    @Test fun savesAndReadsBack() {
        val list = listOf(FamilyMember("a", "Thomas", "me", DeviceKind.PHONE), FamilyMember("b", "Car", "", DeviceKind.CAR_TABLET))
        assertEquals(list, FamilyRules.decode(FamilyRules.encode(list)))
        val tabbed = FamilyRules.save(emptyList(), FamilyMember("c", "A\tB", "x\ny", DeviceKind.TV)).getOrThrow()
        assertEquals(tabbed, FamilyRules.decode(FamilyRules.encode(tabbed)))
        assertEquals(emptyList<FamilyMember>(), FamilyRules.decode("broken line\n\t\t\t"))
    }

    @Test fun safeFileNames() {
        assertEquals("kite-car-data-2026-12-18.kitebak", FamilyRules.fileName("Car data", "2026-12-18", "kitebak"))
        assertEquals("kite-file-2026-12-18.txt", FamilyRules.fileName("../..", "2026-12-18", "txt"))
    }
}
