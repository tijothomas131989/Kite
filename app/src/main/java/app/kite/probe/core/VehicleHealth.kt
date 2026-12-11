package app.kite.probe.core

/** How soon a problem needs attention. */
enum class Severity(val label: String) {
    STOP("Stop safely"),
    SOON("Fix soon"),
    WATCH("Keep an eye on it"),
    INFO("For the mechanic"),
}

data class CodeInfo(
    val code: String,
    /** Engine and gearbox, chassis, body or network. */
    val area: String,
    /** Same meaning on every car (generic) or the maker's own. */
    val generic: Boolean,
    /** The system, from the code's digits. */
    val system: String,
    /** Plain words; null when the code is not in Kite's list. */
    val meaning: String?,
    val severity: Severity,
    /** First things a mechanic usually checks, cheapest first. */
    val checks: List<String>,
)

/**
 * Explains OBD-II fault codes offline, in plain words (D38). The wording is
 * Kite's own, not copied from SAE J2012 or any code database. Codes not in
 * the list still get their area and system from the digits.
 */
object FaultCodes {
    private data class Entry(val meaning: String, val severity: Severity, val checks: List<String>)

    private val misfireChecks = listOf("Spark plug and ignition coil of that cylinder", "Injector and its connector", "Compression test if it stays")

