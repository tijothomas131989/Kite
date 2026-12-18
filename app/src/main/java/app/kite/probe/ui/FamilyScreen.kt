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
import app.kite.probe.domain.model.FamilyMember
import app.kite.probe.domain.usecase.FamilyRules
import app.kite.probe.family.FamilyStore
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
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
        item { DeviceRole(moving) }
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
            SendRow("Diagnostic report", "Everything Kite measured (cameras, sensors, OBD, logs), as one file. Opens Report and logs.", !moving) { onReport() }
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
        item {
            SectionTitle("Coming next")
            PlainText(
                "A direct link between Kite on the car tablet and Kite on family phones, over Wi-Fi Direct, with no internet and no server: " +
                    "pair once with a code shown on the car tablet; then car data, trips and camera videos sync by themselves when a family phone is near the car.",
                muted = true,
            )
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
private fun DeviceRole(moving: Boolean) {
    val context = LocalContext.current
    SectionTitle("This device")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = FamilyStore.roleChosen && FamilyStore.isCarTablet, enabled = !moving,
            onClick = { FamilyStore.setCarTablet(context, true) }, label = { Text("The car tablet") },
        )
        FilterChip(
            selected = FamilyStore.roleChosen && !FamilyStore.isCarTablet, enabled = !moving,
            onClick = { FamilyStore.setCarTablet(context, false) }, label = { Text("A family phone or tablet") },
        )
    }
    PlainText(
        when {
            !FamilyStore.roleChosen -> "Tell Kite which one this is."
            FamilyStore.isCarTablet -> "The car tablet keeps the car's data; family phones send to it and get copies from it."
            else -> "This phone gets copies of the car's data from the car tablet, and sends photos and backups to it."
        },
        muted = true,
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
    context.startActivity(Intent.createChooser(send, "Send car data").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return if (password != null) "Ready: $name, with a password." else "Ready: $name."
}

private fun sendHealth(context: Context) {
    val h = Health.now()
    val text = HealthVerdict.shareText(Drive.profile.name, h.verdict, h.codes, h.monitors, h.readings)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    try {
        context.startActivity(Intent.createChooser(send, "Send car health").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        AppLog.i("family", "health sent (${h.codes.size} codes)")
    } catch (e: ActivityNotFoundException) {
        AppLog.i("family", "no app to share health")
    }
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
    context.startActivity(Intent.createChooser(send, "Send ${files.size} to family").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    AppLog.i("family", "media sent: ${files.size} items, $total bytes")
    return "Ready: ${files.size} item${if (files.size == 1) "" else "s"}, ${total / 1_000_000} MB."
}

private fun openSettings(context: Context, action: String, fallback: String) {
    try {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        runCatching { context.startActivity(Intent(fallback).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
