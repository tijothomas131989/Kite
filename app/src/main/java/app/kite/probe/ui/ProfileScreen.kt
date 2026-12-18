package app.kite.probe.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.data.places.AssetPlaces
import app.kite.probe.domain.usecase.Place
import app.kite.probe.domain.usecase.PlaceLists
import app.kite.probe.domain.usecase.ProfileRules
import app.kite.probe.log.AppLog
import app.kite.probe.profile.Profile
import app.kite.probe.profile.ProfileStore
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → My profile (plan 4.3). Everything is typed or picked by the owner
 * and stays on the device. A PIN code fills district and state offline when the
 * build carries India Post's list. Locked while the car moves (rule 4).
 */
@Composable
fun ProfileScreen(onBack: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = editing) { editing = false }
    if (editing) {
        ProfileEdit(onBack = { editing = false }, onDone = { editing = false })
        return
    }
    // A centred card with the saved profile and an Edit button (owner, 18 Dec 2026).
    val context = LocalContext.current
    val lists by produceState(PlaceLists.EMPTY) { value = withContext(Dispatchers.IO) { AssetPlaces.get(context) } }
    val photo by produceState<Bitmap?>(null, ProfileStore.photoVersion) { value = withContext(Dispatchers.IO) { runCatching { ProfileStore.photo(context) }.getOrNull() } }
    val me = ProfileStore.profile
    val moving = Drive.isMoving()
    Page("My profile", onBack) {
        item {
            val empty = me.name.isBlank() && me.phone.isBlank() && me.email.isBlank() && me.district.isBlank() && me.city.isBlank() && photo == null
            if (empty) {
                EmptyHero(
                    emptyProfileIcon(), "No profile yet",
                    "Add your name and where you live. Kite uses your district for the RTO list and maps. It stays on this device.",
                    "Create profile", !moving,
                ) { editing = true }
            } else {
                val place = listOf(
                    me.city,
                    me.district,
                    lists.state(me.country, me.state)?.name ?: me.state,
                    lists.country(me.country)?.name ?: me.country,
                ).map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ")
                PersonCard(me.name, photo, place, me.phone, me.email, me.pin, !moving) { editing = true }
            }
            PlainText("Your profile stays on this device. It goes into a backup only when you make one.", muted = true)
        }
    }
}

