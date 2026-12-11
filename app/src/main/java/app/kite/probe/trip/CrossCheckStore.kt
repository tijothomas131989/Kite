package app.kite.probe.trip

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.report.CrossCheckApp
import app.kite.probe.report.CrossCheckCar
import app.kite.probe.report.CrossCheckEntry
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.OffsetDateTime

/** Cross-check entries, kept on the tablet (crosscheck.json) until the report is exported. */
object CrossCheckStore {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private var file: AtomicFile? = null

    var entries by mutableStateOf<List<CrossCheckEntry>>(emptyList())
        private set

    fun load(context: Context) {
        if (file != null) return
        val f = AtomicFile(File(context.applicationContext.filesDir, "crosscheck.json"))
        file = f
        entries = try {
            if (f.baseFile.exists()) json.decodeFromString(ListSerializer(CrossCheckEntry.serializer()), String(f.readFully(), Charsets.UTF_8)) else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(app: CrossCheckApp, car: CrossCheckCar, takenAt: OffsetDateTime) {
        val entry = CrossCheckEntry(
            at = takenAt.toString(),
            app = app,
            car = car,
            differenceNotes = CrossCheckMath.notes(app, car),
        )
        entries = entries + entry
        save()
    }

    fun delete(index: Int) {
        entries = entries.filterIndexed { i, _ -> i != index }
        save()
    }

    @Synchronized
    private fun save() {
        val f = file ?: return
        val out = try {
            f.startWrite()
        } catch (e: Exception) {
            return
        }
        try {
            out.write(json.encodeToString(ListSerializer(CrossCheckEntry.serializer()), entries).toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
        }
    }
}
