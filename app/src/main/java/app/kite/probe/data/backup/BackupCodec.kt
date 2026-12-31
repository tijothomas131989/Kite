package app.kite.probe.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** A saved setting: the same kinds Android's SharedPreferences hold. */
sealed class PrefValue {
    data class Str(val v: String) : PrefValue()
    data class Bool(val v: Boolean) : PrefValue()
    data class IntV(val v: Int) : PrefValue()
    data class LongV(val v: Long) : PrefValue()
    data class FloatV(val v: Float) : PrefValue()
    data class StrSet(val v: Set<String>) : PrefValue()
}

/** What a backup holds: settings files by name and data files by name (plan 4.1). */
class BackupContent(
    /** UTC time, ISO-8601. */
    val created: String,
    val app: String,
    val prefs: Map<String, Map<String, PrefValue>>,
    val files: Map<String, ByteArray>,
)

/**
 * The backup file (plan 4.1). Without a password it is a plain zip that any
 * computer can open: `kite-backup.json` (settings and a description) and the data
 * files under `files/`. With a password the zip is sealed with AES-256-GCM, the key
 * made from the password with PBKDF2-HMAC-SHA256: "KITEBAK1", iterations (u32),
 * salt (16 bytes), nonce (12 bytes), then the sealed zip. A wrong password or a
 * changed byte fails the check; nothing is restored then.
 *
 * Only the names Kite itself writes are accepted back ([allowedPrefs],
 * [allowedFiles]), so a crafted file cannot write anywhere else.
 */
class BackupCodec(private val allowedPrefs: Set<String>, private val allowedFiles: Set<String>) {
    fun encode(content: BackupContent, password: CharArray? = null, iterations: Int = ITERATIONS): ByteArray {
        val zip = zip(content)
        return if (password == null || password.isEmpty()) zip else seal(zip, password, iterations)
    }

    fun decode(bytes: ByteArray, password: CharArray? = null): BackupContent {
        val zip = if (isSealed(bytes)) {
            if (password == null || password.isEmpty()) throw NeedsPassword()
            open(bytes, password)
        } else {
            bytes
        }
        return unzip(zip)
    }

    /** Thrown when the file has a password and none was given. */
    class NeedsPassword : IOException("This backup has a password")

    /** Thrown for a wrong password or a changed file. */
    class WrongPassword : IOException("Wrong password, or the file was changed")

