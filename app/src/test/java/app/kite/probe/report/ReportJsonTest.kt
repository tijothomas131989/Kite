package app.kite.probe.report

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The JSON field names must match docs/PROBE-REPORT-SCHEMA.md. A rename breaks later phases. */
class ReportJsonTest {

    private val device = DeviceSection(
        status = Status.PARTIAL,
        notes = "Battery: not provided by this device",
        manufacturer = "Acme", model = "Tab 10", soc = "Unisoc ums512", board = "s9863a",
        abis = listOf("arm64-v8a"),
        android = AndroidVersion("12", 31, "2024-05-05"),
        cpu = Cpu(8, listOf(1200, 1800)),
        ramTotalMb = 3712, ramAvailableMb = null, memoryClassMb = 256,
        storage = Storage(54000, 41000),
        display = DisplayInfo(1920, 1200, 240, listOf(60f)),
        battery = Battery(present = false, percent = null, charging = null),
        usbHost = true,
        thermalStatus = "none",
    )

    private val graphics = GraphicsSection(
        status = Status.OK, notes = "",
        gles = Gles("OpenGL ES 3.2", "Mali-G57", "ARM", "3.2"),
        vulkan = Vulkan("1.1.0", listOf("android.hardware.vulkan.version=4198400")),
        codecs = listOf(Codec("c2.mtk.avc.encoder", "video/avc", true, true, 1920, 1088, 60, 8)),
    )

    private fun keys(o: JsonObject) = o.keys

    @Test
    fun deviceFieldNamesMatchSchema() {
        val o = ReportJson.parseToJsonElement(ReportJson.encodeToString(DeviceSection.serializer(), device)).jsonObject
        val schema = setOf(
            "status", "notes", "manufacturer", "model", "soc", "board", "abis", "android",
            "ramTotalMb", "ramAvailableMb", "memoryClassMb", "storage", "display", "battery", "usbHost",
        )
        assertTrue("missing: ${schema - keys(o)}", keys(o).containsAll(schema))
        assertEquals(setOf("release", "sdk", "securityPatch"), keys(o["android"]!!.jsonObject))
        assertEquals(setOf("totalMb", "freeMb"), keys(o["storage"]!!.jsonObject))
        assertTrue(keys(o["display"]!!.jsonObject).containsAll(setOf("widthPx", "heightPx", "densityDpi", "refreshRates")))
        assertTrue(keys(o["battery"]!!.jsonObject).containsAll(setOf("percent", "charging")))
        assertEquals("partial", o["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun unknownIsWrittenAsNull() {
        val o = ReportJson.parseToJsonElement(ReportJson.encodeToString(DeviceSection.serializer(), device)).jsonObject
        assertEquals(JsonNull, o["ramAvailableMb"])
        assertEquals(JsonNull, o["battery"]!!.jsonObject["percent"])
    }

    @Test
    fun graphicsFieldNamesMatchSchema() {
        val o = ReportJson.parseToJsonElement(ReportJson.encodeToString(GraphicsSection.serializer(), graphics)).jsonObject
        assertTrue(keys(o).containsAll(setOf("status", "notes", "gles", "vulkan", "codecs")))
        assertTrue(keys(o["gles"]!!.jsonObject).containsAll(setOf("version", "renderer", "vendor")))
        assertTrue(keys(o["vulkan"]!!.jsonObject).containsAll(setOf("version", "features")))
        val codec = o["codecs"]!!.jsonArray[0].jsonObject
        val schema = setOf("name", "mime", "encoder", "hardware", "maxWidth", "maxHeight", "maxFps", "maxInstances")
        assertTrue("missing: ${schema - keys(codec)}", keys(codec).containsAll(schema))
        assertEquals(JsonNull, codec["instancesOpened"])
    }

    @Test
    fun sensorFieldNamesMatchSchema() {
        val section = SensorsSection(
            status = Status.OK, notes = "",
            list = listOf(
                SensorInfo("accelerometer", 1, "BMI160", "Bosch", 1, 78.4f, 0.0024f, 0.18f, 5000, 1000000, "continuous", false, 0),
            ),
        )
        val o = ReportJson.parseToJsonElement(ReportJson.encodeToString(SensorsSection.serializer(), section)).jsonObject
        val s = o["list"]!!.jsonArray[0].jsonObject
        val schema = setOf("type", "name", "vendor", "range", "resolution", "minDelayUs", "achievedHz", "file")
        assertTrue("missing: ${schema - keys(s)}", keys(s).containsAll(schema))
        assertEquals(JsonNull, s["achievedHz"])
    }

    @Test
    fun inputsSerialise() {
        val section = InputsSection(
            status = Status.OK, notes = "", touchscreen = "multi-touch, 5 or more points",
            devices = listOf(InputDeviceInfo("gpio-keys", 0, 0, listOf("keyboard"), "non_alphabetic", false, false)),
        )
        val o = ReportJson.parseToJsonElement(ReportJson.encodeToString(InputsSection.serializer(), section)).jsonObject
        assertTrue(keys(o).containsAll(setOf("status", "touchscreen", "devices", "maxTouchPointsSeen", "keysPressed")))
        assertEquals(JsonNull, o["maxTouchPointsSeen"])
    }

    @Test
    fun roundTrip() {
        val text = ReportJson.encodeToString(GraphicsSection.serializer(), graphics)
        assertEquals(graphics, ReportJson.decodeFromString(GraphicsSection.serializer(), text))
    }
}
