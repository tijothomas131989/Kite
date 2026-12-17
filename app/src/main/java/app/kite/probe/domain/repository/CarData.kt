package app.kite.probe.domain.repository

import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.RtoList

/**
 * Kite's offline car lists (plan 4.4, D63): the car catalogue and the RTO codes.
 * Implemented in the data layer from small asset files; read once, then cached.
 * A missing or damaged file gives an empty list, never a crash.
 */
interface CarData {
    suspend fun catalogue(): CarCatalogue
    suspend fun rtoList(): RtoList
}