    private val known: Map<String, Entry> = buildMap {
        put("P0300", Entry("Engine misfiring: several cylinders, at random.", Severity.SOON, listOf("Spark plugs and coils", "Air leaks in the intake", "Fuel pressure and injectors")))
        for (n in 1..8) put("P030$n", Entry("Cylinder $n is misfiring.", Severity.SOON, misfireChecks))
        put("P0171", Entry("Engine running lean (too much air, too little fuel), bank 1.", Severity.SOON, listOf("Vacuum or intake air leak", "Dirty air-flow (MAF) sensor", "Weak fuel pump or blocked fuel filter")))
        put("P0174", Entry("Engine running lean, bank 2.", Severity.SOON, listOf("Vacuum or intake air leak", "Dirty air-flow (MAF) sensor", "Fuel pressure")))
        put("P0172", Entry("Engine running rich (too much fuel), bank 1.", Severity.SOON, listOf("Dirty air filter", "Leaking injector", "Oxygen sensor")))
        put("P0175", Entry("Engine running rich, bank 2.", Severity.SOON, listOf("Dirty air filter", "Leaking injector", "Oxygen sensor")))
        put("P0420", Entry("Catalytic converter not cleaning exhaust well enough, bank 1.", Severity.WATCH, listOf("Exhaust leak before the sensor", "Rear oxygen sensor", "The converter itself (costly: check the cheap things first)")))
        put("P0430", Entry("Catalytic converter not cleaning exhaust well enough, bank 2.", Severity.WATCH, listOf("Exhaust leak", "Rear oxygen sensor", "The converter itself")))
        put("P0440", Entry("Fuel vapour system fault.", Severity.WATCH, listOf("Fuel cap closed and sealing", "Vapour hoses", "Purge valve")))
        put("P0442", Entry("Small leak in the fuel vapour system.", Severity.WATCH, listOf("Fuel cap seal", "Cracked vapour hose", "Purge valve")))
        put("P0455", Entry("Large leak in the fuel vapour system.", Severity.WATCH, listOf("Fuel cap missing or loose", "Disconnected vapour hose", "Purge valve")))
        put("P0456", Entry("Very small leak in the fuel vapour system.", Severity.WATCH, listOf("Fuel cap seal", "Vapour hoses")))
        put("P0128", Entry("Engine takes too long to warm up: thermostat probably stuck open.", Severity.WATCH, listOf("Thermostat", "Coolant temperature sensor", "Coolant level")))
        put("P0115", Entry("Coolant temperature sensor circuit fault.", Severity.SOON, listOf("Sensor connector", "The sensor", "Wiring")))
        put("P0116", Entry("Coolant temperature reading does not make sense.", Severity.SOON, listOf("Coolant level", "Thermostat", "The sensor")))
        put("P0117", Entry("Coolant temperature sensor reads too low (circuit).", Severity.SOON, listOf("Sensor and connector", "Wiring short")))
        put("P0118", Entry("Coolant temperature sensor reads too high (circuit).", Severity.SOON, listOf("Sensor connector unplugged", "Broken wire", "The sensor")))
        put("P0217", Entry("Engine overheating.", Severity.STOP, listOf("Stop and let it cool. Do not open a hot radiator cap", "Coolant level and leaks", "Radiator fan and thermostat")))
        put("P0101", Entry("Air-flow (MAF) sensor reading out of range.", Severity.SOON, listOf("Dirty MAF sensor (cleaning spray)", "Air filter and intake leaks", "The sensor")))
        put("P0102", Entry("Air-flow (MAF) sensor signal too low.", Severity.SOON, listOf("Connector", "Wiring", "The sensor")))
        put("P0103", Entry("Air-flow (MAF) sensor signal too high.", Severity.SOON, listOf("Connector", "Wiring", "The sensor")))
        put("P0106", Entry("Manifold pressure (MAP) sensor reading out of range.", Severity.SOON, listOf("Vacuum hose to the sensor", "Intake leak", "The sensor")))
        put("P0107", Entry("Manifold pressure (MAP) sensor signal too low.", Severity.SOON, listOf("Connector", "Wiring", "The sensor")))
        put("P0108", Entry("Manifold pressure (MAP) sensor signal too high.", Severity.SOON, listOf("Connector", "Wiring", "The sensor")))
        put("P0112", Entry("Intake air temperature sensor reads too low (circuit).", Severity.WATCH, listOf("Connector", "The sensor")))
        put("P0113", Entry("Intake air temperature sensor reads too high (circuit).", Severity.WATCH, listOf("Connector unplugged", "The sensor")))
        put("P0121", Entry("Throttle position sensor reading does not make sense.", Severity.SOON, listOf("Throttle body clean", "Connector", "The sensor")))
        put("P0122", Entry("Throttle position sensor signal too low.", Severity.SOON, listOf("Connector", "Wiring", "Throttle body")))
        put("P0123", Entry("Throttle position sensor signal too high.", Severity.SOON, listOf("Connector", "Wiring", "Throttle body")))
        put("P0130", Entry("Front oxygen sensor circuit fault, bank 1.", Severity.WATCH, listOf("Connector", "Exhaust leak", "The sensor")))
        put("P0133", Entry("Front oxygen sensor slow to respond, bank 1.", Severity.WATCH, listOf("The sensor (ageing)", "Exhaust leak")))
        put("P0135", Entry("Front oxygen sensor heater fault, bank 1.", Severity.WATCH, listOf("Fuse", "Connector", "The sensor")))
        put("P0141", Entry("Rear oxygen sensor heater fault, bank 1.", Severity.WATCH, listOf("Fuse", "Connector", "The sensor")))
        put("P0325", Entry("Knock sensor circuit fault.", Severity.WATCH, listOf("Connector", "Wiring", "The sensor")))
        put("P0335", Entry("Crankshaft position sensor fault. The engine may cut out or not start.", Severity.SOON, listOf("Connector", "The sensor", "Wiring")))
        put("P0340", Entry("Camshaft position sensor fault. Starting may be hard.", Severity.SOON, listOf("Connector", "The sensor", "Timing belt or chain")))
        put("P0400", Entry("Exhaust gas recirculation (EGR) flow fault.", Severity.WATCH, listOf("EGR valve carbon build-up", "EGR passages")))
        put("P0401", Entry("Too little exhaust gas recirculation (EGR) flow.", Severity.WATCH, listOf("Blocked EGR valve or passages", "EGR vacuum hose")))
        put("P0500", Entry("Vehicle speed sensor fault: speedometer may be wrong.", Severity.SOON, listOf("Connector", "The sensor", "ABS wheel sensors on some cars")))
        put("P0505", Entry("Idle speed control fault.", Severity.WATCH, listOf("Clean the throttle body", "Idle control valve", "Intake air leak")))
        put("P0506", Entry("Idle speed lower than expected.", Severity.WATCH, listOf("Clean the throttle body", "Air filter")))
        put("P0507", Entry("Idle speed higher than expected.", Severity.WATCH, listOf("Intake air leak", "Clean the throttle body")))
        put("P0562", Entry("Battery voltage too low for the engine computer.", Severity.SOON, listOf("Battery health test", "Alternator and belt", "Battery terminals tight and clean")))
        put("P0563", Entry("Battery voltage too high.", Severity.SOON, listOf("Alternator regulator", "Battery terminals")))
        put("P0520", Entry("Oil pressure sensor circuit fault.", Severity.SOON, listOf("Check the oil level first", "Sensor connector", "The sensor")))
        put("P0524", Entry("Engine oil pressure too low.", Severity.STOP, listOf("Stop the engine. Check the oil level", "Oil leak", "Oil pump: do not drive until checked")))
        put("P0600", Entry("Engine computer communication fault.", Severity.SOON, listOf("Battery and earth connections", "Wiring to the computer")))
        put("P0700", Entry("The gearbox computer has found a fault (it stores its own code).", Severity.SOON, listOf("Gearbox fluid level", "Read the gearbox computer's code at a workshop")))
        put("P0715", Entry("Gearbox input speed sensor fault.", Severity.SOON, listOf("Connector", "The sensor", "Gearbox fluid")))
        put("P0741", Entry("Torque converter lock-up not working: fuel use may rise.", Severity.SOON, listOf("Gearbox fluid level and condition", "Lock-up solenoid")))
        put("U0100", Entry("Lost contact with the engine computer.", Severity.SOON, listOf("Battery voltage", "Network wiring and connectors", "Engine computer fuse")))
        put("U0101", Entry("Lost contact with the gearbox computer.", Severity.SOON, listOf("Battery voltage", "Network wiring", "Gearbox computer fuse")))
        put("U0121", Entry("Lost contact with the ABS computer.", Severity.SOON, listOf("ABS fuse", "Network wiring")))
    }

