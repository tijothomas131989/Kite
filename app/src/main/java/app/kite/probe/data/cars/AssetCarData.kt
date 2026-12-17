package app.kite.probe.data.cars

import android.content.Context
import app.kite.probe.domain.repository.CarData
import app.kite.probe.domain.usecase.CarCatalogue
import app.kite.probe.domain.usecase.RtoList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Reads assets/cars (plan 4.4, D63) off the main thread, once each. */
class AssetCarData(context: Context) : CarData {
    private val assets = context.applicationContext.assets

    @Volatile private var catalogue: CarCatalogue? = null

    @Volatile private var rto: RtoList? = null

    override suspend fun catalogue(): CarCatalogue =
        catalogue ?: withContext(Dispatchers.IO) { CarCatalogue.parse(read("catalogue.tsv")) }.also { catalogue = it }

    override suspend fun rtoList(): RtoList =
        rto ?: withContext(Dispatchers.IO) { RtoList.parse(read("rto.tsv")) }.also { rto = it }

    private fun read(name: String): String = try {
        assets.open("cars/$name").use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: IOException) {
        ""
    }
}
