package app.kite.probe.trip

import kotlinx.serialization.Serializable

/**
 * What the owner tells Kite about the car: things OBD-II cannot report.
 * Stored on the device only (car_profile.json in the app's private files).
 */
@Serializable
data class CarProfile(
    val name: String = "My car",
    /** Registration number as typed, for example "KL 05 AB 1234" (plan 4.4). Never in reports. */
    val plate: String? = null,
    /** Make, model, variant and year as the owner typed them (plan 4.5 adds a picker). */
    val make: String? = null,
    val model: String? = null,
    val variant: String? = null,
    val year: Int? = null,
    /** The catalogue entry picked or matched (plan 4.5, D63), for example "IN_MARUTI_SUZUKI_SWIFT_...". */
    val catalogueId: String? = null,
    /** The car's paint colour, picked from the maker's colours (D64), and its screen colour "#RRGGBB". */
    val colourName: String? = null,
    val colourHex: String? = null,
    /** petrol, diesel, cng, lpg */
    val fuelType: String = "petrol",
    val tankLitres: Double = 35.0,
    /** Engine size, used to estimate air flow on cars with no MAF sensor. */
    val displacementLitres: Double = 1.2,
    val volumetricEfficiency: Double = 0.85,
    val redlineRpm: Int = 6000,
    /** Highest engine speed a real car (never the demo) reported over OBD (plan 4.5). */
    val highestRpmSeen: Double = 0.0,
    /** Used for range until the current trip is long enough to measure. */
    val typicalKmPerLitre: Double = 15.0,
    /** Odometer reading the owner typed in, and Kite's own distance counter at that moment. */
    val odometerKm: Double? = null,
    val odometerSetAtAppKm: Double = 0.0,
    /** Every km Kite has measured since install (OBD speed, or GPS when there is no OBD). */
    val appDistanceKm: Double = 0.0,
    val engineHours: Double = 0.0,
    val lastOilChangeKm: Double? = null,
    /** ISO date, for example "2026-11-02". */
    val lastOilChangeDate: String? = null,
    val oilIntervalKm: Double = 10_000.0,
    val oilIntervalMonths: Int = 12,
)
