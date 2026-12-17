package app.kite.probe.domain.model

/**
 * One car variant from Kite's offline catalogue (plan 4.4, D63). Only values that
 * differ car to car are kept (docs/CAR-DATA.md); null means the list has no value.
 * [specYear] is the brochure year of the numbers, not the owner's car year.
 */
data class CatalogueCar(
    val id: String,
    val brand: String,
    val model: String,
    val variant: String,
    val body: String,
    val specYear: Int?,
    /** As the list writes it: Petrol, Diesel, Electric, "Petrol + CNG", "Petrol + Strong Hybrid". */
    val fuel: String,
    val gearbox: String,
    val drive: String,
    val seats: Int?,
    val lengthMm: Int?,
    val widthMm: Int?,
    val heightMm: Int?,
    val wheelbaseMm: Int?,
    val groundClearanceMm: Int?,
    val kerbKg: Int?,
    val turningRadiusM: Double?,
    val bootLitres: Int?,
    val tyreFront: String?,
    val tyreRear: String?,
    val tankLitres: Double?,
    val engineCc: Int?,
    val cylinders: Int?,
    val engineCode: String?,
    val powerPs: Double?,
    val torqueNm: Double?,
    /** The maker's claimed (ARAI) economy; km per kg for CNG cars. */
    val claimedKmpl: Double?,
    val batteryKwh: Double?,
    val evRangeKm: Int?,
    /** The maker's colours; often empty in Kite's list (docs/CAR-DATA.md), filled by "Ask Gemini". */
    val colours: List<CarColour> = emptyList(),
    /** True when the owner added or updated this car through "Ask Gemini" (D64). */
    val addedByUser: Boolean = false,
) {
    val electric: Boolean get() = fuel.startsWith("Electric", ignoreCase = true)
    val cng: Boolean get() = fuel.contains("CNG", ignoreCase = true)
    val name: String get() = "$brand $model $variant"
}

/** A paint colour: the maker's name and, when known, a close screen colour "#RRGGBB". */
data class CarColour(val name: String, val hex: String? = null)

/**
 * A regional transport office code, for example KL 05 Kottayam (plan 4.4, D63).
 * [state] is the Unicode CLDR state code used across the app (Telangana is TS).
 */
data class RtoOffice(
    /** Plate letters as the office uses them: KL, TG, TS, ... */
    val letters: String,
    val number: Int,
    /** A few Tamil Nadu unit offices add a letter, for example TN 15 M. Empty otherwise. */
    val suffix: String,
    val state: String,
    val district: String,
    val office: String,
    /** RTO, SRTO, ARTO, DTO, Unit Office, Special, ... as the list writes it. */
    val type: String,
    val note: String,
) {
    /** "KL 05", "TN 15M". */
    val code: String get() = "$letters ${number.toString().padStart(2, '0')}$suffix"
}
