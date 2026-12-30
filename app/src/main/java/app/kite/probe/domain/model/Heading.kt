package app.kite.probe.domain.model

/** Where a heading came from, best first. Shown under the heading so nobody over-trusts it. */
enum class HeadingSource(val label: String, val trusted: Boolean) {
    GPS("GPS, while moving", true),
    TRACK("from the track", true),
    COMPASS("device compass, approximate", false),
    LAST("last known", false),
    DEMO("demo car", false),
}

/** The way the car points: 0 = north, 90 = east, clockwise. */
data class Heading(val degrees: Float, val source: HeadingSource)
