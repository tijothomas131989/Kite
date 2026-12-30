package app.kite.probe.domain.model

/** What a family device is (D71). The car tablet is the hub the others meet at. */
enum class DeviceKind(val label: String) {
    PHONE("Phone"),
    TABLET("Tablet"),
    CAR_TABLET("Car tablet"),
    TV("TV"),
}

/** One person in the family list: up to six (settled decision). Kept on this device. */
data class FamilyMember(val id: String, val name: String, val relation: String, val device: DeviceKind)
