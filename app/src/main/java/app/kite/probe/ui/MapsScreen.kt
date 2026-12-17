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
import androidx.compose.material3.Button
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
 * Settings → Maps (D57, D67; docs/MAP-PLAN.md M2). Play build: each district with one
 * Download button; downloads run on Wi-Fi only and wait in Android's queue until there
 * is Wi-Fi. Layers, updates and storage sit under "More options". The field-test build
 * never goes online (rule 1): it keeps the built-in town and a map file from storage.
 * Nothing here works while moving.
 */
@Composable
fun MapsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val moving = Drive.isMoving()
    LaunchedEffect(Unit) {
        MapStore.ensureLoaded(context)
        MapDownloads.autoCheck(context)
    }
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
            item { DownloadSection(moving) }
            item { MoreOptions(moving, stored) }
        } else {
            item {
                SectionTitle("Download maps")
                PlainText("This test app never goes online, so it cannot download maps. Map downloads are in the Play app, Kite.", muted = true)
            }
            item { MapFileRow(moving) }
            item { LayersSection(moving) }
        }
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
private fun DownloadSection(moving: Boolean) {
    val context = LocalContext.current
    val c = MapDownloads.catalog
    SectionTitle("Download maps")
    PlainText("Tap Download. Maps come over Wi-Fi only. Without Wi-Fi they wait, and start by themselves when this device joins Wi-Fi.", muted = true)
    if (c == null) {
        PlainText(if (MapDownloads.checking) "Getting the list of maps…" else "Connect to Wi-Fi to see the maps.")
        if (!MapDownloads.checking) OutlinedButton(enabled = !moving, onClick = { MapDownloads.refresh(context) }) { Text("Look again") }
    } else {
        c.areas.forEach { area -> AreaRow(c, area, moving) }
        if (MapDownloads.waitingForWifi) {
            PlainText("Waiting for Wi-Fi. The download starts by itself when this device joins Wi-Fi, even with Kite closed.")
        } else if (MapDownloads.pending.isNotEmpty()) {
            val total = MapDownloads.totalBytes
            Column(Modifier.padding(vertical = 6.dp)) {
                Text("Downloading: ${mb(MapDownloads.doneBytes)} of ${mb(total)}", fontSize = 15.sp)
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (MapDownloads.doneBytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
        }
    }
    if (MapDownloads.message.isNotEmpty() && !MapDownloads.waitingForWifi) PlainText(MapDownloads.message)
}

/** One district: its name, one line of state, and one button (owner, 17 Dec 2026). */
@Composable
private fun AreaRow(c: MapCatalog, area: MapArea, moving: Boolean) {
    val context = LocalContext.current
    val local = MapDownloads.local
    val layers = MapDownloads.layers
    val need = MapDownloadPlan.needed(c, area, layers, local)
    val have = MapDownloadPlan.present(area, local)
    val busy = MapDownloads.pending.values.any { f -> area.tiles.any { f.startsWith(it) } }
    val update = need.any { it.file in local }
    val size = MapDownloadPlan.areaBytes(c, area, layers)
    val state = when {
        busy && MapDownloads.waitingForWifi -> "Waiting for Wi-Fi"
        busy -> "Downloading…"
        have == 0 -> mb(size)
        need.isEmpty() -> "Downloaded · ${mb(size)}"
        update -> "Update ready · ${mb(MapDownloadPlan.bytes(need))}"
        else -> "${mb(MapDownloadPlan.bytes(need))} still to download"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(area.name, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text(state, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            busy -> Unit
            need.isNotEmpty() -> Button(enabled = !moving, onClick = { MapDownloads.download(context, area.id) }) {
                Text(if (have == 0) "Download" else if (update) "Update" else "Download the rest")
            }
            else -> OutlinedButton(enabled = !moving, onClick = { MapDownloads.delete(context, area.id) }) { Text("Delete") }
        }
    }
}

/** Everything else, folded away: layers, updates, stop, storage and where the maps come from. */
@Composable
private fun MoreOptions(moving: Boolean, stored: Long) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(if (open) "Fewer options" else "More options")
    }
    if (!open) return
    val c = MapDownloads.catalog
    LayersSection(moving)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        OutlinedButton(enabled = !moving && !MapDownloads.checking, onClick = { MapDownloads.refresh(context) }) {
            Text(if (MapDownloads.checking) "Checking…" else "Check for updates")
        }
        if (MapDownloads.pending.isNotEmpty()) OutlinedButton(onClick = { MapDownloads.stop(context) }) { Text("Stop downloading") }
    }
    c?.let { PlainText("Map data from ${it.osm.take(10).ifEmpty { it.built.take(10) }} · ${mb(stored)} on this device", muted = true) }
    PlainText(
        "Maps come from Kite's page on GitHub. GitHub sees the address of your Wi-Fi and which map parts are fetched, " +
            "like any website. Kite sends nothing else.",
        muted = true,
    )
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
