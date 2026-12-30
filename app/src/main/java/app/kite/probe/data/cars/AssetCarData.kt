package app.kite.probe.data.cars

import android.content.Context
import android.util.AtomicFile
import app.kite.probe.domain.model.CatalogueCar
import app.kite.probe.domain.repository.CarData
import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.RtoList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Reads assets/cars (plan 4.4, D63) off the main thread, once each, and keeps the
 * owner's own cars (D64) in [USER_FILE] in the app's private files.
 */
class AssetCarData(context: Context) : CarData {
    private val assets = context.applicationContext.assets
    private val userFile = File(context.applicationContext.filesDir, USER_FILE)
    private val lock = Mutex()

    @Volatile private var shipped: CarCatalogue? = null

    @Volatile private var user: List<CatalogueCar>? = null

    @Volatile private var rto: RtoList? = null

    override suspend fun catalogue(): CarCatalogue = withContext(Dispatchers.IO) {
        val s = shipped ?: CarCatalogue.parse(read("catalogue.tsv")).also { shipped = it }
        s.withUserCars(userCars())
    }

    override suspend fun rtoList(): RtoList =
        rto ?: withContext(Dispatchers.IO) { RtoList.parse(read("rto.tsv")) }.also { rto = it }

    override suspend fun saveUserCar(car: CatalogueCar) = change { list ->
        val key = CarCatalogue.sameCarKey(car)
        list.filter { it.id != car.id && CarCatalogue.sameCarKey(it) != key } + car
    }

    override suspend fun removeUserCar(id: String) = change { list -> list.filter { it.id != id } }

    private suspend fun change(edit: (List<CatalogueCar>) -> List<CatalogueCar>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val next = edit(userCars())
            val f = AtomicFile(userFile)
            val out = f.startWrite()
            try {
                out.write(CarCatalogue.toTsv(next).toByteArray(Charsets.UTF_8))
                f.finishWrite(out)
            } catch (e: IOException) {
                f.failWrite(out)
                throw e
            }
            user = next
        }
    }

    private fun userCars(): List<CatalogueCar> = user ?: try {
        if (userFile.exists()) CarCatalogue.parse(userFile.readText(), addedByUser = true).cars else emptyList()
    } catch (e: IOException) {
        emptyList()
    }.also { user = it }

    private fun read(name: String): String = try {
        assets.open("cars/$name").use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: IOException) {
        ""
    }

    companion object {
        /** The owner's own cars, in the catalogue file format. In backups (BackupScope). */
        const val USER_FILE = "user_cars.tsv"
    }
}
