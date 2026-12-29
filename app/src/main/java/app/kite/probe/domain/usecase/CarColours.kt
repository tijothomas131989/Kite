package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarColour

/**
 * Screen colours for paint names (D64). A colour from Gemini carries its own
 * "#RRGGBB"; a name alone ("Magma Grey", "Bluish Black") gets a close match from
 * its last colour word. Either way it is a screen colour, not a paint code.
 */
object CarColours {
    /** Offered when Kite does not know the maker's colours for the car. */
    val COMMON: List<CarColour> = listOf(
        CarColour("White", "#F2F2EE"), CarColour("Silver", "#C4C7CA"), CarColour("Grey", "#6E7275"),
        CarColour("Black", "#1B1C1E"), CarColour("Blue", "#2D5DA8"), CarColour("Red", "#B3202A"),
        CarColour("Maroon", "#6B1E24"), CarColour("Orange", "#E2682A"), CarColour("Yellow", "#E8C22E"),
        CarColour("Brown", "#6B4B36"), CarColour("Beige", "#CDBB99"), CarColour("Green", "#3F6B47"),
    )
    /** "#a1b2c3", "A1B2C3" -> "#A1B2C3"; anything else -> null. */
    fun cleanHex(text: String?): String? {
        val t = text.orEmpty().trim().removePrefix("#")
        return if (t.length == 6 && t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) "#" + t.uppercase() else null
    }

    /** The colour to paint on screen: the given one, else a match from the name, else null. */
    fun hexFor(c: CarColour): String? = c.hex ?: guess(c.name)

    /** The swatch for a hex as a 0xAARRGGBB value, for drawing. */
    fun argb(hex: String): Long = 0xFF000000L or hex.removePrefix("#").toLong(16)

    /** True when dark text would be hard to read on this colour (for the name on the swatch). */
    fun isDark(hex: String): Boolean {
        val v = hex.removePrefix("#").toLong(16)
        val r = (v shr 16) and 0xFF
        val g = (v shr 8) and 0xFF
        val b = v and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000 < 140
    }

    /** Words read from the end: "Bluish Black" is black, "Pearl Arctic White" is white. */
    fun guess(name: String): String? {
        val words = name.lowercase().split(' ', '-', '/', ',').filter { it.isNotEmpty() }
        for (w in words.asReversed()) WORDS[w]?.let { return it }
        return null
    }

    private val WORDS = mapOf(
        "white" to "#F2F2EE", "pearl" to "#EDEBE4", "ivory" to "#F1EAD8",
        "silver" to "#C4C7CA", "grey" to "#6E7275", "gray" to "#6E7275", "graphite" to "#4A4D50", "titanium" to "#8A8D8F",
        "black" to "#1B1C1E", "blue" to "#2D5DA8", "navy" to "#1F2E4D", "teal" to "#1F6F78",
        "red" to "#B3202A", "maroon" to "#6B1E24", "orange" to "#E2682A", "yellow" to "#E8C22E",
        "gold" to "#B8975A", "bronze" to "#8C6A43", "copper" to "#9C5A3C", "brown" to "#6B4B36", "beige" to "#CDBB99",
        "green" to "#3F6B47", "olive" to "#6B6B3A", "purple" to "#5B3A75", "violet" to "#5B3A75",
    )
}
