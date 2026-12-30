package app.kite.probe.domain.usecase

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The car the user asks about (plan 4.7). */
data class CarAsk(val make: String, val model: String, val variant: String, val year: String, val fuel: String)

/** Values read from an AI answer, each already range-checked. Null when missing or out of range. */
data class CarSpecs(
    val fuel: String? = null,
    val tankLitres: Double? = null,
    val engineLitres: Double? = null,
    val redlineRpm: Int? = null,
    val kmPerLitre: Double? = null,
    val oilIntervalKm: Double? = null,
    val oilIntervalMonths: Int? = null,
) {
    val filled: List<String>
        get() = listOfNotNull(
            fuel?.let { "fuel" }, tankLitres?.let { "tank" }, engineLitres?.let { "engine size" }, redlineRpm?.let { "red line" },
            kmPerLitre?.let { "economy" }, oilIntervalKm?.let { "oil change km" }, oilIntervalMonths?.let { "oil change months" },
        )
}

/** What came back from a pasted answer: the values and plain-language notes about anything left out. */
data class AiReading(val specs: CarSpecs, val notes: List<String>)

/**
 * "Ask Gemini" handoff (plan 4.7, V2-RESEARCH section 2a). Kite writes a prompt for
 * the user's own AI app (no key, no internet in Kite); the user pastes the answer
 * back; [read] accepts only sensible values and says what it skipped. Nothing is
 * saved until the user checks and taps Save.
 */
object AskAi {
    /** The prompt. Only car facts: never the plate, VIN or anything personal. */
    fun carPrompt(car: CarAsk): String {
        val name = listOf(car.make, car.model, car.variant).map(String::trim).filter(String::isNotEmpty).joinToString(" ")
        val year = car.year.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
        val fuel = car.fuel.trim().takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""
        return """
            |I own this car in India: $name$year$fuel.
            |From the maker's brochure or owner's manual, give these specifications.
            |Answer with JSON only, no other text, exactly these keys; use null when you are not sure:
            |{
            |  "fuel": "petrol | diesel | cng | lpg",
            |  "tank_litres": number,
            |  "engine_litres": number (displacement, for example 1.2),
            |  "redline_rpm": number,
            |  "arai_km_per_litre": number,
            |  "oil_change_km": number,
            |  "oil_change_months": number,
            |  "source": "where the numbers come from"
            |}
        """.trimMargin()
    }

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun read(answer: String): AiReading {
        val obj = findObject(answer) ?: return AiReading(CarSpecs(), listOf("No JSON found in the answer. Copy the whole answer, including { and }."))
        val notes = ArrayList<String>()

        fun num(key: String, label: String, range: ClosedFloatingPointRange<Double>): Double? {
            val e = obj[key] ?: return null
            if (e is JsonNull) return null
            val v = (e as? JsonPrimitive)?.content?.replace(",", "")?.trim()?.toDoubleOrNull()
            if (v == null) { notes += "$label: not a number, skipped."; return null }
            if (v !in range) { notes += "$label: $v looks wrong (expected ${fmt(range.start)}–${fmt(range.endInclusive)}), skipped."; return null }
            return v
        }

        val fuel = (obj["fuel"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()?.let { f ->
            when {
                f.startsWith("petrol") || f == "gasoline" -> "petrol"
                f.startsWith("diesel") -> "diesel"
                f.startsWith("cng") -> "cng"
                f.startsWith("lpg") -> "lpg"
                f == "null" || f.isEmpty() -> null
                else -> { notes += "Fuel: \"$f\" is not one Kite knows, skipped."; null }
            }
        }
        var engine = num("engine_litres", "Engine size", 0.6..7.0)
        if (engine == null) {
            // Some answers give cc: 1197 -> 1.197 L.
            num("engine_cc", "Engine size", 600.0..7000.0)?.let { engine = it / 1000.0 }
        }
        val specs = CarSpecs(
            fuel = fuel,
            tankLitres = num("tank_litres", "Tank", 20.0..120.0),
            engineLitres = engine,
            redlineRpm = num("redline_rpm", "Red line", 3500.0..9500.0)?.toInt(),
            kmPerLitre = num("arai_km_per_litre", "Economy", 5.0..40.0),
            oilIntervalKm = num("oil_change_km", "Oil change", 3000.0..30000.0),
            oilIntervalMonths = num("oil_change_months", "Oil change months", 3.0..36.0)?.toInt(),
        )
        if (specs.filled.isEmpty() && notes.isEmpty()) notes += "The answer had no values Kite can use."
        return AiReading(specs, notes)
    }

    /** The first {...} block that parses, also inside ```json fences. */
    internal fun findObject(text: String): JsonObject? {
        var start = text.indexOf('{')
        while (start >= 0) {
            var depth = 0
            for (i in start until text.length) {
                when (text[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            val block = text.substring(start, i + 1)
                            // Numbers written as 10,000 are not JSON; try again without the thousands commas.
                            val e: JsonElement? = runCatching { json.parseToJsonElement(block) }.getOrNull()
                                ?: runCatching { json.parseToJsonElement(block.replace(THOUSANDS, "")) }.getOrNull()
                            if (e is JsonObject) return e
                            break
                        }
                    }
                }
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")

    private fun fmt(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
}
