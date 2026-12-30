package app.kite.probe.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.DownloadState
import app.kite.probe.domain.model.MapDistrict
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.QueueItem
import app.kite.probe.domain.usecase.MapDistricts
import app.kite.probe.domain.usecase.MapQueue
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.MapDownloads
import app.kite.probe.location.MapStore
import app.kite.probe.profile.ProfileStore
import app.kite.probe.trip.Drive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings → Maps (D57, D69; docs/MAP-PLAN.md M2). Play build: every district of India,
 * by state, like the profile's state and district lists (owner, 18 Dec 2026). Tap Download
 * and the district joins Kite's download queue: it downloads over Wi-Fi by itself, even
 * with Kite closed, and can be paused, resumed or cancelled. The field-test build never
 * goes online (rule 1): it keeps the built-in town and a map file from storage. Nothing
 * here works while moving.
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
    LaunchedEffect(MapDownloads.installed) { stored = MapDownloads.storedBytes(context) }
    // Wi-Fi comes and goes: look again every few seconds while the page is open.
    LaunchedEffect(Unit) {
        while (true) {
            MapDownloads.refreshWifi(context)
            delay(4000)
        }
    }
    val c = MapDownloads.catalog
    val queue = MapDownloads.queue
    val installed = MapDownloads.installed
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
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
        // Field-test build (D82): Kite itself never goes online, so the browser downloads and Kite loads the file.
        if (MapDownloads.viaBrowser) item { BrowserSteps(moving) }
        // Phones (a SIM slot) may also use mobile data (D83). The car tablet has no SIM: Wi-Fi only, no switch.
        if (MapDownloads.enabled && MapDownloads.hasMobileData(context)) item { MobileDataSwitch(moving) }
        item { YourDistrict(moving) }
        if (queue.isNotEmpty()) {
            item { QueueHeader(queue, moving) }
            items(queue, key = { "q-" + it.id }) { q -> QueueRow(q, moving) }
        }
        if (installed.isNotEmpty() && c != null) {
            item {
                SectionTitle("On this device")
                val updates = MapDownloads.updates().filter { u -> queue.none { it.id == u.id } }
                if (updates.isNotEmpty() && MapDownloads.enabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlainText("${updates.size} update${if (updates.size == 1) "" else "s"} ready · ${mb(updates.sumOf { it.file.bytes })}")
                        TextButton(enabled = !moving, onClick = { MapDownloads.download(context, updates) }) { Text("Update all") }
                    }
                }
            }
            val mine = installed.keys.mapNotNull { c.district(it) }.sortedBy { it.name }
            items(mine, key = { "i-" + it.id }) { d -> DistrictRow(d, moving, showState = true) }
        }
        item {
            SectionTitle("All of India")
            if (c == null || c.states.isEmpty()) {
                PlainText(
                    when {
                        MapDownloads.checking -> "Getting the list of maps…"
                        c != null && c.states.isEmpty() -> "The maps of India are being prepared. Look again later."
                        else -> "Connect to Wi-Fi to see the maps."
                    },
                )
                if (!MapDownloads.checking && MapDownloads.enabled) OutlinedButton(enabled = !moving, onClick = { MapDownloads.refresh(context) }) { Text("Look again") }
            } else {
                PlainText("Pick a state, then a district. One district is about 5 to 60 MB.", muted = true)
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it.take(40) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("Find a district") },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                )
            }
        }
        if (c != null && c.states.isNotEmpty()) {
            if (search.trim().length >= 2) {
                val hits = MapDistricts.search(c, search)
                if (hits.isEmpty()) item { PlainText("No district called \"${search.trim()}\"", muted = true) }
                items(hits, key = { "s-" + it.id }) { d -> DistrictRow(d, moving, showState = true) }
            } else {
                c.states.forEach { st ->
                    item(key = "st-" + st.code) {
                        val have = st.districts.count { it.id in installed }
                        StateRow(st.name, st.districts.size, have, st.bytes, open == st.code) { open = if (open == st.code) null else st.code }
                    }
                    if (open == st.code) {
                        val missing = st.districts.filter { it.id !in installed && queue.none { q -> q.id == it.id } }
                        if (missing.size > 1 && MapDownloads.enabled) {
                            item(key = "all-" + st.code) {
                                TextButton(enabled = !moving, onClick = { MapDownloads.download(context, missing) }) {
                                    Text("Download all ${missing.size} districts · ${mb(missing.sumOf { it.file.bytes })}")
                                }
                            }
                        }
                        items(st.districts, key = { "d-" + it.id }) { d -> DistrictRow(d, moving, showState = false) }
                    }
                }
            }
        }
        if (MapDownloads.enabled) {
            item { MoreOptions(moving, stored) }
        } else {
            item { MapFileRow(moving) }
            item { LayersSection(moving) }
        }
    }
}

