package app.kite.probe.report

import kotlinx.serialization.json.Json

/** The one JSON setup for the report: nulls and defaults are always written. */
val ReportJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    prettyPrint = true
    prettyPrintIndent = "  "
}
