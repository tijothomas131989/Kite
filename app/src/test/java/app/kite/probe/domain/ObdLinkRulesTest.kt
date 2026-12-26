package app.kite.probe.domain

import app.kite.probe.domain.model.LinkState
import app.kite.probe.domain.usecase.BtDeviceRules
import app.kite.probe.domain.usecase.ObdLinkText
import app.kite.probe.domain.usecase.ObdLinkView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdLinkRulesTest {
    @Test fun earbudsAreNotAnAdapter() {
        // Field test 0.4.1: EB-TWS18 earbuds.
        assertEquals("headphones, a speaker or a car stereo", BtDeviceRules.notAdapter("EB-TWS18", BtDeviceRules.MAJOR_AUDIO_VIDEO))
        assertEquals("a phone", BtDeviceRules.notAdapter("Redmi Note 12", BtDeviceRules.MAJOR_PHONE))
    }

    @Test fun adaptersAndUnknownClassesMayConnect() {
        assertNull(BtDeviceRules.notAdapter("OBDII", BtDeviceRules.MAJOR_UNCATEGORIZED))
        assertNull(BtDeviceRules.notAdapter("Some device", BtDeviceRules.MAJOR_MISC))
        assertNull(BtDeviceRules.notAdapter("Some device", null))
        // An adapter name wins over an odd class.
        assertNull(BtDeviceRules.notAdapter("V-LINK", BtDeviceRules.MAJOR_AUDIO_VIDEO))
    }

    @Test fun bleOnly() {
        assertTrue(BtDeviceRules.bleOnly(BtDeviceRules.TYPE_LE))
        assertFalse(BtDeviceRules.bleOnly(BtDeviceRules.TYPE_DUAL))
        assertFalse(BtDeviceRules.bleOnly(BtDeviceRules.TYPE_CLASSIC))
        assertFalse(BtDeviceRules.bleOnly(null))
    }

    @Test fun androidSocketErrorsInPlainWords() {
        val r = ObdLinkText.plainReason("could not open the Bluetooth link (read failed, socket might closed or timeout, read ret: -1)")
        assertEquals("the device did not accept a serial (SPP) link", r)
        assertTrue(ObdLinkText.plainReason("Service discovery failed").contains("not an OBD adapter"))
        assertEquals("no reason given", ObdLinkText.plainReason(null))
        assertEquals("odd thing", ObdLinkText.plainReason(" odd thing "))
    }

    @Test fun neverSaysLostOrConnectedBeforeTheAdapterAnswered() {
        val t = ObdLinkText.notYet("EB-TWS18", "x", 2, 6, 4)
        assertTrue(t, t.startsWith("Not connected yet") && "Try 2 of 6" in t)
        assertFalse(t.contains("lost", ignoreCase = true))
        val g = ObdLinkText.gaveUp("EB-TWS18", 6, "x", "headphones, a speaker or a car stereo")
        assertTrue(g, g.startsWith("Not connected") && "not an OBD adapter" in g)
        assertTrue(ObdLinkText.lost("x", 8).startsWith("Connection lost"))
    }

    @Test fun buttonsMatchTheRealState() {
        for (s in listOf(LinkState.CONNECTING, LinkState.STARTING, LinkState.RETRYING)) {
            val v = ObdLinkView.of(s, demo = false, carAnswers = null)
            assertFalse("$s must not look connected", v.connected)
            assertFalse(v.stopLabel == "Disconnect")
            assertTrue(v.stopLabel!!.startsWith("Stop"))
        }
        for (s in listOf(LinkState.OFF, LinkState.FAILED)) {
            val v = ObdLinkView.of(s, false, null)
            assertFalse(v.connected)
            assertTrue(v.canConnect)
            assertNull(v.stopLabel)
            assertEquals("not connected", v.chip)
        }
        val ok = ObdLinkView.of(LinkState.RUNNING, false, true)
        assertTrue(ok.connected)
        assertEquals("connected", ok.chip)
        assertEquals("Disconnect", ok.stopLabel)
        assertEquals("adapter only", ObdLinkView.of(LinkState.RUNNING, false, false).chip)
        assertEquals("demo car", ObdLinkView.of(LinkState.RUNNING, true, true).chip)
        // No screen ever says "partial".
        LinkState.values().forEach { s -> assertFalse(ObdLinkView.of(s, false, null).chip.contains("partial")) }
    }
}
