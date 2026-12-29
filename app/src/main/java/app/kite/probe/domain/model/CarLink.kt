package app.kite.probe.domain.model

/** What this device is for the family link (D157): the screen in the car, or a phone. */
enum class DeviceRole(val label: String) { CAR("Car screen"), PHONE("My phone") }

/** What is known about the device, to guess its [DeviceRole] before the owner says. */
data class DeviceFacts(
    val hasTelephony: Boolean,
    /** True when the screen is taller than wide the way the device was built to be held. */
    val naturalPortrait: Boolean,
    val smallestWidthDp: Int,
    val isTelevision: Boolean,
)

/**
 * The car's details as a phone sends them to the car screen (D157). Only what
 * describes the car: no odometer, trips, papers or places.
 */
data class CarShare(
    val name: String,
    val make: String?,
    val model: String?,
    val variant: String?,
    val year: Int?,
    val plate: String?,
    val colourName: String?,
    /** "#RRGGBB". */
    val colourHex: String?,
    val fuelType: String,
    val tankLitres: Double,
    val displacementLitres: Double,
    val redlineRpm: Int,
    val typicalKmPerLitre: Double,
    val catalogueId: String?,
    /** The phone's own catalogue entry (added with Gemini), so the car screen has the same facts. */
    val ownCar: CatalogueCar? = null,
)
