package app.kite.probe.obd

import app.kite.probe.obd.AdapterNames.AutoTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdapterNamesTest {
    private val phone = "Redmi Note 12 Pro+ 5G" to "AA:AA:AA:AA:AA:01"
    private val obd = "OBDII" to "BB:BB:BB:BB:BB:02"
    private val vgate = "Vgate iCar Pro" to "CC:CC:CC:CC:CC:03"

    @Test fun names() {
        assertTrue(AdapterNames.looksLikeObd("OBDII"))
        assertTrue(AdapterNames.looksLikeObd("V-LINK"))
        assertTrue(AdapterNames.looksLikeObd("Veepeak OBDCheck"))
        assertFalse(AdapterNames.looksLikeObd("Redmi Note 12 Pro+ 5G"))
        assertFalse(AdapterNames.looksLikeObd("JBL Flip 5"))
    }

    @Test fun fieldReport1ThePhoneSavedAsLastDeviceIsSkipped() {
        val t = AdapterNames.autoTarget(listOf(phone), phone.second)
        assertTrue(t is AutoTarget.Skip)
        assertTrue((t as AutoTarget.Skip).why, t.why.contains("No OBD adapter paired") && t.why.contains("Redmi"))
    }

    @Test fun savedPhoneDoesNotHideTheRealAdapter() {
        val t = AdapterNames.autoTarget(listOf(phone, obd), phone.second)
        assertEquals("OBDII", (t as AutoTarget.Connect).name)
    }

    @Test fun savedAdapterWinsOverOthers() {
        val t = AdapterNames.autoTarget(listOf(obd, vgate), vgate.second)
        assertEquals("Vgate iCar Pro", (t as AutoTarget.Connect).name)
    }

    @Test fun severalAdaptersAndNothingSavedAsksTheUser() {
        assertTrue(AdapterNames.autoTarget(listOf(obd, vgate), null) is AutoTarget.Skip)
        assertTrue(AdapterNames.autoTarget(emptyList(), null) is AutoTarget.Skip)
    }
}
