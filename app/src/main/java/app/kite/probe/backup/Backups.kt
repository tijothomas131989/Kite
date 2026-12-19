package app.kite.probe.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.BuildConfig
import app.kite.probe.data.backup.BackupCodec
import app.kite.probe.data.backup.BackupContent
import app.kite.probe.data.backup.BackupScope
import app.kite.probe.data.backup.PrefValue
import app.kite.probe.log.AppLog
import app.kite.probe.trip.CarProfile
import app.kite.probe.trip.Drive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Backup and restore of the owner's own data (plan 4.1): car papers, expenses,
 * the car profile, cross-check entries, theme and screen settings, and the
 * owner's profile and photo. Logs,
 * reports, OBD pairing, camera notes and map files stay out: they belong to
 * this device or can be downloaded again.
 */
object Backups {
    private val PREFS = BackupScope.PREFS
    private val FILES = BackupScope.FILES

    private const val STATE = "backup"
    private val codec = BackupCodec(PREFS, FILES)
    private val json = Json { ignoreUnknownKeys = true }

    /** When the last backup file was saved, or null. */
    var lastBackup: Instant? by mutableStateOf(null)
        private set

    fun load(context: Context) {
        val ms = context.getSharedPreferences(STATE, Context.MODE_PRIVATE).getLong("last", 0L)
        lastBackup = if (ms > 0) Instant.ofEpochMilli(ms) else null
    }

    fun fileName(now: Instant = Instant.now()): String =
        "kite-backup-" + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm").withZone(ZoneId.systemDefault()).format(now) + ".kitebak"

    /** Reads everything from this device. Call off the main thread. */
    fun collect(context: Context): BackupContent {
        val app = context.applicationContext
        val prefs = PREFS.associateWith { name ->
            app.getSharedPreferences(name, Context.MODE_PRIVATE).all.mapNotNull { (k, v) -> toValue(v)?.let { k to it } }.toMap()
        }.filterValues { it.isNotEmpty() }
        val files = FILES.mapNotNull { name ->
            val f = AtomicFile(File(app.filesDir, name))
            if (f.baseFile.exists()) runCatching { name to f.readFully() }.getOrNull() else null
        }.toMap()
        return BackupContent(Instant.now().toString(), "${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME}", prefs, files)
    }

    /** Writes a backup to [target] (a file the user picked). */
    fun save(context: Context, target: Uri, password: CharArray?) {
        val bytes = codec.encode(collect(context), password)
        context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) } ?: error("Could not open the file")
        val now = System.currentTimeMillis()
        context.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit().putLong("last", now).apply()
        lastBackup = Instant.ofEpochMilli(now)
        AppLog.i("backup", "Saved ${bytes.size} bytes, password ${if (password == null || password.isEmpty()) "no" else "yes"}")
    }

    /** A backup as bytes, to send to family through Android's share menu (D71). */
    fun bytes(context: Context, password: CharArray?): ByteArray {
        val b = codec.encode(collect(context), password)
        AppLog.i("backup", "Made ${b.size} bytes for family, password ${if (password == null || password.isEmpty()) "no" else "yes"}")
        return b
    }

    /** Reads a backup file. Throws [BackupCodec.NeedsPassword] or [BackupCodec.WrongPassword]. */
    fun read(context: Context, source: Uri, password: CharArray?): BackupContent {
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: error("Could not open the file")
        return codec.decode(bytes, password)
    }

    fun isSealed(context: Context, source: Uri): Boolean =
        context.contentResolver.openInputStream(source)?.use { s ->
            val head = ByteArray(8)
            var n = 0
            while (n < 8) { val r = s.read(head, n, 8 - n); if (r < 0) break; n += r }
            BackupCodec.isSealed(head.copyOf(n))
        } ?: false

    /**
     * Replaces this device's data with the backup, then starts Kite again so
     * every screen reads the restored data. Settings not in the backup are cleared.
     */
    fun restore(context: Context, content: BackupContent) {
        val app = context.applicationContext
        for (name in PREFS) {
            val e = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            content.prefs[name]?.forEach { (k, v) ->
                when (v) {
                    is PrefValue.Str -> e.putString(k, v.v)
                    is PrefValue.Bool -> e.putBoolean(k, v.v)
                    is PrefValue.IntV -> e.putInt(k, v.v)
                    is PrefValue.LongV -> e.putLong(k, v.v)
                    is PrefValue.FloatV -> e.putFloat(k, v.v)
                    is PrefValue.StrSet -> e.putStringSet(k, v.v)
                }
            }
            e.commit()
        }
        for (name in FILES) {
            val f = AtomicFile(File(app.filesDir, name))
            val bytes = content.files[name]
            if (bytes == null) { f.delete(); continue }
            val out = f.startWrite()
            try {
                out.write(bytes)
                f.finishWrite(out)
            } catch (e: Exception) {
                f.failWrite(out)
                throw e
            }
        }
        // The drive loop saves the profile from memory: give it the restored one first.
        content.files["car_profile.json"]?.let { b ->
            runCatching { lenient.decodeFromString(CarProfile.serializer(), String(b, Charsets.UTF_8)) }.getOrNull()?.let { Drive.updateProfile(it) }
        }
        AppLog.i("backup", "Restored ${content.prefs.size} settings files and ${content.files.size} data files from ${content.created}")
        restart(app)
    }

    private val lenient = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun restart(app: Context) {
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        if (intent != null) app.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }

    /** A short description of a backup, shown before restoring. */
    fun summary(content: BackupContent): BackupSummary {
        fun count(name: String) = content.files[name]?.let { runCatching { (json.parseToJsonElement(String(it, Charsets.UTF_8)) as? JsonArray)?.size }.getOrNull() } ?: 0
        val car = content.files["car_profile.json"]?.let {
            runCatching { (json.parseToJsonElement(String(it, Charsets.UTF_8)) as? JsonObject)?.get("name")?.jsonPrimitive?.content }.getOrNull()
        }
        val created = runCatching { Instant.parse(content.created) }.getOrNull()
        return BackupSummary(
            created = created,
            app = content.app,
            car = car,
            person = (content.prefs["profile"]?.get("name") as? PrefValue.Str)?.v?.takeIf { it.isNotBlank() },
            photo = content.files.containsKey("profile_photo.jpg"),
            papers = content.prefs["papers"]?.size ?: 0,
            expenses = count("expenses.json"),
            crossChecks = count("crosscheck.json"),
        )
    }

    private fun toValue(v: Any?): PrefValue? = when (v) {
        is String -> PrefValue.Str(v)
        is Boolean -> PrefValue.Bool(v)
        is Int -> PrefValue.IntV(v)
        is Long -> PrefValue.LongV(v)
        is Float -> PrefValue.FloatV(v)
        is Set<*> -> PrefValue.StrSet(v.filterIsInstance<String>().toSet())
        else -> null
    }
}

class BackupSummary(
    val created: Instant?,
    val app: String,
    val car: String?,
    val person: String?,
    val photo: Boolean,
    val papers: Int,
    val expenses: Int,
    val crossChecks: Int,
)