/**
 * The field-test build's two steps (D82): Download opens the district file in the browser
 * (Kite has no internet permission, rule 1), then "Load the downloaded map" picks that file.
 * Kite checks it against its list before using it.
 */
@Composable
private fun BrowserSteps(moving: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            message = "Checking and unpacking the map…"
            scope.launch {
                message = MapDownloads.installFile(context, uri)
                busy = false
            }
        }
    }
    SectionTitle("Download a map")
    PlainText("1. Tap Download next to your district. The browser downloads the map file (Wi-Fi is best).")
    PlainText("2. When it has finished, tap the button below and pick the file (for example kl-kottayam.zip in Downloads).")
    Button(
        enabled = !moving && !busy,
        onClick = { pick.launchSafely(context, arrayOf("application/zip", "application/octet-stream", "*/*")) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) { Text(if (busy) "Loading…" else "Load the downloaded map") }
    if (message.isNotEmpty()) PlainText(message)
    PlainText(
        "This test app never goes online itself. The browser fetches the file from Kite's page on GitHub. " +
            "The Play app (Kite without the TEST tag) downloads by itself on Wi-Fi.",
        muted = true,
    )
}

/** Opens a district file in the browser (field-test build, D82). */
private fun openInBrowser(context: android.content.Context, d: MapDistrict) {
    safeStart(context, android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(d.url)), "a web browser")
}

/** Wi-Fi only (default) or also mobile data, on devices with a SIM slot (D83). */
@Composable
private fun MobileDataSwitch(moving: Boolean) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Also use mobile data", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (MapDownloads.mobileData) "Maps download on Wi-Fi or mobile data. A district is about 5 to 60 MB of your data plan."
                else "Off: maps download on Wi-Fi only.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = MapDownloads.mobileData, enabled = !moving, onCheckedChange = { MapDownloads.setMobileData(context, it) })
    }
}

/** The profile's district (or the one the car is in) with one Download button. */
@Composable
private fun YourDistrict(moving: Boolean) {
    val c = MapDownloads.catalog ?: return
    if (c.states.isEmpty()) return
    val me = ProfileStore.profile
    val fix = GpsMonitor.fix
    val fromProfile = MapDistricts.find(c, me.state, me.district)
    val here = fix?.let { MapDistricts.at(c, it.latitude, it.longitude).firstOrNull() }
    val picks = listOfNotNull(fromProfile, here).distinctBy { it.id }
    SectionTitle(if (picks.size > 1) "Your district and where you are" else "Your district")
    if (picks.isEmpty()) {
        PlainText("Add your district in Settings → My profile, and Kite shows its map here. Or pick it below.", muted = true)
        return
    }
    picks.forEach { DistrictRow(it, moving, showState = true, big = true) }
    if (MapDownloads.message.isNotEmpty()) PlainText(MapDownloads.message)
}