@Composable
private fun ProfileEdit(onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lists by produceState(PlaceLists.EMPTY) { value = withContext(Dispatchers.IO) { AssetPlaces.get(context) } }
    val photo by produceState<Bitmap?>(null, ProfileStore.photoVersion) { value = withContext(Dispatchers.IO) { runCatching { ProfileStore.photo(context) }.getOrNull() } }
    var p by remember { mutableStateOf(ProfileStore.profile) }
    var picking by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val moving = Drive.isMoving()
    val changed = p != ProfileStore.profile

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ProfileStore.setPhoto(context, uri) } }
            note = r.exceptionOrNull()?.let { AppLog.i("profile", "Photo failed: $it"); "Could not use that picture." }
        }
    }

    fun setPin(text: String) {
        val clean = text.filter { it.isDigit() || it == ' ' }.take(7)
        var next = p.copy(pin = clean)
        if (p.country == "IN") {
            lists.lookUp(clean)?.let { hit -> next = next.copy(state = hit.state, district = hit.district) }
        }
        p = next
    }

    Page("Edit profile", onBack) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = !moving) { picker.launchSafely(context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly), "choosing a photo") },
                    contentAlignment = Alignment.Center,
                ) {
                    val b = photo
                    if (b != null) {
                        Image(b.asImageBitmap(), contentDescription = "Your photo", contentScale = ContentScale.Crop, modifier = Modifier.size(88.dp))
                    } else {
                        Text(p.name.trim().take(1).uppercase().ifEmpty { "+" }, fontSize = 32.sp)
                    }
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !moving, onClick = { picker.launchSafely(context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly), "choosing a photo") }) {
                        Text(if (photo == null) "Add a photo" else "Change photo")
                    }
                    if (photo != null) TextButton(enabled = !moving, onClick = { ProfileStore.removePhoto(context) }) { Text("Remove photo") }
                }
            }
            note?.let { PlainText(it) }
        }
        item {
            ProfileField("Name", p.name, enabled = !moving) { p = p.copy(name = it) }
            ProfileField("Mobile number", p.phone, KeyboardType.Phone, enabled = !moving, problem = ProfileRules.phoneProblem(p.phone, p.country)) { p = p.copy(phone = it) }
            ProfileField("Email", p.email, KeyboardType.Email, enabled = !moving, problem = ProfileRules.emailProblem(p.email)) { p = p.copy(email = it) }
        }
        item { SectionTitle("Where you live") }
        item {
            Choice("Country", lists.country(p.country)?.name ?: p.country, enabled = !moving) { picking = "country" }
            val states = lists.statesOf(p.country)
            if (states.isNotEmpty()) {
                Choice(if (p.country == "IN") "State or union territory" else "State or region", lists.state(p.country, p.state)?.name ?: "Choose", enabled = !moving) { picking = "state" }
            }
            if (p.country == "IN") {
                ProfileField("PIN code", p.pin, KeyboardType.Number, enabled = !moving, problem = ProfileRules.pinProblem(p.pin, p.country)) { setPin(it) }
                val hit = lists.lookUp(p.pin)
                when {
                    hit != null -> PlainText("PIN ${hit.pin}: ${hit.district}, ${lists.state("IN", hit.state)?.name ?: hit.state}", muted = true)
                    !lists.hasPins -> PlainText(
                        "This version cannot fill the district from the PIN yet. " +
                            if (lists.districtsOf(p.state).isNotEmpty()) "Choose it below." else "Type it below.",
                        muted = true,
                    )
                }
            }
            val districts = if (p.country == "IN") lists.districtsOf(p.state) else emptyList()
            if (districts.isNotEmpty()) {
                Choice("District", p.district.ifBlank { "Choose" }, enabled = !moving) { picking = "district" }
            } else {
                ProfileField("District", p.district, enabled = !moving) { p = p.copy(district = it) }
            }
            ProfileField("City, town or village", p.city, enabled = !moving) { p = p.copy(city = it) }
            if (p.country != "IN") ProfileField("Postcode", p.pin, enabled = !moving) { p = p.copy(pin = it.take(12)) }
        }
        item {
            BigButton(if (changed) "Save" else "Done", enabled = !moving) {
                if (changed) ProfileStore.save(context, p)
                onDone()
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Cancel") }
            if (moving) PlainText("Editing is locked while the car moves.", muted = true)
            PlainText("Your profile stays on this device. It goes into a backup only when you make one.", muted = true)
        }
    }

    when (picking) {
        "country" -> PickDialog("Country", lists.countries, onDismiss = { picking = null }) { c ->
            p = p.copy(country = c.code, state = "", district = if (c.code == p.country) p.district else "")
            picking = null
        }
        "state" -> PickDialog("State", lists.statesOf(p.country), onDismiss = { picking = null }) { s ->
            p = p.copy(state = s.code, district = if (s.code == p.state) p.district else "")
            picking = null
        }
        "district" -> PickDialog("District", lists.districtsOf(p.state).map { Place(it, it) }, allowTyped = true, onDismiss = { picking = null }) { d ->
            p = p.copy(district = d.name)
            picking = null
        }
    }
}

@Composable
private fun ProfileField(label: String, value: String, type: KeyboardType = KeyboardType.Text, enabled: Boolean, problem: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = problem != null,
        supportingText = if (problem == null) null else ({ Text(problem) }),
        keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

/** A row that opens a list to pick from. */
@Composable
private fun Choice(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
    ) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 17.sp)
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}

/**
 * A searchable list in a dialog: type a few letters, tap a name. With [allowTyped]
 * the typed text can be used as it is, for a name the list does not have yet.
 */
@Composable
internal fun PickDialog(title: String, options: List<Place>, allowTyped: Boolean = false, onDismiss: () -> Unit, onPick: (Place) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, options) {
        val t = q.trim()
        if (t.isEmpty()) options else options.filter { it.name.contains(t, ignoreCase = true) || it.code.equals(t, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, label = { Text("Search") }, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                    val typed = q.trim()
                    if (allowTyped && typed.isNotEmpty() && shown.none { it.name.equals(typed, ignoreCase = true) }) {
                        item {
                            Text("Use \u201C$typed\u201D", fontSize = 17.sp, modifier = Modifier.fillMaxWidth().clickable { onPick(Place(typed, typed)) }.padding(vertical = 12.dp))
                        }
                    }
                    // No item keys: lists made from outside data can repeat a name, and a repeated key closes the app (D72).
                    items(shown) { o ->
                        Text(o.name, fontSize = 17.sp, modifier = Modifier.fillMaxWidth().clickable { onPick(o) }.padding(vertical = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
