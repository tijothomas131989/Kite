package app.kite.probe.data.map

import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapDistrict
import app.kite.probe.domain.model.MapFile
import app.kite.probe.domain.model.MapState
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Reads `catalog.json` written by tools/map/build_india.py (D69): states, and in each its
 * districts, one ZIP each. Throws [IOException] on a bad file. A list in the old format 1
 * (single tiles, D57) reads as an empty list: the app then asks for the new one.
 */
object CatalogParser {
    const val FORMAT = 2
    /** Map files come only from this project's GitHub Releases (D57). */
    const val URL_PREFIX = "https://github.com/tijothomas131989/Kite/releases/download/"
    private val json = Json { ignoreUnknownKeys = true }
    private val ID = Regex("[a-z0-9]+(-[a-z0-9]+)*")

    fun parse(text: String): MapCatalog {
        val dto = try {
            json.decodeFromString(CatalogDto.serializer(), text)
        } catch (e: Exception) {
            throw IOException("Not a Kite map list (${e.message?.take(80)})")
        }
        if (dto.format > FORMAT) throw IOException("This map list needs a newer Kite (format ${dto.format})")
        if (dto.format < FORMAT) return MapCatalog(dto.format, dto.built, dto.osm, dto.credits, emptyList())
        val seen = HashSet<String>()
        val states = dto.states.map { s ->
            val ds = s.districts.filter { good(it) && seen.add(it.id) }.map { d ->
                MapDistrict(
                    d.id, d.name, s.code, d.s, d.w, d.n, d.e, d.tiles,
                    MapFile(d.file, d.bytes, d.sha256), d.url, d.sat,
                )
            }.sortedBy { it.name.lowercase() }
            MapState(s.code, s.name, ds)
        }.filter { it.districts.isNotEmpty() }.distinctBy { it.code }.sortedBy { it.name.lowercase() }
        return MapCatalog(dto.format, dto.built, dto.osm, dto.credits, states)
    }

    /** A district is used only with a safe id, its own file name, a sane size, a real SHA-256 and our address. */
    private fun good(d: DistrictDto) =
        ID.matches(d.id) && d.id.length <= 60 && d.file == d.id + ".zip" &&
            d.bytes in 1L..2_000_000_000L && d.sha256.length == 64 && d.sha256.all { it in "0123456789abcdef" } &&
            d.url.startsWith(URL_PREFIX) && d.url.endsWith("/" + d.file) && d.tiles > 0 &&
            d.s < d.n && d.w < d.e

    @Serializable
    private class CatalogDto(
        val format: Int,
        val built: String = "",
        val osm: String = "",
        val credits: List<String> = emptyList(),
        val states: List<StateDto> = emptyList(),
    )

    @Serializable
    private class StateDto(val code: String, val name: String, val districts: List<DistrictDto> = emptyList())

    @Serializable
    private class DistrictDto(
        val id: String,
        val name: String,
        val s: Double,
        val w: Double,
        val n: Double,
        val e: Double,
        val tiles: Int,
        val url: String,
        val file: String,
        val bytes: Long,
        val sha256: String,
        val sat: Int = 0,
    )
}
