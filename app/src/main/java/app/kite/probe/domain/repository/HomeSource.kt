package app.kite.probe.domain.repository

import app.kite.probe.domain.model.HomeInputs
import kotlinx.coroutines.flow.Flow

/** The live readings Home needs, as one stream (plan 3.1). */
interface HomeSource {
    val inputs: Flow<HomeInputs>
}
