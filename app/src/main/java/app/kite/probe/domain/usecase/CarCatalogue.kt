package app.kite.probe.domain.usecase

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

    companion object {
        val EMPTY = CarCatalogue(emptyList())

        /** Reads catalogue.tsv (header row first). Bad lines are skipped, never a crash. */
        fun parse(text: String): CarCatalogue {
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

        /** "Kottayam RTO", "Pala SRTO, Kottayam district", "Thiruvananthapuram (KSRTC)". */
        fun describe(o: RtoOffice): String {
            val kind = o.type.takeIf { it in TYPES && !o.office.contains(it) }?.let { " $it" } ?: ""
            val district = o.district.takeIf { it.isNotEmpty() && !o.office.contains(it, ignoreCase = true) }?.let { ", $it district" } ?: ""
            val note = o.note.takeIf { it.isNotEmpty() }?.let { ". $it" } ?: ""
            return "${o.office}$kind$district$note"
        }
    }
}
