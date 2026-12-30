package app.kite.probe.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.kite.probe.backup.Backups
import app.kite.probe.core.HealthVerdict
import app.kite.probe.domain.model.DeviceKind
import app.kite.probe.domain.model.DeviceRole
import app.kite.probe.domain.model.FamilyMember
import app.kite.probe.domain.usecase.FamilyRules
import app.kite.probe.family.CarLink
import app.kite.probe.family.FamilyStore
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Connect to family (owner, 18 Dec 2026; D71). Not a chat: it moves car data,
 * backups, photos, videos and diagnostics between the car tablet and the family's phones,
 * and helps the car tablet get internet from a phone. This first part uses Android's own
 * share menu (Quick Share sends straight to a phone nearby over Wi-Fi Direct or Bluetooth,
 * with no internet) and the system hotspot; Kite itself opens no connection, so both builds
 * stay offline. Locked while the car moves (rule 4).
 */
@Composable
fun FamilyScreen(onBack: () -> Unit, onBackup: () -> Unit, onReport: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val moving = Drive.isMoving()
    var editing by remember { mutableStateOf<FamilyMember?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            note = withContext(Dispatchers.IO) { runCatching { sendMedia(context, uris) }.getOrElse { e -> AppLog.i("family", "media failed: $e"); "Could not send: ${e.message ?: "unknown error"}" } }
            busy = false
        }
    }
    val members = FamilyStore.members
    Page("Connect to family", onBack) {
        item {
            HeroCard {
                Icon(Icons.Filled.Share, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
                Text("Your car, shared with your family", fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                Text(
                    "Send car data, backups, photos, videos and car health between the car tablet and your family's phones. " +
                        "Not a chat. No account, no cloud: files go straight from one device to the other.",
                    fontSize = 14.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (moving) PlainText("Park to send or change anything here.")
        }
        item { DeviceRoleChoice(moving) }
        item { CarLinkSection(moving) }
        item {
            SectionTitle("Family (${members.size} of ${FamilyRules.MAX})")
            if (members.isEmpty()) PlainText("Add the people who use this car. The list stays on this device and goes into backups.", muted = true)
        }
        items(members, key = { it.id }) { m -> MemberRow(m, moving, onEdit = { editing = m }) }
        item {
            if (members.size < FamilyRules.MAX) {
                OutlinedButton(enabled = !moving, onClick = { editing = FamilyMember(UUID.randomUUID().toString(), "", "", DeviceKind.PHONE) }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Add family member", Modifier.padding(start = 6.dp))
                }
            }
        }
        item {
            SectionTitle("Send to family")
            PlainText(
                "Each button opens Android's share menu. Pick Quick Share (or Nearby Share) to send straight to a family phone next to you, " +
                    "with no internet. You can also pick any other app; then the file goes where that app sends it.",
                muted = true,
            )
            SendRow("Car data and backup", "Profile, car, papers, expenses, settings. The other device restores it in Backup and restore.", !moving && !busy) { askPassword = true }
            SendRow("Car health", "Fault codes explained, self-tests and readings, as a short text.", !moving) { sendHealth(context) }
            SendRow("Photos and videos", "Up to 20 at a time from this device's gallery.", !moving && !busy) {
                try {
                    pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                } catch (e: ActivityNotFoundException) {
                    note = "This device has no photo picker"
                }
            }
            SendRow("Diagnostic report", "Everything Kite measured (cameras, sensors, OBD, logs), as one file. Opens Car check: build and share the report there.", !moving) { onReport() }
            if (busy) PlainText("Preparing…")
            if (note.isNotEmpty()) PlainText(note)
        }
        item {
            SectionTitle("Receive from family")
            PlainText(
                "Quick Share saves what arrives in Downloads. Car data from another Kite: open it in Backup and restore, " +
                    "check what is inside, then restore. Photos and videos open in the gallery.",
                muted = true,
            )
            OutlinedButton(enabled = !moving, onClick = onBackup) { Text("Open Backup and restore") }
        }
        item {
            SectionTitle("Internet for the car tablet")
            PlainText(
                "The car tablet has no SIM? Share a family phone's internet: turn on the hotspot on the phone, then join it from the car tablet's Wi-Fi. " +
                    "Maps download on Wi-Fi only, so the car tablet can then fetch its maps too (mind the phone's data plan).",
                muted = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !moving, onClick = { openSettings(context, "android.settings.TETHER_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS) }) { Text("Hotspot (on the phone)") }
                OutlinedButton(enabled = !moving, onClick = { openSettings(context, Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS) }) { Text("Wi-Fi (on the tablet)") }
            }
        }
    }
    editing?.let { m ->
        MemberDialog(m, onDismiss = { editing = null }) { saved ->
            val err = FamilyStore.save(context, saved)
            if (err == null) editing = null
            err
        }
    }
    if (askPassword) {
        SendBackupDialog(onDismiss = { askPassword = false }) { pw ->
            askPassword = false
            busy = true
            scope.launch {
                note = withContext(Dispatchers.IO) {
                    runCatching { sendBackup(context, pw) }.getOrElse { e -> AppLog.i("family", "backup send failed: $e"); "Could not prepare the file: ${e.message ?: "unknown error"}" }
                }
                pw?.fill(' ')
                busy = false
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceRoleChoice(moving: Boolean) {
    val context = LocalContext.current
    SectionTitle("This device")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DeviceRole.entries.forEach { r ->
            FilterChip(
                selected = CarLink.role == r, enabled = !moving,
                onClick = { CarLink.chooseRole(context, r) },
                label = { Text(r.label) },
            )
        }
    }
    PlainText(
        if (CarLink.role == DeviceRole.CAR) "The screen in the car. It takes the car's details from your phone."
        else "Your phone. It can send your car's details to the screen in the car.",
        muted = true,
    )
}

/** The link between the phone and the car screen (D157), over Bluetooth with no internet. */
@Composable
private fun CarLinkSection(moving: Boolean) {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick++
        CarLink.onOpen(context)
    }
    val problem = remember(tick, CarLink.role) { CarLink.problem(context) }
    val car = CarLink.role == DeviceRole.CAR
    // Coming back from Android's Bluetooth page: look again.
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            tick++
            if (CarLink.role == DeviceRole.CAR && !CarLink.listening) CarLink.startListening(context)
        }
    }
    SectionTitle(if (car) "Get my car from my phone" else "Send my car to the car screen")
    PlainText(
        if (car) "1. Pair your phone with this screen in Android's Bluetooth settings (once). " +
            "2. On the phone: Kite, Settings, Connect to family, choose this screen. " +
            "3. Tap Allow here. After that your car comes across by itself whenever Kite opens on the phone near the car."
        else "1. Pair this phone with the car screen in Android's Bluetooth settings (once). " +
            "2. Choose the car screen below, with Kite open on it. 3. Tap Allow on the car screen. " +
            "After that Kite sends your car by itself whenever you open it near the car.",
        muted = true,
    )
    if (problem != null) {
        PlainText(problem)
        if (!CarLink.allowed(context)) {
            OutlinedButton(enabled = !moving, onClick = { permission.launch(Perms.BLUETOOTH) }) { Text("Allow Nearby devices") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !moving, onClick = { openSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS) }) { Text("Bluetooth settings") }
    }
    if (car) {
        PlainText(if (CarLink.listening) "Waiting for your phone." else "Not listening yet.")
        val phones = remember(tick) { CarLink.allowedPhones(context).size }
        if (phones > 0) {
            PlainText("Allowed: $phones phone${if (phones == 1) "" else "s"}.", muted = true)
            OutlinedButton(enabled = !moving, onClick = { CarLink.forgetPhones(context); tick++ }) { Text("Forget them") }
        }
    } else {
        val chosen = CarLink.car
        PlainText(if (chosen == null) "No car screen chosen yet." else "Car screen: ${chosen.name}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !moving && problem == null, onClick = { choosing = true }) { Text(if (chosen == null) "Choose the car screen" else "Change") }
            if (chosen != null) {
                OutlinedButton(enabled = !moving && !CarLink.sending, onClick = { CarLink.send(context, onlyIfChanged = false) }) { Text("Send now") }
            }
        }
    }
    if (CarLink.note.isNotEmpty()) PlainText(CarLink.note)
    if (choosing) {
        val devices = remember(tick) { CarLink.paired(context) }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Which one is the car screen?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (devices.isEmpty()) Text("Nothing is paired yet. Pair the car screen in Bluetooth settings first.")
                    devices.forEach { d ->
                        TextButton(onClick = { choosing = false; CarLink.chooseCar(context, d) }, modifier = Modifier.fillMaxWidth()) { Text(d.name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } },
        )
    }
}

/** The car screen's question when a new phone wants to send its car. Shown over any page. */
@Composable
fun CarLinkPrompt() {
    val r = CarLink.request ?: return
    val what = listOfNotNull(r.car.make, r.car.model, r.car.variant).joinToString(" ").ifEmpty { r.car.name }
    AlertDialog(
        onDismissRequest = { CarLink.decide(false) },
        title = { Text("Take car details from ${r.from}?") },
        text = { Text("$what\n\nAllow once, and this phone can update the car's details here.") },
        confirmButton = { TextButton(onClick = { CarLink.decide(true) }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { CarLink.decide(false) }) { Text("No") } },
    )
}

@Composable
private fun MemberRow(m: FamilyMember, moving: Boolean, onEdit: () -> Unit) {
    val context = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Icon(Icons.Filled.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(m.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(listOf(m.relation, m.device.label).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(enabled = !moving, onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Change ${m.name}") }
            IconButton(enabled = !moving, onClick = { ask = true }) { Icon(Icons.Filled.Delete, contentDescription = "Remove ${m.name}") }
        }
    }
    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Remove ${m.name}?") },
            text = { Text("Only the name leaves this list. Nothing on their phone changes.") },
            confirmButton = { TextButton(onClick = { ask = false; FamilyStore.remove(context, m.id) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Keep") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemberDialog(start: FamilyMember, onDismiss: () -> Unit, onSave: (FamilyMember) -> String?) {
    var name by remember { mutableStateOf(start.name) }
    var relation by remember { mutableStateOf(start.relation) }
    var device by remember { mutableStateOf(start.device) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (start.name.isEmpty()) "Add family member" else "Change ${start.name}") },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(relation, { relation = it.take(40) }, label = { Text("Who (optional), e.g. wife, son, driver") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Text("Their device", fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DeviceKind.entries.forEach { k -> FilterChip(selected = device == k, onClick = { device = k }, label = { Text(k.label) }) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = { TextButton(onClick = { error = onSave(start.copy(name = name, relation = relation, device = device)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SendBackupDialog(onDismiss: () -> Unit, onSend: (CharArray?) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send car data") },
        text = {
            Column {
                Text(
                    "A password keeps the file closed to anyone but your family, if it is sent through another app. " +
                        "Tell them the password yourself, not in the same message.",
                    fontSize = 14.sp,
                )
                PasswordField("Password (recommended)", password) { password = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSend(password.takeIf { it.isNotEmpty() }?.toCharArray()) }) { Text("Send…") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SendRow(title: String, text: String, enabled: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(enabled = enabled, onClick = onClick, modifier = Modifier.padding(start = 8.dp)) { Text("Send") }
    }
}

/** Only `cache/exports/` can be shared (file_paths.xml); files there are replaced on the next send. */
private fun exportDir(context: Context) = File(context.cacheDir, "exports").apply { mkdirs() }

private fun uriOf(context: Context, f: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)

private fun sendBackup(context: Context, password: CharArray?): String {
    val name = FamilyRules.fileName("car-data", LocalDate.now().toString(), "kitebak")
    val f = File(exportDir(context), name)
    f.writeBytes(Backups.bytes(context, password))
    val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uriOf(context, f))
        .putExtra(Intent.EXTRA_SUBJECT, name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    safeShare(context, send, "Send car data")
    return if (password != null) "Ready: $name, with a password." else "Ready: $name."
}

private fun sendHealth(context: Context) {
    val h = Health.now()
    val text = HealthVerdict.shareText(Drive.profile.name, h.verdict, h.codes, h.monitors, h.readings)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    if (safeShare(context, send, "Send car health")) AppLog.i("family", "health sent (${h.codes.size} codes)")
}

/**
 * The photo picker's addresses are for Kite only, so the chosen photos and videos are
 * copied to the share folder first and handed on from there.
 */
private fun sendMedia(context: Context, uris: List<Uri>): String {
    val dir = File(exportDir(context), "family").apply { deleteRecursively(); mkdirs() }
    val cr = context.contentResolver
    var total = 0L
    val sizes = uris.map { u -> cr.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L } ?: 0L }
    val need = sizes.sum()
    if (need > FamilyRules.MAX_MEDIA_BYTES) return "Too much at once (${need / 1_000_000} MB). Pick fewer, or send videos from the gallery."
    if (need * 2 > context.cacheDir.usableSpace) return "Not enough free space to prepare these. Pick fewer."
    val files = uris.mapIndexed { i, u ->
        val type = cr.getType(u) ?: "application/octet-stream"
        val ext = when {
            type.startsWith("image/jpeg") -> "jpg"
            type.startsWith("image/png") -> "png"
            type.startsWith("image/webp") -> "webp"
            type.startsWith("image/heic") || type.startsWith("image/heif") -> "heic"
            type.startsWith("video/mp4") -> "mp4"
            type.startsWith("video/") -> "mp4"
            type.startsWith("image/") -> "jpg"
            else -> "bin"
        }
        val f = File(dir, "kite-${LocalDate.now()}-${i + 1}.$ext")
        cr.openInputStream(u)?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: error("could not read item ${i + 1}")
        total += f.length()
        f
    }
    val links = ArrayList(files.map { uriOf(context, it) })
    val mime = when {
        files.all { it.extension in setOf("jpg", "png", "webp", "heic") } -> "image/*"
        files.all { it.extension == "mp4" } -> "video/*"
        else -> "*/*"
    }
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, links)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    safeShare(context, send, "Send ${files.size} to family")
    AppLog.i("family", "media sent: ${files.size} items, $total bytes")
    return "Ready: ${files.size} item${if (files.size == 1) "" else "s"}, ${total / 1_000_000} MB."
}

private fun openSettings(context: Context, action: String, fallback: String) {
    try {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) { // TVs and some head units have no such settings screen
        safeStart(context, Intent(fallback), "these settings")
    }
}