    private fun zip(c: BackupContent): ByteArray {
        val manifest = buildJsonObject {
            put("format", FORMAT)
            put("created", c.created)
            put("app", c.app)
            put("prefs", JsonObject(c.prefs.mapValues { (_, m) -> JsonObject(m.mapValues { (_, v) -> enc(v) }) }))
            put("files", JsonArray(c.files.keys.sorted().map { JsonPrimitive(it) }))
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry(MANIFEST))
            z.write(json.encodeToString(JsonObject.serializer(), manifest).toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for ((name, data) in c.files.toSortedMap()) {
                require(name in allowedFiles) { "not a backup file: $name" }
                z.putNextEntry(ZipEntry("files/$name"))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun unzip(bytes: ByteArray): BackupContent {
        var manifest: JsonObject? = null
        val files = HashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val data = z.readBytes()
                    total += data.size
                    if (total > MAX_BYTES) throw IOException("backup too large")
                    when {
                        e.name == MANIFEST -> manifest = json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject
                        e.name.startsWith("files/") && e.name.removePrefix("files/") in allowedFiles ->
                            files[e.name.removePrefix("files/")] = data
                        else -> Unit // not ours: ignored, never written
                    }
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Not a Kite backup (${e.message?.take(60)})")
        }
        val m = manifest ?: throw IOException("Not a Kite backup (no kite-backup.json)")
        try {
            val format = m["format"]!!.jsonPrimitive.int
            if (format > FORMAT) throw IOException("This backup needs a newer Kite (format $format)")
            val prefs = m["prefs"]?.jsonObject.orEmpty().filterKeys { it in allowedPrefs }.mapValues { (_, o) ->
                o.jsonObject.mapNotNull { (k, v) -> dec(v.jsonObject)?.let { k to it } }.toMap()
            }
            return BackupContent(m["created"]?.jsonPrimitive?.content ?: "", m["app"]?.jsonPrimitive?.content ?: "", prefs, files)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Not a Kite backup (${e.message?.take(60)})")
        }
    }

    private fun enc(v: PrefValue): JsonObject = buildJsonObject {
        when (v) {
            is PrefValue.Str -> put("s", v.v)
            is PrefValue.Bool -> put("b", v.v)
            is PrefValue.IntV -> put("i", v.v)
            is PrefValue.LongV -> put("l", v.v)
            is PrefValue.FloatV -> put("f", v.v)
            is PrefValue.StrSet -> put("ss", JsonArray(v.v.sorted().map { JsonPrimitive(it) }))
        }
    }

    private fun dec(o: JsonObject): PrefValue? {
        val (k, v) = o.entries.firstOrNull() ?: return null
        return when (k) {
            "s" -> PrefValue.Str(v.jsonPrimitive.content)
            "b" -> PrefValue.Bool(v.jsonPrimitive.boolean)
            "i" -> PrefValue.IntV(v.jsonPrimitive.int)
            "l" -> PrefValue.LongV(v.jsonPrimitive.long)
            "f" -> PrefValue.FloatV(v.jsonPrimitive.float)
            "ss" -> PrefValue.StrSet(v.jsonArray.map { it.jsonPrimitive.content }.toSet())
            else -> null
        }
    }

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun seal(zip: ByteArray, password: CharArray, iterations: Int): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also(rnd::nextBytes)
        val nonce = ByteArray(12).also(rnd::nextBytes)
        val head = ByteBuffer.allocate(HEADER).put(MAGIC).putInt(iterations).put(salt).put(nonce).array()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(128, nonce))
        c.updateAAD(head) // the header cannot be changed either
        return head + c.doFinal(zip)
    }

    private fun open(bytes: ByteArray, password: CharArray): ByteArray {
        if (bytes.size < HEADER + 16) throw IOException("Backup file cut short")
        val b = ByteBuffer.wrap(bytes)
        b.position(MAGIC.size)
        val iterations = b.int
        if (iterations !in 10_000..5_000_000) throw IOException("Not a Kite backup (bad header)")
        val salt = ByteArray(16).also { b.get(it) }
        val nonce = ByteArray(12).also { b.get(it) }
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(password, salt, iterations), GCMParameterSpec(128, nonce))
            c.updateAAD(bytes, 0, HEADER)
            c.doFinal(bytes, HEADER, bytes.size - HEADER)
        } catch (e: GeneralSecurityException) {
            throw WrongPassword()
        }
    }

    companion object {
        const val FORMAT = 1
        const val MANIFEST = "kite-backup.json"
        /** OWASP's 2023 figure for PBKDF2-HMAC-SHA256; about a second on a budget tablet. */
        const val ITERATIONS = 600_000
        private const val MAX_BYTES = 50_000_000L
        private val MAGIC = "KITEBAK1".toByteArray(Charsets.US_ASCII)
        private val HEADER = MAGIC.size + 4 + 16 + 12
        private val json = Json { prettyPrint = true }

        fun isSealed(bytes: ByteArray): Boolean =
            bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }
    }
}

/**
 * What Kite backs up (plan 4.1 and 4.2): the owner's own entries only. The
 * Android backup rules in res/xml list the same names (a unit test checks).
 * Logs, reports, recordings, OBD pairing, camera notes and maps stay out.
 */
object BackupScope {
    /** SharedPreferences files: papers dates; theme and welcome; screen settings; the owner's profile; the family list; the camera alignment. */
    val PREFS = setOf("papers", "ui", "settings", "profile", "family", "alignment")

    /** Files in the app's files folder. */
    val FILES = setOf("car_profile.json", "expenses.json", "crosscheck.json", "profile_photo.jpg", "user_cars.tsv")
}
