package app.kite.probe.data.places

import android.content.Context
import app.kite.probe.domain.usecase.PlaceLists
import java.io.IOException

/** Reads the place lists shipped in assets/places (plan 4.3), once. */
object AssetPlaces {
    @Volatile private var cached: PlaceLists? = null

    /** Call off the main thread. A missing file gives empty lists, never a crash. */
    fun get(context: Context): PlaceLists {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val a = context.applicationContext.assets
            fun read(name: String): String? = try {
                a.open("places/$name").use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (e: IOException) {
                null
            }
            val lists = PlaceLists.parse(
                countries = read("countries.tsv").orEmpty(),
                states = read("states.tsv").orEmpty(),
                districts = read("in-districts.tsv"),
                pins = read("in-pins.tsv"),
                moreDistricts = read("in-districts-rto.tsv"),
            )
            cached = lists
            return lists
        }
    }
}
