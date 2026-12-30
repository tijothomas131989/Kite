package app.kite.probe.domain

import app.kite.probe.domain.model.CarShare
import app.kite.probe.domain.model.DeviceFacts
import app.kite.probe.domain.model.DeviceRole
import app.kite.probe.domain.usecase.CarLinkRules
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CarLinkRulesTest {
    private val car = CarShare(
        name = "My car", make = "Maruti", model = "Wagon R", variant = "VXI", year = 2019, plate = "KL01AB1234",
        colourName = "Red", colourHex = "#B3261E", fuelType = "petrol", tankLitres = 32.0, displacementLitres = 1.0,
        redlineRpm = 6200, typicalKmPerLitre = 18.5, catalogueId = "maruti-wagonr",
    )

    @Test
    fun whatIsSentIsWhatArrives() {
        val got = CarLinkRules.decode(CarLinkRules.encode(car, "Thomas's phone"))
        assertNotNull(got)
        assertEquals("Thomas's phone", got!!.first)
        assertEquals(car, got.second)
    }

    @Test
    fun emptyFieldsStayEmpty() {
        val bare = car.copy(make = null, model = null, variant = null, year = null, plate = null, colourName = null, colourHex = null, catalogueId = null)
        assertEquals(bare, CarLinkRules.decode(CarLinkRules.encode(bare, "Phone"))!!.second)
    }

    @Test
    fun junkIsRefused() {
        assertNull(CarLinkRules.decode(""))
        assertNull(CarLinkRules.decode("hello"))
        assertNull(CarLinkRules.decode("""{"app":"other","v":1,"name":"x"}"""))
        assertNull(CarLinkRules.decode("""{"app":"kite-car-link","v":2,"name":"x"}"""))
        assertNull(CarLinkRules.decode("""{"app":"kite-car-link","v":1}"""))
        assertNull(CarLinkRules.decode(" ".repeat(CarLinkRules.MAX_BYTES + 1)))
    }

    @Test
    fun wildValuesAreReplaced() {
        val got = CarLinkRules.decode(
            """{"app":"kite-car-link","v":1,"name":"x\u0007y","year":12,"fuel":"water","tankL":9999,"engineL":-1,"redline":5,"kmpl":0,"colourHex":"red"}""",
        )!!.second
        assertEquals("xy", got.name)
        assertNull(got.year)
        assertEquals("petrol", got.fuelType)
        assertEquals(35.0, got.tankLitres, 0.0)
        assertEquals(1.2, got.displacementLitres, 0.0)
        assertEquals(6000, got.redlineRpm)
        assertEquals(15.0, got.typicalKmPerLitre, 0.0)
        assertNull(got.colourHex)
    }

    @Test
    fun theAnswerSaysWhetherTheCarWasTaken() {
        assertNull(CarLinkRules.readAnswer(CarLinkRules.answer(null)))
        assertEquals("Not allowed.", CarLinkRules.readAnswer(CarLinkRules.answer("Not allowed.")))
        assertNotNull(CarLinkRules.readAnswer("junk"))
        assertNotNull(CarLinkRules.readAnswer(null))
    }

    @Test
    fun aMessageCrossesTheWireWhole() {
        val out = ByteArrayOutputStream()
        CarLinkRules.write(out, "héllo")
        assertEquals("héllo", CarLinkRules.read(ByteArrayInputStream(out.toByteArray())))
    }

    @Test
    fun tooLongOrCutMessagesAreRefused() {
        assertThrows(IOException::class.java) { CarLinkRules.write(ByteArrayOutputStream(), "x".repeat(CarLinkRules.MAX_BYTES + 1)) }
        val huge = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(Int.MAX_VALUE) }
        assertThrows(IOException::class.java) { CarLinkRules.read(ByteArrayInputStream(huge.toByteArray())) }
        val cut = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(10); writeByte(1) } }
        assertThrows(IOException::class.java) { CarLinkRules.read(ByteArrayInputStream(cut.toByteArray())) }
    }

    @Test
    fun onlyAnUprightPhoneIsGuessedToBeThePhone() {
        val phone = DeviceFacts(hasTelephony = true, naturalPortrait = true, smallestWidthDp = 411, isTelevision = false)
        assertEquals(DeviceRole.PHONE, CarLinkRules.guessRole(phone))
        // The car unit: 853 x 480 dp, landscape.
        assertEquals(DeviceRole.CAR, CarLinkRules.guessRole(DeviceFacts(true, false, 480, false)))
        assertEquals(DeviceRole.CAR, CarLinkRules.guessRole(phone.copy(smallestWidthDp = 800)))
        assertEquals(DeviceRole.CAR, CarLinkRules.guessRole(phone.copy(hasTelephony = false)))
        assertEquals(DeviceRole.CAR, CarLinkRules.guessRole(phone.copy(isTelevision = true)))
    }
}