    fun area(letter: Char): String = when (letter) {
        'P' -> "Engine and gearbox"
        'C' -> "Chassis: brakes, steering, suspension"
        'B' -> "Body: airbags, lights, locks, comfort"
        'U' -> "Network between the car's computers"
        else -> "Unknown"
    }

    /** Generic codes mean the same on every car; the others are the maker's own. */
    fun isGeneric(code: String): Boolean {
        val l = code[0]
        val d = code[1]
        return d == '0' || (l == 'P' && d == '2') || (l == 'P' && d == '3' && code[2] in '4'..'9')
    }

    fun system(code: String): String {
        if (code[0] != 'P') return area(code[0])
        return when (code[2]) {
            '0' -> "Fuel and air metering, emissions"
            '1', '2' -> "Fuel and air metering"
            '3' -> "Ignition and misfire"
            '4' -> "Emission controls (EGR, catalyst, fuel vapour)"
            '5' -> "Speed control, idle and inputs"
            '6' -> "Engine computer and outputs"
            '7', '8', '9' -> "Gearbox"
            'A' -> "Hybrid system"
            else -> "Engine"
        }
    }

    private val shape = Regex("^[PCBU][0-3][0-9A-F]{3}$")

    fun explain(raw: String): CodeInfo? {
        val code = raw.trim().uppercase()
        if (!shape.matches(code)) return null
        val e = known[code]
        val generic = isGeneric(code)
        val severity = e?.severity ?: when (code[0]) {
            'U' -> Severity.SOON
            'C' -> Severity.SOON
            else -> Severity.INFO
        }
        val checks = e?.checks ?: listOf(if (generic) "Ask a mechanic to read it with a scan tool" else "Ask a workshop for this maker: the meaning is the maker's own")
        return CodeInfo(code, area(code[0]), generic, system(code), e?.meaning, severity, checks)
    }

