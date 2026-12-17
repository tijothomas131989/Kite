package app.kite.probe.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import app.kite.probe.domain.model.MapArea
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.usecase.MapDownloadPlan
import app.kite.probe.location.MapDownloads
import app.kite.probe.location.MapStore
import app.kite.probe.trip.Drive
import kotlinx.coroutines.launch

/**
 * Settings → Maps (D57, docs/MAP-PLAN.md M2). Play build: areas to download on
 * Wi-Fi, with their layers and sizes, progress, stop and delete. Both builds:
 * load a map file from the phone's storage. Nothing here works while moving.
 */
@Composable
fun MapsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val moving = Drive.isMoving()
    LaunchedEffect(Unit) { MapStore.ensureLoaded(context) }
    var stored by remember { mutableStateOf(0L) }
    LaunchedEffect(MapDownloads.local) { stored = MapDownloads.storedBytes(context) }
    Page(title = "Maps", onBack = onBack) {
        item {
            if (moving) PlainText("Park to change maps. The map itself keeps working.")
            val pack = MapStore.pack
            SectionTitle("Map in use")
            PlainText(
                when {
                    pack == null -> MapStore.status
                    MapStore.imported -> "${pack.name} (from a file)"
                    MapStore.tiles.isNotEmpty() -> "Downloaded map around the car: ${MapStore.tiles.size} tiles"
                    else -> "${pack.name} (built into this app)"
                },
            )
        }
        if (MapDownloads.enabled) {
            item { DownloadSection(moving, stored) }
        }
        item { MapFileRow(moving) }
        item { LayersSection(moving) }
    }
}

@Composable
private fun LayersSection(moving: Boolean) {
    val context = LocalContext.current
    val c = MapDownloads.catalog
    SectionTitle("Layers")
    PlainText(
        "Map and ground height (always): roads, buildings, rivers, land and places from OpenStreetMap; ground height " +
            "from Copernicus on a 30 m grid. Hills, slopes, the hill shading and the road grade come from it.",
        muted = true,
    )
    if (MapDownloads.enabled) {
        LayerSwitch(
            MapLayer.SATELLITE,
            "From Copernicus Sentinel-2, 10 m: fields, rivers, main roads and town blocks show; single houses do not. " +
                "Cloud-free, made from the dry-season pictures of several years.",
            c, moving,
        ) { MapDownloads.setLayer(context, MapLayer.SATELLITE, it) }
        LayerSwitch(
            MapLayer.LAND_COVER,
            "From ESA WorldCover, 10 m: trees, paddy and crops, built-up land, water. Colours the ground where the map " +
                "has no land use, and later the 3D world.",
            c, moving,
        ) { MapDownloads.setLayer(context, MapLayer.LAND_COVER, it) }
        PlainText("Switching a layer off deletes its files. Switching it on: tap Download on the area.", muted = true)
    }
    PlainText(
        "Road widths and building heights that the map does not give are estimates, and are marked as such.",
        muted = true,
    )
}

@Composable
private fun LayerSwitch(layer: MapLayer, about: String, c: MapCatalog?, moving: Boolean, onChange: (Boolean) -> Unit) {
    val size = c?.let { cat -> cat.areas.sumOf { MapDownloadPlan.layerBytes(cat, it, layer) } } ?: 0L
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(layer.label + if (size > 0) " · ${mb(size)} for all areas" else "", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(about, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = layer in MapDownloads.layers, enabled = !moving, onCheckedChange = onChange)
    }
}

