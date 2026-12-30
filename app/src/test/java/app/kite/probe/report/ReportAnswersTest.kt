package app.kite.probe.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportAnswersTest {
    private fun obd(demo: Boolean = false, supported: Int = 20, hz: Double = 4.0) = ObdSection(
        status = Status.OK, notes = "", adapter = ObdAdapter("Android-Vlink", 12.4, "ISO 15765-4 (CAN 11/500)"),
        vin = null, supportedPids = List(supported) { "01%02X".format(it) },
        pids = listOf(ObdPidStat("010C", "rpm", "rpm", true, 100, hz, 60), ObdPidStat("010D", "speed", "km/h", true, 100, hz, 60)),
        faultCodes = emptyList(), file = "obd.csv", rawFile = "obd_raw.log", demo = demo,
    )

    @Test
    fun obdLights() {
        assertEquals(ReportAnswers.GREEN, ReportAnswers.obd(obd()).first)
        assertEquals(ReportAnswers.AMBER, ReportAnswers.obd(obd(hz = 1.0)).first)
        assertEquals(ReportAnswers.RED, ReportAnswers.obd(obd(demo = true)).first)
        assertEquals(ReportAnswers.RED, ReportAnswers.obd(obd(supported = 0)).first)
        assertEquals(ReportAnswers.RED, ReportAnswers.obd(null).first)
    }

    @Test
    fun stressAndGps() {
        assertEquals(ReportAnswers.RED, ReportAnswers.stress(null).first)
        val running = StressSection(Status.NOT_RUN, "still running", 120, null, 0, 0, emptyList(), WriteSpeed(0.0, 0.0), null, null, "", plannedSec = 600)
        assertTrue(ReportAnswers.stress(running).second.startsWith("Not finished"))
        val loc = LocationSection(Status.OK, "", listOf("GPS"), 9, 4.0, true, 120, "gps.csv")
        val sensors = SensorsSection(Status.OK, "", emptyList())
        assertEquals(ReportAnswers.GREEN, ReportAnswers.gpsSensors(loc, sensors).first)
        assertEquals(ReportAnswers.AMBER, ReportAnswers.gpsSensors(loc.copy(accuracyMetersMedian = 25.0), sensors).first)
        assertEquals(ReportAnswers.RED, ReportAnswers.gpsSensors(null, null).first)
    }

    @Test
    fun htmlIsSelfContainedAndEscaped() {
        val answers = ReportAnswers.compute(null, null, null, null, null, obd(), null)
        val r = ProbeReport(
            createdAt = "2026-12-10T10:00:00Z", app = AppInfo("0.1.0", "abc1234"),
            options = ReportOptions(reduceLocation = true, omitVin = true, omitMedia = false),
            device = null, graphics = null, cameras = null, location = null, sensors = null, inputs = null,
            obd = obd(), crossCheck = listOf(
                CrossCheckEntry("2026-12-10T10:00:00Z", CrossCheckApp(50.0, 49.0, 2000.0, 90.0, null), CrossCheckCar(52.0, null, "middle", 4, 8), null, "<script>alert(1)</script>"),
            ),
            stress = null, answers = answers,
        )
        val html = ReportHtml.render(r)
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertFalse(html.contains("<script"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertFalse(html.contains("http://"))
        assertFalse(html.contains("https://"))
        assertTrue(html.contains("Can it read the car"))
        val tablet = ReportHtml.render(r, tabletOnly = true)
        assertFalse(tablet.contains("OBD-II"))
        assertTrue(SummaryMd.render(r).contains("| OBD-II | green |"))
        // report.json round trip keeps the schema field names.
        val json = ReportJson.encodeToString(ProbeReport.serializer(), r)
        assertTrue(json.contains("\"q3Obd\": \"green\""))
        assertTrue(json.contains("\"schema\": 1"))
        assertEquals(r, ReportJson.decodeFromString(ProbeReport.serializer(), json))
    }

    @Test
    fun fieldReport1PlayBuildLeavesTheStressTestOut() {
        val answers = ReportAnswers.compute(null, null, null, null, null, obd(), null, stressInBuild = false)
        assertEquals(ReportAnswers.NONE, answers.q5Stress)
        assertEquals(ReportAnswers.RED, ReportAnswers.compute(null, null, null, null, null, obd(), null).q5Stress)
        val r = ProbeReport(
            createdAt = "2026-12-16T10:00:00Z", app = AppInfo("0.1.1", "abc1234"),
            options = ReportOptions(reduceLocation = true, omitVin = true, omitMedia = false),
            device = null, graphics = null, cameras = null, location = null, sensors = null, inputs = null,
            obd = obd(), crossCheck = emptyList(), stress = null, answers = answers,
        )
        assertFalse(SummaryMd.render(r).contains("Stress test"))
        assertFalse(ReportHtml.render(r).contains("Stress test"))
    }
}
