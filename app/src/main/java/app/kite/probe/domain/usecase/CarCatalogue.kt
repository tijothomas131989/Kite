package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CarColour
import app.kite.probe.domain.model.CatalogueCar
import app.kite.probe.domain.model.RtoOffice
import kotlin.math.roundToInt

/**
 * Kite's offline car catalogue (plan 4.4, D63): brand → model → variant.
 * Built by tools/data/build_cars.py into assets/cars/catalogue.tsv.
 */
class CarCatalogue(val cars: List<CatalogueCar>) {
    private val byId = cars.associateBy { it.id }

    val isEmpty: Boolean get() = cars.isEmpty()

    fun brands(): List<String> = cars.map { it.brand }.distinct().sortedBy { it.lowercase() }

    fun models(brand: String): List<String> = cars.filter { it.brand == brand }.map { it.model }.distinct().sortedBy { it.lowercase() }

    fun variants(brand: String, model: String): List<CatalogueCar> =
        cars.filter { it.brand == brand && it.model == model }.sortedBy { it.variant.lowercase() }

    fun byId(id: String?): CatalogueCar? = id?.let { byId[it] }

    /**
     * The catalogue entry for what the owner typed, if it is clearly one variant:
     * "maruti" matches "Maruti Suzuki"; model and variant must match apart from
     * case, spaces and punctuation. Null when unsure.
     */
    fun find(make: String?, model: String?, variant: String?): CatalogueCar? {
        val mk = key(make)
        val md = key(model)
        if (mk.isEmpty() || md.isEmpty()) return null
        val same = cars.filter { c -> key(c.model) == md && key(c.brand).let { it.startsWith(mk) || mk.startsWith(it) } }
        if (same.size == 1) return same[0]
        val v = key(variant)
        if (v.isEmpty()) return null
        return same.filter { key(it.variant) == v }.singleOrNull()
    }

    /**
     * Kite's list with the owner's own entries on top (D64): an added car with the
     * same id, or the same brand, model and variant, replaces the shipped one.
     */
    fun withUserCars(user: List<CatalogueCar>): CarCatalogue {
        if (user.isEmpty()) return this
        val ids = user.map { it.id }.toSet()
        val keys = user.map { sameCarKey(it) }.toSet()
        return CarCatalogue(cars.filter { it.id !in ids && sameCarKey(it) !in keys } + user)
    }

