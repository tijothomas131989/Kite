package app.kite.probe.domain.usecase

import java.util.Locale
import kotlin.math.abs

/** Plain words for terrain numbers from the world core (D58), for the Map page. */
object TerrainWords {
    /** Below this a road or the ground reads as flat: the ground grid is only good to about half a percent. */
    const val FLAT_PERCENT = 0.5f

    /** Grade of the road ahead: "flat", "4.2% uphill", "3.0% downhill". */
    fun grade(percent: Float): String = when {
        abs(percent) < FLAT_PERCENT -> "flat"
        percent > 0 -> "${one(percent)}% uphill"
        else -> "${one(-percent)}% downhill"
    }

    /** Ground slope where the car stands: "flat ground", "6.5%, falls toward SW". */
    fun slope(percent: Float, downhillDeg: Float): String =
        if (percent < FLAT_PERCENT) "flat ground" else "${one(percent)}%, falls toward ${HeadingRules.name16(downhillDeg)}"

    private fun one(v: Float) = String.format(Locale.ROOT, "%.1f", v)
}
