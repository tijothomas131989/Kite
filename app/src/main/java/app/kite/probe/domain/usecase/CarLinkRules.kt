package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarShare
import app.kite.probe.domain.model.DeviceFacts
import app.kite.probe.domain.model.DeviceRole
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The family link between a phone and the car screen (D157): what travels, and
 * the rules for trusting it. Pure and unit-tested; Bluetooth lives in family/.
 *
 * One message each way. The phone sends the car; the car screen answers "ok" or why not.
 */
object CarLinkRules {
    /** A message is never longer than this; more is refused unread. */
    const val MAX_BYTES = 32 * 1024
    private const val APP = "kite-car-link"
    private const val VERSION = 1

    /** Phones are held upright and have a calling radio; car units, tablets and TVs do not. */
    fun guessRole(f: DeviceFacts): DeviceRole =
        if (!f.isTelevision && f.hasTelephony && f.naturalPortrait && f.smallestWidthDp < 600) DeviceRole.PHONE else DeviceRole.CAR

    /** The phone's message. */
    fun encode(car: CarShare, from: String): String = buildJsonObject {
        put("app", APP)
        put("v", VERSION)
        put("from", clean(from) ?: "A phone")
        put("name", car.name)
        put("make", car.make)
        put("model", car.model)
        put("variant", car.variant)
        put("year", car.year)
        put("plate", car.plate)
        put("colourName", car.colourName)
        put("colourHex", car.colourHex)
        put("fuel", car.fuelType)
        put("tankL", car.tankLitres)
        put("engineL", car.displacementLitres)
        put("redline", car.redlineRpm)
        put("kmpl", car.typicalKmPerLitre)
        put("catalogueId", car.catalogueId)
        car.ownCar?.let { put("ownCar", CarCatalogue.toTsv(listOf(it))) }
    }.toString()

    /** The sender's name and the car, or null when this is not a car message Kite can trust. */
    fun decode(text: String): Pair<String, CarShare>? {
        if (text.length > MAX_BYTES) return null
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        if (o.text("app") != APP || o.number("v") != VERSION.toDouble()) return null
        val name = clean(o.text("name")) ?: return null
        val own = o.raw("ownCar")?.takeIf { it.length <= MAX_BYTES / 2 }
            ?.let { runCatching { CarCatalogue.parse(it, addedByUser = true).cars.singleOrNull() }.getOrNull() }
        val car = CarShare(
            name = name,
            make = clean(o.text("make")),
            model = clean(o.text("model")),
            variant = clean(o.text("variant")),
            year = o.number("year")?.toInt()?.takeIf { it in 1950..2100 },
            plate = clean(o.text("plate"))?.take(16),
            colourName = clean(o.text("colourName")),
            colourHex = CarColours.cleanHex(o.text("colourHex")),
            fuelType = o.text("fuel")?.takeIf { it in setOf("petrol", "diesel", "cng", "lpg") } ?: "petrol",
            tankLitres = o.number("tankL")?.takeIf { it in 5.0..200.0 } ?: 35.0,
            displacementLitres = o.number("engineL")?.takeIf { it in 0.3..10.0 } ?: 1.2,
            redlineRpm = o.number("redline")?.toInt()?.takeIf { it in 2000..12000 } ?: 6000,
            typicalKmPerLitre = o.number("kmpl")?.takeIf { it in 1.0..100.0 } ?: 15.0,
            catalogueId = clean(o.text("catalogueId"))?.take(120),
            ownCar = own,
        )
        return (clean(o.text("from")) ?: "A phone") to car
    }

    /** The car screen's answer. [why] null means "got it". */
    fun answer(why: String?): String = buildJsonObject {
        put("app", APP)
        put("ok", why == null)
        put("why", why)
    }.toString()

    /** Null when the car screen took the car; else why not, in words for the phone. */
    fun readAnswer(text: String?): String? {
        val o = text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        if (o == null || o.text("app") != APP) return "The car screen did not answer as Kite."
        return if ((o["ok"] as? JsonPrimitive)?.content == "true") null else clean(o.text("why")) ?: "The car screen refused."
    }

    /** One message on the wire: its length (4 bytes), then UTF-8. */
    fun write(out: OutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) throw IOException("message too long")
        DataOutputStream(out).apply {
            writeInt(bytes.size)
            write(bytes)
            flush()
        }
    }

    /** The next message, or an [IOException] when it is cut short or too long. */
    fun read(input: InputStream): String {
        val data = DataInputStream(input)
        val n = data.readInt()
        if (n !in 1..MAX_BYTES) throw IOException("bad message length $n")
        val bytes = ByteArray(n)
        data.readFully(bytes)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun JsonObject.raw(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun JsonObject.text(key: String): String? = raw(key)

    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.doubleOrNull ?: it.intOrNull?.toDouble() }

    /** One line of plain text, at most 60 letters; null when empty. */
    private fun clean(t: String?): String? = t?.filter { !it.isISOControl() }?.trim()?.take(60)?.ifEmpty { null }
}
