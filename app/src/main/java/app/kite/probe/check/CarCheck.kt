package app.kite.probe.check

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.BuildConfig
import app.kite.probe.BuildInfo
import app.kite.probe.log.AppLog
import app.kite.probe.log.CsvWriter
import app.kite.probe.log.SessionLog
import java.io.File

/**
 * The answers of the car check (field-test build only). Kept in preferences,
 * because the unit is switched off and on during the check, and written to
 * this run's car_check.txt and car_check.log so the normal report export
 * carries them.
 */
object CarCheck {
    private const val PREFS = "car_check"
    private var csv: CsvWriter? = null

    val answers = mutableStateMapOf<String, String>()

    /** The camera that gives the 4-view picture, once found. */
    var quadId by mutableStateOf<String?>(null)
        private set

    /** The pendrive folder the helper picked. */
    var treeUri by mutableStateOf<String?>(null)
        private set

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context) {
        val p = prefs(context)
        for ((key, _) in CheckSummary.QUESTIONS) p.getString(key, null)?.let { answers[key] = it }
        quadId = p.getString("quadId", null)
        treeUri = p.getString("tree", null)
        write(context)
    }

    @Synchronized
    fun answer(context: Context, key: String, value: String) {
        answers[key] = value
        prefs(context).edit().putString(key, value).apply()
        event(context, "answer_$key", value.replace('\n', ' '))
        write(context)
    }

    fun setQuad(context: Context, id: String) {
        quadId = id
        prefs(context).edit().putString("quadId", id).apply()
    }

    fun setTree(context: Context, uri: String) {
        treeUri = uri
        prefs(context).edit().putString("tree", uri).apply()
    }

    @Synchronized
    fun event(context: Context, event: String, detail: String = "") {
        val w = csv ?: SessionLog.csv(context.applicationContext, "car_check.log", "event,detail").also { csv = it }
        w.row(event, detail)
        w.flush()
        AppLog.i("check", "$event $detail")
    }

    @Synchronized
    fun write(context: Context) {
        val header = "${BuildInfo.label(BuildConfig.VERSION_NAME, BuildConfig.COMMIT)}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}"
        runCatching { File(SessionLog.dir(context.applicationContext), "car_check.txt").writeText(CheckSummary.text(answers.toMap(), header)) }
    }

    fun powerNow(context: Context): PowerCheck.Mark = PowerCheck.Mark(
        bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0),
        sleptMs = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis(),
        wallMs = System.currentTimeMillis(),
    )

    /** "I am about to switch the car off." */
    fun markPowerOff(context: Context) {
        val m = powerNow(context)
        prefs(context).edit().putInt("boot", m.bootCount).putLong("slept", m.sleptMs).putLong("wall", m.wallMs).apply()
        event(context, "power_mark", "boot ${m.bootCount}, slept ${m.sleptMs} ms")
    }

    /** Saves the verdict once the car has clearly been off: a minute or so, or a restart or sleep. */
    fun savePower(context: Context) {
        val p = prefs(context)
        if (!p.contains("wall")) return
        val away = System.currentTimeMillis() - p.getLong("wall", 0)
        val verdict = powerVerdict(context) ?: return
        if (away < 45_000 && verdict.startsWith("The unit stayed awake")) return
        p.edit().remove("wall").apply()
        answer(context, "power", verdict)
    }

    /** After the car is on again: compare with the mark. Null when nothing was marked. */
    private fun powerVerdict(context: Context): String? {
        val p = prefs(context)
        if (!p.contains("wall")) return null
        val before = PowerCheck.Mark(p.getInt("boot", 0), p.getLong("slept", 0), p.getLong("wall", 0))
        return PowerCheck.verdict(before, powerNow(context))
    }
}