    /** Number of codes Kite explains in words (for the about text). */
    val knownCount: Int get() = known.size
}

data class Monitor(val name: String, val complete: Boolean)

/**
 * Readiness monitors from Mode 01 PID 01 (allowed by the read-only list).
 * Each is a self-test the engine computer runs while driving. Incomplete
 * monitors after a short drive are normal; many incomplete ones on a used
 * car can mean the codes were cleared recently.
 */
object Readiness {
    private val continuous = listOf("Misfire", "Fuel system", "Engine parts")
    private val spark = listOf("Catalyst", "Heated catalyst", "Fuel vapour", "Secondary air", "A/C refrigerant", "Oxygen sensor", "Oxygen sensor heater", "EGR")
    private val diesel = listOf("NMHC catalyst", "NOx after-treatment", "", "Boost pressure", "", "Exhaust gas sensor", "Particulate filter", "EGR / VVT")

    fun decode(a: Int, b: Int, c: Int, d: Int): List<Monitor> {
        val out = ArrayList<Monitor>()
        for (i in 0..2) if (b and (1 shl i) != 0) out += Monitor(continuous[i], b and (1 shl (i + 4)) == 0)
        val names = if (b and 0x08 != 0) diesel else spark
        for (i in 0..7) if (c and (1 shl i) != 0 && names[i].isNotEmpty()) out += Monitor(names[i], d and (1 shl i) == 0)
        return out
    }
}

enum class Verdict(val title: String, val detail: String) {
    STOP("Stop", "Stop safely and get help before driving on."),
    FIX_SOON("Fix soon", "Safe to drive gently to a workshop. Book a check soon."),
    WATCH("Watch", "Fine to drive. Have it looked at at the next service."),
    OK("All good", "No fault codes and no warnings."),
    UNKNOWN("Not known yet", "Connect the OBD adapter with the engine running."),
}

object HealthVerdict {
    /**
     * Overall verdict from what the car reports. [connected] false gives
     * UNKNOWN. Overheating or a STOP code gives STOP.
     */
    fun compute(connected: Boolean, mil: Boolean?, codes: List<CodeInfo>, coolantHot: Boolean, batteryBad: Boolean): Verdict = when {
        !connected -> Verdict.UNKNOWN
        coolantHot || codes.any { it.severity == Severity.STOP } -> Verdict.STOP
        mil == true || batteryBad || codes.any { it.severity == Severity.SOON } -> Verdict.FIX_SOON
        codes.isNotEmpty() -> Verdict.WATCH
        else -> Verdict.OK
    }

    /** Plain text to share with a mechanic, on WhatsApp or with an AI app. The user sends it. */
    fun shareText(car: String, verdict: Verdict, codes: List<CodeInfo>, monitors: List<Monitor>, readings: List<Pair<String, String>>): String = buildString {
        append("Kite car health: ").append(car).append('\n')
        append("Verdict: ").append(verdict.title).append(". ").append(verdict.detail).append("\n\n")
        if (codes.isEmpty()) append("Fault codes: none stored.\n") else {
            append("Fault codes:\n")
            for (c in codes) {
                append("- ").append(c.code).append(" (").append(c.area).append(if (c.generic) ", generic" else ", maker's own").append("): ")
                append(c.meaning ?: c.system).append(". ").append(c.severity.label).append(".\n")
            }
        }
        if (monitors.isNotEmpty()) {
            append("\nReadiness: ").append(monitors.count { it.complete }).append(" of ").append(monitors.size).append(" self-tests complete")
            monitors.filterNot { it.complete }.takeIf { it.isNotEmpty() }?.let { append(" (not yet: ").append(it.joinToString { m -> m.name }).append(")") }
            append(".\n")
        }
        if (readings.isNotEmpty()) {
            append("\nReadings: ").append(readings.joinToString { "${it.first} ${it.second}" }).append(".\n")
        }
        append("\nFrom Kite, read-only OBD. Guidance only, not a mechanic's diagnosis.")
    }
}