@Composable
private fun QueueHeader(queue: List<QueueItem>, moving: Boolean) {
    val context = LocalContext.current
    val anyActive = queue.any { !it.paused }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            SectionTitle("Downloads (${queue.size})")
            Text(
                when {
                    MapDownloads.running != null -> if (MapDownloads.onWifi(context)) "Downloading on Wi-Fi" else "Downloading over mobile data"
                    !anyActive -> "All paused"
                    !MapDownloads.wifi && MapDownloads.mobileData -> "Waiting for an internet connection. Starts by itself, even with Kite closed."
                    !MapDownloads.wifi -> "Waiting for Wi-Fi. Starts by itself, even with Kite closed."
                    else -> "Starting…"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (anyActive) {
            TextButton(enabled = !moving, onClick = { MapDownloads.pauseAll(context) }) { Text("Pause all") }
        } else {
            TextButton(enabled = !moving, onClick = { MapDownloads.resumeAll(context) }) { Text("Resume all") }
        }
    }
}

/** One district in the queue: progress, and Pause or Resume, and Cancel. */
@Composable
private fun QueueRow(q: QueueItem, moving: Boolean) {
    val context = LocalContext.current
    val isRunning = MapDownloads.running == q.id
    val done = if (isRunning) MapDownloads.runningDone else q.done
    val state = MapQueue.state(q, MapDownloads.running, MapDownloads.wifi)
    val line = when {
        isRunning && MapDownloads.runningStep.isNotEmpty() -> MapDownloads.runningStep + "…"
        state == DownloadState.FAILED -> "Failed: ${q.error ?: "unknown"}" + if (q.failures >= MapQueue.MAX_FAILURES) ". Tap Resume to try again." else ". Will try again."
        state == DownloadState.WAITING_WIFI && MapDownloads.mobileData -> "Waiting for a connection"
        else -> state.label
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(q.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$line · ${mb(done)} of ${mb(q.bytes)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(
                progress = { if (q.bytes > 0) (done.toFloat() / q.bytes).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
            )
        }
        if (q.paused || state == DownloadState.FAILED) {
            RowIcon(Icons.Filled.PlayArrow, "Resume ${q.name}", !moving) { MapDownloads.resume(context, q.id) }
        } else {
            RowIcon(KiteIcons.Pause, "Pause ${q.name}", !moving) { MapDownloads.pause(context, q.id) }
        }
        RowIcon(Icons.Filled.Close, "Cancel ${q.name}", !moving) { MapDownloads.cancel(context, q.id) }
    }
}

@Composable
private fun RowIcon(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(enabled = enabled, onClick = onClick) { Icon(icon, contentDescription = description) }
}

@Composable
private fun StateRow(name: String, districts: Int, have: Int, bytes: Long, open: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 17.sp, fontWeight = if (open) FontWeight.Bold else FontWeight.Medium)
            Text(
                "$districts district${if (districts == 1) "" else "s"} · ${mb(bytes)}" + if (have > 0) " · $have on this device" else "",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(if (open) KiteIcons.ExpandLess else KiteIcons.ExpandMore, contentDescription = if (open) "Close $name" else "Open $name")
    }
}

/** One district: name, size or state, and the one button that fits (Download, Update or Delete). */
@Composable
private fun DistrictRow(d: MapDistrict, moving: Boolean, showState: Boolean, big: Boolean = false) {
    val context = LocalContext.current
    val have = MapDownloads.installed[d.id]
    val queued = MapDownloads.queue.firstOrNull { it.id == d.id }
    val update = MapQueue.needsUpdate(d, have, MapDownloads.layers)
    var asking by remember { mutableStateOf(false) }
    val stateName = if (showState) MapDownloads.catalog?.state(d.stateCode)?.name else null
    val line = buildString {
        if (stateName != null) append(stateName).append(" · ")
        append(mb(d.file.bytes))
        when {
            queued != null -> append(" · ").append(MapQueue.state(queued, MapDownloads.running, MapDownloads.wifi).label.lowercase())
            have != null && update -> append(" · update ready")
            have != null -> append(" · on this device")
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(start = 14.dp, end = 6.dp, top = if (big) 12.dp else 6.dp, bottom = if (big) 12.dp else 6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(d.name, fontSize = if (big) 19.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            queued != null -> Unit
            have == null -> Button(enabled = !moving, onClick = { if (MapDownloads.viaBrowser) openInBrowser(context, d) else MapDownloads.download(context, listOf(d)) }) {
                Icon(KiteIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Download", Modifier.padding(start = 6.dp))
            }
            update -> Button(enabled = !moving, onClick = { if (MapDownloads.viaBrowser) openInBrowser(context, d) else MapDownloads.download(context, listOf(d)) }) { Text("Update") }
            else -> RowIcon(Icons.Filled.Delete, "Delete ${d.name}", !moving) { asking = true }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Delete ${d.name}?") },
            text = { Text("Its map leaves this device. Parts that another downloaded district uses stay.") },
            confirmButton = { TextButton(onClick = { asking = false; MapDownloads.delete(context, d.id) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Keep") } },
        )
    }
}

@Composable
private fun LayersSection(moving: Boolean) {
    val context = LocalContext.current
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
                "Only some districts have it so far (Kottayam, Kochi).",
            moving,
        ) { MapDownloads.setLayer(context, MapLayer.SATELLITE, it) }
        LayerSwitch(
            MapLayer.LAND_COVER,
            "From ESA WorldCover, 10 m: trees, paddy and crops, built-up land, water. Colours the ground where the map " +
                "has no land use, and later the 3D world. Same districts as the satellite pictures.",
            moving,
        ) { MapDownloads.setLayer(context, MapLayer.LAND_COVER, it) }
        PlainText("Switching a layer off deletes its files. Switching it on downloads the districts that have it again.", muted = true)
    }
    PlainText(
        "Road widths and building heights that the map does not give are estimates, and are marked as such.",
        muted = true,
    )
}

@Composable
private fun LayerSwitch(layer: MapLayer, about: String, moving: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(layer.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(about, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = layer in MapDownloads.layers, enabled = !moving, onCheckedChange = onChange)
    }
}

/** Everything else, folded away: layers, updates, storage and where the maps come from. */
@Composable
private fun MoreOptions(moving: Boolean, stored: Long) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var askAll by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(if (open) "Fewer options" else "More options")
    }
    if (!open) return
    val c = MapDownloads.catalog
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Keep maps up to date", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("New versions of your districts download by themselves on Wi-Fi.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = MapDownloads.autoUpdate, enabled = !moving, onCheckedChange = { MapDownloads.setAutoUpdate(context, it) })
    }
    LayersSection(moving)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        OutlinedButton(enabled = !moving && !MapDownloads.checking, onClick = { MapDownloads.refresh(context) }) {
            Text(if (MapDownloads.checking) "Checking…" else "Check for updates")
        }
        if (stored > 0) OutlinedButton(enabled = !moving, onClick = { askAll = true }) { Text("Delete all maps") }
    }
    c?.let { PlainText("Map data from ${it.osm.take(10).ifEmpty { it.built.take(10) }} · ${mb(stored)} on this device", muted = true) }
    if (MapDownloads.looseTiles > 0) {
        PlainText("${MapDownloads.looseTiles} map parts from an older Kite are still here. Delete all maps clears them.", muted = true)
    }
    if (MapDownloads.message.isNotEmpty()) PlainText(MapDownloads.message)
    PlainText(
        "Maps come from Kite's page on GitHub. GitHub sees the address of your Wi-Fi and which districts are fetched, " +
            "like any website. Kite sends nothing else.",
        muted = true,
    )
    if (askAll) {
        AlertDialog(
            onDismissRequest = { askAll = false },
            title = { Text("Delete all maps?") },
            text = { Text("Every downloaded district leaves this device and the download queue is emptied. You can download them again on Wi-Fi.") },
            confirmButton = { TextButton(onClick = { askAll = false; MapDownloads.deleteAll(context) }) { Text("Delete all") } },
            dismissButton = { TextButton(onClick = { askAll = false }) { Text("Keep") } },
        )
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
