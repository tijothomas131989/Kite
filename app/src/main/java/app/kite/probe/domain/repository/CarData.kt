package app.kite.probe.domain.repository

import app.kite.probe.domain.model.CatalogueCar
import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.RtoList

/**
 * Kite's offline car lists (plan 4.4, D63): the car catalogue and the RTO codes.
 * Implemented in the data layer from small asset files; read once, then cached.
 * A missing or damaged file gives an empty list, never a crash.
 *
 * The owner can add or update cars through "Ask Gemini" (D64). Those are kept in
 * the app's own files, go into backups, and sit on top of Kite's list.
 */
interface CarData {
    /** Kite's list with the owner's own cars on top. */
    suspend fun catalogue(): CarCatalogue
    suspend fun rtoList(): RtoList

    /** Adds the car, or replaces the owner's entry with the same brand, model and variant. */
    suspend fun saveUserCar(car: CatalogueCar)

    suspend fun removeUserCar(id: String)
}
