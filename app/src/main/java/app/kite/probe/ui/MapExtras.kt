package app.kite.probe.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.usecase.Along
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.location.MapStore
import kotlinx.coroutines.delay

/** Demo car speed on the real map: 40 km/h. */
internal const val DEMO_MPS = 11.1f

/**
 * Demo mode on the real map: the demo car drives up and down the longest main
 * road through the middle of the map file, so the screenshots and the field helper see a real street.
 * Null when not in demo mode or before the map is ready.
 */
@Composable
internal fun rememberMapDemo(pack: MapPack?, demo: Boolean): CarOnMap? {
    if (pack == null || !demo) return null
    val roads = pack.roads
    val road = remember(pack) { Along.longestNearCentre(roads, roads.cls, RoadClass.SECONDARY, 600f) }
    if (road < 0) return null
    val length = remember(pack, road) { Along.lengthM(roads, road) }
    var dist by remember(pack, road) { mutableFloatStateOf(length * 0.3f) }
    LaunchedEffect(pack, road) {
        while (true) {
            delay(200)
            dist += DEMO_MPS * 0.2f
        }
    }
    val out = remember { FloatArray(2) }
    val t = if (length > 0f) dist % (2 * length) else 0f
    val back = t > length
    val heading = Along.at(roads, road, if (back) 2 * length - t else t, out)
    return CarOnMap(out[0], out[1], if (back) HeadingRules.norm(heading + 180f) else heading)
}

/** Which map is loaded, its credits and the layer switches. Downloads and map files: Settings → Maps (D57). */
@Composable
internal fun MapFileSection(
    pack: MapPack?,
    /** Downloaded tiles on the device (D91). */
    tilesOnDevice: Int,
    buildings: Boolean,
    onBuildings: (Boolean) -> Unit,
    terrain: Boolean,
    onTerrain: (Boolean) -> Unit,
    /** Null when the tiles on screen have no satellite pictures. */
    satellite: Boolean?,
    onSatellite: (Boolean) -> Unit,
    /** Opens Settings → Maps (D82). */
    onMaps: () -> Unit = {},
) {
    val p = LocalPalette.current
    Column(Modifier.padding(start = 8.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Offline map", fontSize = 13.sp, color = p.muted.c())
        Text(
            "The whole world's outline is always there. Every map you download or load fits in its own place on it, " +
                "so districts side by side read as one map.",
            fontSize = 13.sp, color = p.muted.c(),
        )
        if (pack == null) {
            Text(MapStore.status, fontSize = 15.sp)
        } else {
            Text(
                if (tilesOnDevice > 0) "Downloaded maps · $tilesOnDevice tiles (about ${tilesOnDevice * 120} km²)" else pack.name,
                fontSize = 20.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                if (tilesOnDevice > 0) "Around the car now: ${pack.roads.count} roads · ${pack.buildings.count} buildings · built ${pack.built.take(10)}"
                else "${pack.roads.count} roads · ${pack.buildings.count} buildings · ${pack.places.count} places · " +
                    "built ${pack.built.take(10)}${if (MapStore.imported) " · from a file" else ""}",
                fontSize = 13.sp, color = p.muted.c(),
            )
            if (satellite != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Satellite view (Sentinel-2, 10 m)", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = satellite, onCheckedChange = onSatellite)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Buildings", fontSize = 15.sp, modifier = Modifier.weight(1f))
                Switch(checked = buildings, onCheckedChange = onBuildings)
            }
            if (pack.ground != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Hills (terrain shading)", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Switch(checked = terrain, onCheckedChange = onTerrain)
                }
            }
            Text(
                "Road widths and building heights not in the map are estimates. Ground height is the surface " +
                    "model (about 30 m grid), not the road itself.",
                fontSize = 12.sp, color = p.muted.c(),
            )
            Text(pack.sources, fontSize = 11.sp, color = p.muted.c())
        }
        androidx.compose.material3.OutlinedButton(onClick = onMaps, modifier = Modifier.padding(top = 4.dp)) {
            androidx.compose.material3.Icon(KiteIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Download maps", Modifier.padding(start = 6.dp))
        }
    }
}
