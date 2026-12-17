package app.kite.probe.data.map

import app.kite.probe.domain.model.MapArea
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapFile
import app.kite.probe.domain.model.MapTile
import app.kite.probe.domain.usecase.TileGrid
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Reads `catalog.json` written by tools/map/build_tiles.py (D57). Throws [IOException] on a bad file. */
object CatalogParser {
    const val FORMAT = 1
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): MapCatalog {
        val dto = try {
            json.decodeFromString(CatalogDto.serializer(), text)
        } catch (e: Exception) {
            throw IOException("Not a Kite map list (${e.message?.take(80)})")
        }
        if (dto.format > FORMAT) throw IOException("This map list needs a newer Kite (format ${dto.format})")
        val tiles = dto.tiles.filter { (id, t) -> TileGrid.parse(id) != null && good(t.map, "$id.kmap") }
            .mapValues { (id, t) ->
                MapTile(
                    t.s, t.w, t.n, t.e, t.map.toFile(),
                    satellite = t.sat?.takeIf { good(it, "$id.sat.webp") }?.toFile(),
                    landCover = t.landcover?.takeIf { good(it, "$id.klc") }?.toFile(),
                )
            }
        val areas = dto.areas.map { a ->
            val ids = a.tiles.filter { it in tiles }
            MapArea(a.id, a.name, a.note, ids, ids.sumOf { tiles.getValue(it).map.bytes })
        }.filter { it.tiles.isNotEmpty() }
        return MapCatalog(dto.format, dto.built, dto.osm, dto.credits, areas, tiles)
    }

    /** A file entry is used only with the expected name, a sane size and a real SHA-256. */
    private fun good(f: FileDto, name: String) =
        f.file == name && f.bytes in 1L..200_000_000L && f.sha256.length == 64 && f.sha256.all { it in "0123456789abcdef" }

    private fun FileDto.toFile() = MapFile(file, bytes, sha256)

    @Serializable
    private class CatalogDto(
        val format: Int,
        val built: String = "",
        val osm: String = "",
        val credits: List<String> = emptyList(),
        val areas: List<AreaDto> = emptyList(),
        val tiles: Map<String, TileDto> = emptyMap(),
    )

    @Serializable
    private class AreaDto(val id: String, val name: String, val note: String = "", val tiles: List<String> = emptyList())

    @Serializable
    private class TileDto(
        val s: Double,
        val w: Double,
        val n: Double,
        val e: Double,
        val map: FileDto,
        val sat: FileDto? = null,
        val landcover: FileDto? = null,
    )

    @Serializable
    private class FileDto(val file: String, val bytes: Long, val sha256: String)
}
