package app.kite.probe.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.usecase.Along
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.location.MapStore
import app.kite.probe.trip.Drive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Demo car speed on the real map: 40 km/h. */
private const val DEMO_MPS = 11.1f

/**
 * Demo mode on the real map: the demo car drives up and down the longest main
 * road through the middle of the map file, so the screenshots and the field helper see a real street.
 * Null when not in demo mode or before the map is ready.
 */
@Composable
internal fun rememberMapDemo(draw: MapDraw?, demo: Boolean): CarOnMap? {
    if (draw == null || !demo) return null
    val roads = draw.pack.roads
    val road = remember(draw) { Along.longestNearCentre(roads, roads.cls, RoadClass.SECONDARY, 600f) }
    if (road < 0) return null
    val length = remember(draw, road) { Along.lengthM(roads, road) }
    var dist by remember(draw, road) { mutableFloatStateOf(length * 0.3f) }
    LaunchedEffect(draw, road) {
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

/** Which map is loaded, its credits, layer switches, and loading a map file from the phone's storage. */
@Composable
internal fun MapFileSection(
    pack: MapPack?,
    buildings: Boolean,
    onBuildings: (Boolean) -> Unit,
    terrain: Boolean,
    onTerrain: (Boolean) -> Unit,
) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    val moving = Drive.isMoving()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { message = MapStore.import(context, uri) }
    }
    Column(Modifier.padding(start = 8.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Offline map", fontSize = 13.sp, color = p.muted.c())
        if (pack == null) {
            Text(MapStore.status, fontSize = 15.sp)
        } else {
            Text(pack.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "${pack.roads.count} roads · ${pack.buildings.count} buildings · ${pack.places.count} places · " +
                    "built ${pack.built.take(10)}${if (MapStore.imported) " · from a file" else ""}",
                fontSize = 13.sp, color = p.muted.c(),
            )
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !moving,
                onClick = {
                    try {
                        pick.launch(arrayOf("application/octet-stream", "application/gzip", "*/*"))
                    } catch (e: ActivityNotFoundException) {
                        message = "This device has no file picker"
                    }
                },
            ) { Text(if (moving) "Park to load a map file" else "Load a map file") }
            if (MapStore.imported && !moving) {
                OutlinedButton(onClick = { MapStore.useBuiltIn(context); message = "" }) { Text("Built-in map") }
            }
        }
        if (message.isNotEmpty()) Text(message, fontSize = 14.sp)
    }
}
