package app.kite.probe.domain.usecase

import kotlin.math.pow

/**
 * Paints the car's studio pictures (D158): picture = base + paint × colour, in
 * linear light. The base was rendered with black paint and the paint layer is
 * what white paint adds, so any colour comes out as the renderer would draw it.
 */
object CarPaint {
    /** Silver, the colour until the owner picks one. */
    const val DEFAULT = 0xFFB8BEC6.toInt()

    fun argb(hex: String?): Int = hex?.let { CarColours.cleanHex(it) }?.let { CarColours.argb(it).toInt() } ?: DEFAULT

    private val toLinear = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    /** Linear 0..1 in 4096 steps back to 0..255. */
    private val toSrgb = IntArray(4096) { i ->
        val c = i / 4095f
        val s = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
        (s * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    /** Adds [paint] in [colour] onto [base], pixel by pixel, keeping base's transparency. */
    fun apply(base: IntArray, paint: IntArray, colour: Int) {
        val r = toLinear[(colour shr 16) and 255]
        val g = toLinear[(colour shr 8) and 255]
        val b = toLinear[colour and 255]
        for (i in base.indices) {
            val p = paint[i]
            if (p and 0xFFFFFF == 0) continue
            val s = base[i]
            val alpha = s and 0xFF000000.toInt()
            if (alpha == 0) continue
            base[i] = alpha or
                (mix((s shr 16) and 255, (p shr 16) and 255, r) shl 16) or
                (mix((s shr 8) and 255, (p shr 8) and 255, g) shl 8) or
                mix(s and 255, p and 255, b)
        }
    }

    private fun mix(base: Int, paint: Int, colour: Float): Int =
        toSrgb[((toLinear[base] + toLinear[paint] * colour) * 4095f + 0.5f).toInt().coerceAtMost(4095)]
}
