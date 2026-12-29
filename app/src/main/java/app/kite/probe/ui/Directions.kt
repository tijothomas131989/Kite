package app.kite.probe.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.PlaceKind
import app.kite.probe.domain.usecase.Found
import app.kite.probe.domain.usecase.Guidance
import app.kite.probe.domain.usecase.PlaceSearch
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.domain.usecase.TurnKind
import app.kite.probe.drive.Destination
import app.kite.probe.drive.Navigator
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.MapStore
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The next instruction, large enough to read at a glance. Stop is its only button. */
@Composable
fun NextTurnCard(
    modifier: Modifier = Modifier,
    /** On Home: words alone, no card behind them (D159). */
    bare: Boolean = false,
) {
    val p = LocalPalette.current
    val phase = Navigator.phase
    val warning = Navigator.warning
    if (phase == Navigator.Phase.OFF && warning == null) return
    Column(
        modifier.widthIn(max = 460.dp)
            .then(if (bare) Modifier else Modifier.background(p.card.c().copy(alpha = 0.94f), RoundedCornerShape(14.dp)))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        warning?.let { Text("⚠ $it", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = DashColors.warn) }
        if (phase == Navigator.Phase.OFF) return@Column
        val turn = Navigator.next
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.semantics {
                contentDescription = turn?.let { "${it.text} in ${Guidance.distanceText(Navigator.nextM)}" } ?: Navigator.message.orEmpty()
            },
        ) {
            if (phase == Navigator.Phase.GUIDING && turn != null) {
                Text(turn.kind.arrow, fontSize = 34.sp, color = p.accent.c())
                Column(Modifier.weight(1f, fill = false)) {
                    val near = if (turn.kind == TurnKind.ARRIVE) "${Navigator.destination?.name} · ${Guidance.distanceText(Navigator.nextM)}"
                    else "${Guidance.distanceText(Navigator.nextM)} · ${turn.text}"
                    Text(near, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${Guidance.distanceText(Navigator.remainingM)} · ${Guidance.timeText(Navigator.remainingS)} to go" +
                            (Navigator.message?.let { " · $it" } ?: ""),
                        fontSize = 13.sp, color = p.muted.c(), maxLines = 1,
                    )
                }
            } else {
                Text(Navigator.message ?: "Directions", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            }
            TextButton(onClick = { Navigator.stop() }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (phase == Navigator.Phase.GUIDING) "Stop" else "Close")
            }
        }
        if (Navigator.practice) Text("Practice drive: the car is not on this map", fontSize = 13.sp, color = DashColors.warn)
    }
}

/** A destination chosen on the map or in the list, asked once before the way is found. */
@Composable
fun DriveHereDialog(to: Destination, onDismiss: () -> Unit) {
    val context = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Drive here?") },
        text = { Text(to.name) },
        confirmButton = { TextButton(onClick = { Navigator.start(context, to); onDismiss() }) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

/** Choosing where to go: search, nearby places and the places chosen before. For a parked car. */
@Composable
fun DirectionsContent(onStarted: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val p = LocalPalette.current
    BackHandler(onBack = onBack)
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<PlaceKind?>(null) }
    var results by remember { mutableStateOf<List<Found>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val moving = Drive.isMoving()
    LaunchedEffect(Unit) { MapStore.ensureLoaded(context) }
    val pack = MapStore.pack
    LaunchedEffect(query, kind, pack) {
        val fix = GpsMonitor.fix
        // The car's place when it is on a map, else the middle of the map in use.
        val onMap = fix != null && (TileGrid.idAt(fix.latitude, fix.longitude) in MapStore.installedTiles || pack?.contains(fix.latitude, fix.longitude) == true)
        val lat = if (onMap) fix!!.latitude else pack?.lat0
        val lon = if (onMap) fix!!.longitude else pack?.lon0
        results = emptyList()
        if (lat == null || lon == null) return@LaunchedEffect
        val search = PlaceSearch(query, kind, lat, lon)
        if (!search.usable) return@LaunchedEffect
        delay(350)
        searching = true
        withContext(Dispatchers.Default) {
            pack?.let(search::add)
            results = search.results()
            val near = MapStore.installedTiles
                .mapNotNull { t -> TileGrid.centre(t)?.let { t to TrackMath.distanceM(lat, lon, it[0], it[1]) } }
                .filter { it.second < 40_000 }.sortedBy { it.second }.take(MAX_SEARCH_TILES)
            for ((tile, _) in near) {
                ensureActive()
                MapStore.readTile(context, tile, overview = false)?.let(search::add)
                results = search.results()
            }
        }
        searching = false
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (moving) {
            Text("Choose a destination when the car is parked.", fontSize = 16.sp)
            OutlinedButton(onClick = onBack) { Text("Back") }
            return@Column
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(60); kind = null },
            label = { Text("Place or road name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        val kinds = listOf(PlaceKind.FUEL, PlaceKind.HOSPITAL, PlaceKind.FOOD, PlaceKind.BANK, PlaceKind.CHARGING, PlaceKind.PHARMACY)
        for (row in kinds.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in row) {
                    val pick = { kind = if (kind == k) null else k; query = "" }
                    if (kind == k) Button(onClick = pick, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(k.label, maxLines = 1) }
                    else OutlinedButton(onClick = pick, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(k.label, maxLines = 1) }
                }
            }
        }
        val go = { to: Destination -> Navigator.start(context, to); onStarted() }
        for (f in results) PlaceRow(f.name, "${f.kind} · ${Guidance.distanceText(f.distanceM.toFloat())}") { go(Destination(f.name, f.lat, f.lon)) }
        when {
            searching -> Text("Searching…", color = p.muted.c())
            pack == null && MapStore.installedTiles.isEmpty() -> Text("No offline map yet: download one under Settings, Maps.")
            results.isEmpty() && (kind != null || query.length >= 2) -> Text("Nothing found on the maps near you.", color = p.muted.c())
        }
        if (query.isEmpty() && kind == null && Navigator.recent.isNotEmpty()) {
            Text("Before", fontSize = 14.sp, color = p.muted.c())
            for (d in Navigator.recent) PlaceRow(d.name, "chosen before") { go(d) }
            TextButton(onClick = { Navigator.forgetRecent() }) { Text("Forget these places") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Say the turns aloud", fontSize = 16.sp, modifier = Modifier.weight(1f))
            Switch(checked = Navigator.voice, onCheckedChange = { Navigator.updateVoice(it) })
        }
        Text(
            "You can also press and hold a spot on the map. The offline map has no turn restrictions: follow the road signs.",
            fontSize = 13.sp, color = p.muted.c(),
        )
        OutlinedButton(onClick = onBack) { Text("Back") }
    }
}

private const val MAX_SEARCH_TILES = 9

@Composable
private fun PlaceRow(name: String, detail: String, onGo: () -> Unit) {
    val p = LocalPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(p.card.c(), RoundedCornerShape(10.dp))
            .focusRing(RoundedCornerShape(10.dp))
            .clickable(onClick = onGo)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics { contentDescription = "Drive to $name, $detail" },
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, fontSize = 13.sp, color = p.muted.c(), maxLines = 1)
        }
        Text("Go ›", fontSize = 16.sp, color = p.accent.c())
    }
}