    companion object {
        val EMPTY = CarCatalogue(emptyList())

        /** The month Kite's shipped list was compiled (D64); newer cars are added with "Ask Gemini". */
        const val LIST_UP_TO = "December 2026"

        /** The file columns, in order (tools/data/build_cars.py writes the same). */
        val COLUMNS = listOf(
            "id", "brand", "model", "variant", "body", "spec_year", "fuel", "gearbox", "drive", "seats",
            "length_mm", "width_mm", "height_mm", "wheelbase_mm", "ground_mm", "kerb_kg", "turning_m", "boot_l",
            "tyre_front", "tyre_rear", "tank_l", "engine_cc", "cylinders", "engine_code", "power_ps", "torque_nm",
            "kmpl", "battery_kwh", "ev_range_km", "colours",
        )

        /**
         * Gemini's answer laid over the entry already in the list (D64): values the
         * answer leaves out keep the old ones, and the id stays, so Car settings still
         * points at it. Without an old entry the answer is taken as it is.
         */
        fun update(old: CatalogueCar?, new: CatalogueCar): CatalogueCar {
            if (old == null) return new
            fun t(n: String, o: String) = n.ifBlank { o }
            return new.copy(
                id = old.id,
                body = t(new.body, old.body), fuel = t(new.fuel, old.fuel), gearbox = t(new.gearbox, old.gearbox), drive = t(new.drive, old.drive),
                specYear = new.specYear ?: old.specYear, seats = new.seats ?: old.seats,
                lengthMm = new.lengthMm ?: old.lengthMm, widthMm = new.widthMm ?: old.widthMm, heightMm = new.heightMm ?: old.heightMm,
                wheelbaseMm = new.wheelbaseMm ?: old.wheelbaseMm, groundClearanceMm = new.groundClearanceMm ?: old.groundClearanceMm,
                kerbKg = new.kerbKg ?: old.kerbKg, turningRadiusM = new.turningRadiusM ?: old.turningRadiusM, bootLitres = new.bootLitres ?: old.bootLitres,
                tyreFront = new.tyreFront ?: old.tyreFront, tyreRear = new.tyreRear ?: old.tyreRear,
                tankLitres = new.tankLitres ?: old.tankLitres, engineCc = new.engineCc ?: old.engineCc, cylinders = new.cylinders ?: old.cylinders,
                engineCode = new.engineCode ?: old.engineCode, powerPs = new.powerPs ?: old.powerPs, torqueNm = new.torqueNm ?: old.torqueNm,
                claimedKmpl = new.claimedKmpl ?: old.claimedKmpl, batteryKwh = new.batteryKwh ?: old.batteryKwh, evRangeKm = new.evRangeKm ?: old.evRangeKm,
                colours = new.colours.ifEmpty { old.colours },
                addedByUser = true,
            )
        }

        /** Brand + model + variant, ignoring case, spaces and punctuation. */
        fun sameCarKey(c: CatalogueCar): String = key(c.brand) + "|" + key(c.model) + "|" + key(c.variant)

        /** "Pearl White=#F2F2EE|Magma Grey" <-> colours. */
        fun coloursText(colours: List<CarColour>): String =
            colours.joinToString("|") { c -> clean(c.name).replace("|", "/").replace("=", "-") + (c.hex?.let { "=$it" } ?: "") }

        fun parseColours(text: String?): List<CarColour> =
            text.orEmpty().split('|').mapNotNull { part ->
                val name = part.substringBefore('=').trim()
                if (name.isEmpty()) null else CarColour(name, CarColours.cleanHex(part.substringAfter('=', "")))
            }

        /** Writes cars in the catalogue file format (header row first), for the owner's own list. */
        fun toTsv(cars: List<CatalogueCar>): String = buildString {
            append(COLUMNS.joinToString("\t")).append('\n')
            for (c in cars) {
                val v = listOf(
                    c.id, c.brand, c.model, c.variant, c.body, c.specYear, c.fuel, c.gearbox, c.drive, c.seats,
                    c.lengthMm, c.widthMm, c.heightMm, c.wheelbaseMm, c.groundClearanceMm, c.kerbKg, c.turningRadiusM, c.bootLitres,
                    c.tyreFront, c.tyreRear, c.tankLitres, c.engineCc, c.cylinders, c.engineCode, c.powerPs, c.torqueNm,
                    c.claimedKmpl, c.batteryKwh, c.evRangeKm, coloursText(c.colours),
                )
                append(v.joinToString("\t") { x -> when (x) { null -> ""; is Double -> num(x); else -> clean(x.toString()) } }).append('\n')
            }
        }

        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

        private fun num(d: Double) = if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()

        /** Reads catalogue.tsv (header row first). Bad lines are skipped, never a crash. */
        fun parse(text: String, addedByUser: Boolean = false): CarCatalogue {
            val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
            if (lines.isEmpty()) return EMPTY
            val head = lines[0].split('\t').map(String::trim)
            val at = head.withIndex().associate { it.value to it.index }
            val out = ArrayList<CatalogueCar>(lines.size)
            for (line in lines.drop(1)) {
                val f = line.split('\t')
                fun s(name: String): String? = at[name]?.let { f.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
                fun i(name: String): Int? = s(name)?.toDoubleOrNull()?.roundToInt()
                fun d(name: String): Double? = s(name)?.toDoubleOrNull()
                val id = s("id") ?: continue
                val brand = s("brand") ?: continue
                val model = s("model") ?: continue
                val variant = s("variant") ?: continue
                out += CatalogueCar(
                    id = id, brand = brand, model = model, variant = variant,
                    body = s("body").orEmpty(), specYear = i("spec_year"), fuel = s("fuel").orEmpty(),
                    gearbox = s("gearbox").orEmpty(), drive = s("drive").orEmpty(), seats = i("seats"),
                    lengthMm = i("length_mm"), widthMm = i("width_mm"), heightMm = i("height_mm"),
                    wheelbaseMm = i("wheelbase_mm"), groundClearanceMm = i("ground_mm"), kerbKg = i("kerb_kg"),
                    turningRadiusM = d("turning_m"), bootLitres = i("boot_l"),
                    tyreFront = s("tyre_front"), tyreRear = s("tyre_rear"),
                    tankLitres = d("tank_l"), engineCc = i("engine_cc"), cylinders = i("cylinders"),
                    engineCode = s("engine_code"), powerPs = d("power_ps"), torqueNm = d("torque_nm"),
                    claimedKmpl = d("kmpl"), batteryKwh = d("battery_kwh"), evRangeKm = i("ev_range_km"),
                    colours = parseColours(s("colours")), addedByUser = addedByUser,
                )
            }
            return CarCatalogue(out)
        }

        private fun key(s: String?): String = s.orEmpty().lowercase().filter { it.isLetterOrDigit() }
    }
}

/** What picking a catalogue car fills in on Car settings. Null fields are left as they are. */
data class CatalogueFillIn(
    val fuel: String?,
    val tankLitres: Double?,
    val engineLitres: Double?,
    val kmPerLitre: Double?,
    val filled: List<String>,
    val notes: List<String>,
)

/** Plan 4.5: from a catalogue car to Car settings values, with the same ranges as [AskAi]. */
object CatalogueFill {
    fun from(car: CatalogueCar): CatalogueFillIn {
        val notes = ArrayList<String>()
        if (car.electric) {
            notes += "Electric car: Kite's fuel, range and engine estimates are for engines, so those values stay as they are."
            return CatalogueFillIn(null, null, null, null, emptyList(), notes)
        }
        val fuel = when {
            car.cng -> "cng"
            car.fuel.startsWith("Diesel", ignoreCase = true) -> "diesel"
            car.fuel.startsWith("Petrol", ignoreCase = true) -> "petrol"
            else -> null
        }
        val tank = car.tankLitres?.takeIf { it in 20.0..120.0 }
        val engine = car.engineCc?.let { (it / 100.0).roundToInt() / 10.0 }?.takeIf { it in 0.6..7.0 }
        // A CNG car's claimed figure is km per kg, not per litre.
        val kmpl = car.claimedKmpl?.takeIf { it in 5.0..40.0 && !car.cng }
        if (car.cng) notes += "CNG: the tank is the petrol tank; the claimed economy is per kg, so it is not used."
        if (kmpl != null) notes += "Economy is the maker's claimed figure; real driving is usually 15–30 % lower."
        val filled = listOfNotNull(fuel?.let { "fuel" }, tank?.let { "tank" }, engine?.let { "engine size" }, kmpl?.let { "economy" })
        return CatalogueFillIn(fuel, tank, engine, kmpl, filled, notes)
    }
}

/** The RTO codes per state (plan 4.4, D63), from assets/cars/rto.tsv. */
class RtoList(val offices: List<RtoOffice>) {
    val isEmpty: Boolean get() = offices.isEmpty()

