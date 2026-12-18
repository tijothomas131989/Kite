package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarColour
import app.kite.probe.domain.model.CatalogueCar
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What came back from Gemini: a car for the owner's list, form-only values, and notes. */
data class NewCarReading(
    /** Null when the answer lacks brand, model or variant. */
    val car: CatalogueCar?,
    val redlineRpm: Int?,
    val oilIntervalKm: Double?,
    val oilIntervalMonths: Int?,
    /** How many values were read, colours included. */
    val valueCount: Int,
    val notes: List<String>,
)

/**
 * "Not in the list? Ask Gemini" (plan 4.5, D64). Kite's list stops at
 * [CarCatalogue.LIST_UP_TO]; for a newer car, or to add colours and missing values,
 * Kite writes one detailed question with the same fields as its car list. The owner
 * copies it to Gemini (or any AI app) and pastes the whole answer back. [read] keeps
 * only values in sensible ranges and says what it skipped. Kite never goes online.
 */
object NewCarAi {
    /** The question. Only car facts: never the plate, VIN or anything personal. */
    fun prompt(make: String, model: String, variant: String, year: String, fuel: String): String {
        val name = listOf(make, model, variant).map(String::trim).filter(String::isNotEmpty).joinToString(" ")
        val y = year.trim().takeIf { it.isNotEmpty() }?.let { ", model year $it" } ?: ""
        val f = fuel.trim().takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""
        return """
            |I need the full specifications of this car as sold in India: $name$y$f.
            |It is exactly this variant, as the owner wrote it. Give the figures for this exact variant, engine and gearbox
            |(for example AMT and AGS are the same gearbox), not for a similar one.
            |Use the maker's official Indian brochure, website or owner's manual. If a value is not published, write null. Do not guess.
            |Answer with ONE JSON object only, no other text. Numbers as plain numbers: no units, no thousands commas.
            |Use exactly these keys:
            |{
            |  "brand": ${quoted(make, "the maker's brand, e.g. Maruti Suzuki")},
            |  "model": ${quoted(model, "the model, e.g. Swift")},
            |  "variant": ${quoted(variant, "the variant as the maker writes it, with engine and gearbox, e.g. ZXi+ 1.2L MT")},
            |  "spec_year": model year of these figures, e.g. 2027,
            |  "body": "Hatchback | Sedan | Compact SUV | SUV | MPV | Pickup | Van | Coupe",
            |  "fuel": "Petrol | Diesel | Electric | Petrol + CNG | Petrol + Mild Hybrid | Petrol + Strong Hybrid | Diesel + Mild Hybrid",
            |  "gearbox": "e.g. 5-Speed MT, 6-Speed AT, CVT, 7-Speed DCT, Single-Speed AT",
            |  "drive": "FWD | RWD | AWD | 4WD",
            |  "seats": seating capacity,
            |  "length_mm": length in mm,
            |  "width_mm": width in mm without mirrors,
            |  "height_mm": height in mm,
            |  "wheelbase_mm": wheelbase in mm,
            |  "ground_mm": unladen ground clearance in mm,
            |  "kerb_kg": kerb weight in kg,
            |  "turning_m": turning radius in metres,
            |  "boot_l": boot space in litres,
            |  "tyre_front": "front tyre size, e.g. 185/65 R15",
            |  "tyre_rear": "rear tyre size, same format",
            |  "tank_l": fuel tank in litres (null for electric),
            |  "engine_cc": engine displacement in cc (null for electric),
            |  "cylinders": number of cylinders,
            |  "engine_code": "the maker's engine code, e.g. Z12E",
            |  "power_ps": maximum power in PS,
            |  "torque_nm": maximum torque in Nm,
            |  "kmpl": ARAI claimed economy in km per litre (km per kg for CNG; null for electric),
            |  "battery_kwh": battery in kWh (electric and strong hybrid only),
            |  "ev_range_km": claimed electric range in km (electric only),
            |  "redline_rpm": rpm where the red band starts on the rev counter,
            |  "oil_change_km": engine oil change interval in km from the service schedule,
            |  "oil_change_months": engine oil change interval in months,
            |  "colours": [{"name": "the maker's colour name", "hex": "#RRGGBB closest screen colour"}],
            |  "source": "where the figures come from"
            |}
        """.trimMargin()
    }

    /** The owner's own words, copied as they are (owner, 18 Dec 2026); a hint when left empty. */
    private fun quoted(typed: String, hint: String): String {
        val t = typed.trim().replace("\"", "'")
        return if (t.isEmpty()) "\"$hint\"" else "\"$t\" (copy exactly)"
    }

    /**
     * Keeps the names the owner typed (make, model, variant) on the car Gemini described, so the
     * saved car is found again by exactly those words. Empty typed names keep Gemini's.
     */
    fun asTyped(car: CatalogueCar, make: String, model: String, variant: String): CatalogueCar {
        val b = make.trim().ifEmpty { car.brand }
        val m = model.trim().ifEmpty { car.model }
        val v = variant.trim().ifEmpty { car.variant }
        if (b == car.brand && m == car.model && v == car.variant) return car
        return car.copy(id = userId(b, m, v), brand = b, model = m, variant = v)
    }

    fun userId(brand: String, model: String, variant: String): String =
        "USER_" + listOf(brand, model, variant).joinToString("_") { it.uppercase().filter(Char::isLetterOrDigit) }

