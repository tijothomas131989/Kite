package app.kite.probe.trip

import app.kite.probe.report.CrossCheckApp
import app.kite.probe.report.CrossCheckCar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Plain-words differences between the app and the car's cluster. Pure Kotlin, unit tested. */
object CrossCheckMath {

    fun notes(app: CrossCheckApp, car: CrossCheckCar): String {
        val out = ArrayList<String>()
        car.speed?.let { cs ->
            app.speedObd?.let { out += "Speed OBD ${n(it)} vs car ${n(cs)} (${diff(it - cs, "km/h")}${pct(it, cs)})" }
            app.speedGps?.let { out += "Speed GPS ${n(it)} vs car ${n(cs)} (${diff(it - cs, "km/h")}${pct(it, cs)})" }
            if (app.speedObd == null && app.speedGps == null) out += "Speed: the app had no reading"
        }
        car.rpm?.let { cr ->
            out += app.rpm?.let { "RPM ${n(it)} vs car ${n(cr)} (${diff(it - cr, "rpm")})" } ?: "RPM: the app had no reading"
        }
        if (car.fuelBars != null && car.fuelBarsTotal != null && car.fuelBarsTotal > 0) {
            val carPct = car.fuelBars * 100.0 / car.fuelBarsTotal
            out += app.fuelPercent?.let {
                "Fuel app ${n(it)} % vs car ${car.fuelBars} of ${car.fuelBarsTotal} bars (about ${n(carPct)} %)"
            } ?: "Fuel: the car does not report its level over OBD"
        }
        car.coolantPosition?.let { pos ->
            val c = app.coolantC
            out += if (c == null) "Coolant: the app had no reading" else "Coolant app ${n(c)} °C, car needle $pos${coolantHint(c, pos)}"
        }
        return out.joinToString("\n")
    }

    private fun coolantHint(c: Double, pos: String): String = when {
        pos == "cold" && c >= 75 -> " (does not match: the engine is warm)"
        pos == "hot" && c < 100 -> " (does not match: below 100 °C)"
        pos == "middle" && (c < 70 || c > 110) -> " (does not match)"
        else -> ""
    }

    private fun n(v: Double) = v.roundToInt().toString()

    private fun diff(d: Double, unit: String): String {
        val r = d.roundToInt()
        return when {
            r == 0 -> "same"
            r > 0 -> "+$r $unit"
            else -> "$r $unit"
        }
    }

    private fun pct(app: Double, car: Double): String {
        if (abs(car) < 1) return ""
        val p = (app - car) / car * 100
        return String.format(Locale.ROOT, ", %+.0f %%", p)
    }
}
