package app.kite.probe.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.kite.probe.backup.BackupSummary
import app.kite.probe.backup.Backups
import app.kite.probe.data.backup.BackupCodec
import app.kite.probe.data.backup.BackupContent
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** "d MMM yyyy, HH:mm" in the tablet's time zone. */
fun backupTime(t: Instant): String =
    DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault()).format(t)

/**
 * Settings → Backup and restore (plan 4.1). Saves the owner's papers, expenses,
 * car settings and cross-checks to one file, with an optional password, and
 * restores them from such a file after showing what is inside.
 */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // Restore steps: the picked file, its password, then what is inside.
    var source by remember { mutableStateOf<Uri?>(null) }
    var needsPassword by remember { mutableStateOf(false) }
    var openPassword by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<BackupContent?>(null) }
    var summary by remember { mutableStateOf<BackupSummary?>(null) }
    var ask by remember { mutableStateOf(false) }
    val moving = Drive.isMoving()

    fun open(uri: Uri, pw: CharArray?) {
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Backups.read(context, uri, pw) } }
            busy = false
            result.onSuccess {
                found = it
                summary = Backups.summary(it)
                needsPassword = false
                message = null
            }.onFailure { e ->
                found = null
                summary = null
                when (e) {
                    is BackupCodec.NeedsPassword -> { needsPassword = true; message = "This backup has a password. Type it below." }
                    is BackupCodec.WrongPassword -> { needsPassword = true; message = "Wrong password, or the file was changed." }
                    else -> { message = "Not a Kite backup, or a newer version: ${e.message ?: "unreadable"}"; AppLog.i("backup", "Open failed: $e") }
                }
            }
        }
    }

    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        val pw = password.takeIf { it.isNotEmpty() }?.toCharArray()
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Backups.save(context, uri, pw) } }
            pw?.fill(' ')
            busy = false
            message = result.fold(
                { if (pw != null) "Backup saved with a password. Keep the password safe: without it the file cannot be opened." else "Backup saved." },
                { e -> AppLog.i("backup", "Save failed: $e"); "Could not save: ${e.message ?: "unknown error"}" },
            )
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        source = uri
        openPassword = ""
        open(uri, null)
    }

    Page("Backup and restore", onBack) {
        item {
            PlainText("A backup file holds your profile and photo, papers dates, expenses, car settings, cross-checks, theme and screen choices. Logs, reports, the OBD adapter and maps stay out.", muted = true)
        }
        item { KeyValue("Last backup", Backups.lastBackup?.let { backupTime(it) } ?: "None yet") }
        item { SectionTitle("Save a backup") }
        item {
            PasswordField("Password (optional)", password) { password = it }
            if (password.isNotEmpty()) PasswordField("Password again", confirm) { confirm = it }
        }
        item {
            val mismatch = password.isNotEmpty() && password != confirm
            if (mismatch && confirm.isNotEmpty()) PlainText("The two passwords differ.", muted = true)
            BigButton(if (busy) "Working…" else "Save backup file", enabled = !busy && !mismatch) {
                createLauncher.launchSafely(context, Backups.fileName(), "saving files")
            }
            PlainText("Without a password anyone with the file can read it. With one, it is locked with AES-256.", muted = true)
        }
        item { SectionTitle("Restore") }
        item {
            BigButton("Open a backup file", enabled = !busy && !moving) {
                found = null
                summary = null
                openLauncher.launchSafely(context, arrayOf("*/*"), "opening files")
            }
            if (moving) PlainText("Restore is locked while the car moves.", muted = true)
        }
        if (needsPassword && source != null) {
            item {
                PasswordField("Backup password", openPassword) { openPassword = it }
                BigButton("Open", enabled = !busy && openPassword.isNotEmpty()) {
                    source?.let { open(it, openPassword.toCharArray()) }
                }
            }
        }
        message?.let { m -> item { PlainText(m) } }
        summary?.let { s ->
            item { SectionTitle("In this backup") }
            item { KeyValue("Saved", s.created?.let { backupTime(it) } ?: "unknown") }
            item { KeyValue("Profile", s.person?.let { if (s.photo) "$it, with photo" else it } ?: "not filled in") }
            item { KeyValue("Car", s.car ?: "no car settings") }
            item { KeyValue("Papers dates", s.papers.toString()) }
            item { KeyValue("Expenses", s.expenses.toString()) }
            item { KeyValue("Cross-checks", s.crossChecks.toString()) }
            item { KeyValue("Made by", s.app) }
            item {
                BigButton("Restore this backup", enabled = !busy && !moving) { ask = true }
                PlainText("Restoring replaces the data on this device. Kite starts again afterwards.", muted = true)
            }
        }
    }

    if (ask) {
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Restore this backup?") },
            text = { Text("Your profile, papers dates, expenses, car settings and cross-checks on this device are replaced by the ones in the backup. Kite starts again.") },
            confirmButton = {
                TextButton(onClick = {
                    ask = false
                    val c = found ?: return@TextButton
                    busy = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { Backups.restore(context, c) } }
                        busy = false
                        r.onFailure { e -> AppLog.i("backup", "Restore failed: $e"); message = "Could not restore: ${e.message ?: "unknown error"}" }
                    }
                }) { Text("Restore", color = DashColors.bad) }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun PasswordField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}