    fun read(answer: String): NewCarReading {
        val obj = AskAi.findObject(answer)
            ?: return NewCarReading(null, null, null, null, 0, listOf("No JSON found in the answer. Copy Gemini's whole answer, including { and }."))
        val notes = ArrayList<String>()
        var count = 0

        fun text(key: String, max: Int = 80): String? {
            val p = obj[key] as? JsonPrimitive ?: return null
            if (p is JsonNull || !p.isString) return null
            val t = p.content.replace(Regex("\\s+"), " ").trim().take(max)
            return t.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }?.also { count++ }
        }

        fun num(key: String, label: String, range: ClosedFloatingPointRange<Double>): Double? {
            val e = obj[key] ?: return null
            if (e is JsonNull) return null
            val v = (e as? JsonPrimitive)?.content?.replace(",", "")?.trim()?.toDoubleOrNull()
            if (v == null) { notes += "$label: not a number, skipped."; return null }
            if (v == 0.0) return null
            if (v !in range) { notes += "$label: ${fmt(v)} looks wrong, skipped."; return null }
            count++
            return v
        }

        fun int(key: String, label: String, range: ClosedFloatingPointRange<Double>): Int? = num(key, label, range)?.let { Math.round(it).toInt() }

        fun tyre(key: String, label: String): String? {
            val t = text(key) ?: return null
            val tidy = t.uppercase().replace(Regex("\\s+"), " ")
            return if (TYRE.matches(tidy)) tidy else { count--; notes += "$label: \"$t\" is not a tyre size like 185/65 R15, skipped."; null }
        }

        val brand = text("brand")
        val model = text("model")
        val variant = text("variant")
        val fuel = text("fuel", 40)?.let { normalFuel(it) }
        val colours = (obj["colours"] as? JsonArray).orEmpty().take(24).mapNotNull { e ->
            when (e) {
                is JsonObject -> (e["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
                    ?.let { CarColour(it, CarColours.cleanHex((e["hex"] as? JsonPrimitive)?.content)) }
                is JsonPrimitive -> e.content.trim().take(40).takeIf { e.isString && it.isNotEmpty() }?.let { CarColour(it) }
                else -> null
            }
        }.distinctBy { it.name.lowercase() }
        count += colours.size

        val car = if (brand == null || model == null || variant == null) {
            notes += "The answer needs brand, model and variant; nothing saved."
            null
        } else {
            CatalogueCar(
                id = userId(brand, model, variant),
                brand = brand, model = model, variant = variant,
                body = text("body", 40).orEmpty(),
                specYear = int("spec_year", "Model year", 1980.0..2100.0),
                fuel = fuel.orEmpty(),
                gearbox = text("gearbox", 40).orEmpty(),
                drive = text("drive", 10).orEmpty(),
                seats = int("seats", "Seats", 2.0..9.0),
                lengthMm = int("length_mm", "Length", 2500.0..6000.0),
                widthMm = int("width_mm", "Width", 1300.0..2200.0),
                heightMm = int("height_mm", "Height", 1200.0..2200.0),
                wheelbaseMm = int("wheelbase_mm", "Wheelbase", 1800.0..3600.0),
                groundClearanceMm = int("ground_mm", "Ground clearance", 100.0..350.0),
                kerbKg = int("kerb_kg", "Kerb weight", 500.0..3500.0),
                turningRadiusM = num("turning_m", "Turning radius", 3.5..8.0),
                bootLitres = int("boot_l", "Boot", 0.0..2000.0),
                tyreFront = tyre("tyre_front", "Front tyre"),
                tyreRear = tyre("tyre_rear", "Rear tyre"),
                tankLitres = num("tank_l", "Tank", 15.0..120.0),
                engineCc = int("engine_cc", "Engine", 600.0..7000.0),
                cylinders = int("cylinders", "Cylinders", 2.0..12.0),
                engineCode = text("engine_code", 30),
                powerPs = num("power_ps", "Power", 20.0..800.0),
                torqueNm = num("torque_nm", "Torque", 50.0..1000.0),
                claimedKmpl = num("kmpl", "Economy", 5.0..40.0),
                batteryKwh = num("battery_kwh", "Battery", 1.0..150.0),
                evRangeKm = int("ev_range_km", "Electric range", 30.0..1000.0),
                colours = colours,
                addedByUser = true,
            )
        }
        val redline = int("redline_rpm", "Red line", 3500.0..9500.0)
        val oilKm = num("oil_change_km", "Oil change", 3000.0..30000.0)
        val oilMonths = int("oil_change_months", "Oil change months", 3.0..36.0)
        if (car != null && count <= 3) notes += "The answer had few values Kite can use."
        return NewCarReading(car, redline, oilKm, oilMonths, count, notes)
    }

    /** Gemini's fuel words to the list's: "petrol+cng" -> "Petrol + CNG". */
    fun normalFuel(text: String): String {
        val f = text.lowercase()
        return when {
            f.startsWith("electric") || f == "ev" || f == "bev" -> "Electric"
            "cng" in f -> "Petrol + CNG"
            "strong" in f && "hybrid" in f -> "Petrol + Strong Hybrid"
            "hybrid" in f && f.startsWith("diesel") -> "Diesel + Mild Hybrid"
            "hybrid" in f -> "Petrol + Mild Hybrid"
            f.startsWith("diesel") -> "Diesel"
            f.startsWith("petrol") || f == "gasoline" -> "Petrol"
            "lpg" in f -> "Petrol + LPG"
            else -> text.trim()
        }
    }

    private val TYRE = Regex("^[0-9]{3}/[0-9]{2} ?Z?R ?[0-9]{2}$")

    private fun fmt(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
}