@Composable
private fun DownloadSection(moving: Boolean, stored: Long) {
    val context = LocalContext.current
    val c = MapDownloads.catalog
    SectionTitle("Download maps")
    PlainText(
        "Maps download on Wi-Fi only, from Kite's page on GitHub. GitHub sees the address of your Wi-Fi and which " +
            "map parts are fetched, like any website. Kite sends nothing else.",
        muted = true,
    )
    if (c == null) {
        BigButton(if (MapDownloads.checking) "Checking…" else "Show maps to download (Wi-Fi)", enabled = !moving && !MapDownloads.checking) {
            MapDownloads.refresh(context)
        }
    } else {
        c.areas.forEach { area -> AreaCard(c, area, moving) }
        val pending = MapDownloads.pending.size
        if (pending > 0) {
            val total = MapDownloads.totalBytes
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("Downloading: $pending part${if (pending == 1) "" else "s"} left · ${mb(MapDownloads.doneBytes)} of ${mb(total)}", fontSize = 15.sp)
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (MapDownloads.doneBytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                Text("It goes on when Kite is closed, and waits while there is no Wi-Fi.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { MapDownloads.stop(context) }) { Text("Stop downloading") }
        }
        OutlinedButton(enabled = !moving && !MapDownloads.checking, onClick = { MapDownloads.refresh(context) }) {
            Text(if (MapDownloads.checking) "Checking…" else "Check for updates")
        }
        PlainText("Map data from ${c.osm.take(10).ifEmpty { c.built.take(10) }} · ${mb(stored)} on this device", muted = true)
    }
    if (MapDownloads.message.isNotEmpty()) PlainText(MapDownloads.message)
}

@Composable
private fun AreaCard(c: MapCatalog, area: MapArea, moving: Boolean) {
    val context = LocalContext.current
    val local = MapDownloads.local
    val layers = MapDownloads.layers
    val need = MapDownloadPlan.needed(c, area, layers, local)
    val have = MapDownloadPlan.present(area, local)
    val busy = MapDownloads.pending.values.any { f -> area.tiles.any { f.startsWith(it) } }
    val update = need.any { it.file in local }
    val size = MapDownloadPlan.areaBytes(c, area, layers)
    val state = when {
        busy -> "Downloading…"
        have == 0 -> "Not downloaded · ${mb(size)}"
        need.isEmpty() -> "Downloaded · ${mb(size)}"
        update -> "Update available · ${mb(MapDownloadPlan.bytes(need))}"
        else -> "Partly downloaded · ${mb(MapDownloadPlan.bytes(need))} to go"
    }
    val layerNames = MapLayer.entries.filter { it == MapLayer.MAP || it in layers }
        .filter { l -> l == MapLayer.MAP || MapDownloadPlan.layerBytes(c, area, l) > 0 }
        .joinToString(" + ") { if (it == MapLayer.MAP) "Map + Height" else it.label }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(area.name, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (area.note.isNotEmpty()) Text(area.note, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("${area.tiles.size} parts of about 11 × 11 km · $layerNames", fontSize = 14.sp)
        Text(state, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (need.isNotEmpty() && !busy) {
                OutlinedButton(enabled = !moving, onClick = { MapDownloads.download(context, area.id) }) {
                    Text(if (have == 0) "Download" else if (update) "Update" else "Download the rest")
                }
            }
            if (have > 0 || busy) {
                OutlinedButton(enabled = !moving, onClick = { MapDownloads.delete(context, area.id) }) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun MapFileRow(moving: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { message = MapStore.import(context, uri) }
    }
    SectionTitle("Map file")
    PlainText("A .kmap file from the phone's storage, for example one made for another area. It is used instead of the downloads.", muted = true)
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
        ) { Text("Load a map file") }
        if (MapStore.imported) {
            OutlinedButton(enabled = !moving, onClick = { MapStore.useBuiltIn(context); message = "" }) {
                Text(if (MapDownloads.enabled) "Use downloaded maps" else "Built-in map")
            }
        }
    }
    if (message.isNotEmpty()) PlainText(message)
}

private fun mb(bytes: Long): String = when {
    bytes <= 0 -> "0 MB"
    bytes < 100_000 -> "0.1 MB"
    bytes < 10_000_000 -> "${(bytes / 100_000) / 10.0} MB"
    else -> "${(bytes / 1e6).toInt()} MB"
}