    fun officesOf(state: String?): List<RtoOffice> = offices.filter { it.state == state }

    /**
     * The offices of one district, for the RTO list in Car settings (D64). The profile's
     * district may come from India Post or this list, so spelling is compared loosely.
     */
    fun officesIn(state: String?, district: String?): List<RtoOffice> {
        val d = district.orEmpty().lowercase().filter { it.isLetterOrDigit() }
        if (state.isNullOrEmpty() || d.isEmpty()) return emptyList()
        return offices.filter { it.state == state && it.district.lowercase().filter { c -> c.isLetterOrDigit() } == d }
    }

    /**
     * The office a plate's code belongs to: KL 05 → Kottayam. Matches the plate's
     * letters first, then any code of the same state (old letters such as OR, TS).
     * A Tamil Nadu unit office with a letter (TN 15 M) wins when the series starts with it.
     */
    fun forPlate(plate: PlateCheck.State): RtoOffice? {
        val letters = plate.text.take(2)
        val same = offices.filter { it.number == plate.rto && (it.letters == letters || it.state == plate.state) }
        if (same.isEmpty()) return null
        val pool = same.filter { it.letters == letters }.ifEmpty { same }
        val first = plate.series.firstOrNull()?.toString()
        return pool.firstOrNull { first != null && it.suffix == first } ?: pool.firstOrNull { it.suffix.isEmpty() } ?: pool.first()
    }

    companion object {
        val EMPTY = RtoList(emptyList())
        private val CODE = Regex("^([A-Z]{2})([0-9]{2,3})([A-Z]?)$")
        private val TYPES = setOf("RTO", "SRTO", "ARTO", "DTO", "RTA", "RLA", "STA", "SDM")

        /** Reads rto.tsv: CODE STATE DISTRICT OFFICE TYPE NOTE. Bad lines are skipped. */
        fun parse(text: String): RtoList = RtoList(
            text.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
                val f = line.split('\t').map(String::trim)
                val m = CODE.matchEntire(f.getOrNull(0).orEmpty()) ?: return@mapNotNull null
                val (letters, num, suffix) = m.destructured
                val state = f.getOrNull(1).orEmpty()
                val office = f.getOrNull(3).orEmpty()
                if (state.isEmpty() || office.isEmpty()) return@mapNotNull null
                RtoOffice(letters, num.toInt(), suffix, state, f.getOrNull(2).orEmpty(), office, f.getOrNull(4).orEmpty(), f.getOrNull(5).orEmpty())
            }.toList(),
        )

        /**
         * The plate with this office's code in front: keeps the series and number
         * already typed ("KL 07 AB 1234" + KL 05 -> "KL 05 AB 1234"), else "KL 05 ".
         */
        fun plateWith(o: RtoOffice, typed: String): String {
            val c = Plates.check(typed) as? PlateCheck.State ?: return o.code + " "
            val series = c.series.removePrefix(o.suffix)
            return listOf(o.code, series, c.number.toString().padStart(4, '0')).filter { it.isNotEmpty() }.joinToString(" ")
        }

        /** "Kottayam RTO", "Pala SRTO, Kottayam district", "Thiruvananthapuram (KSRTC)". */
        fun describe(o: RtoOffice): String {
            val kind = o.type.takeIf { it in TYPES && !o.office.contains(it) }?.let { " $it" } ?: ""
            val district = o.district.takeIf { it.isNotEmpty() && !o.office.contains(it, ignoreCase = true) }?.let { ", $it district" } ?: ""
            val note = o.note.takeIf { it.isNotEmpty() }?.let { ". $it" } ?: ""
            return "${o.office}$kind$district$note"
        }
    }
}
