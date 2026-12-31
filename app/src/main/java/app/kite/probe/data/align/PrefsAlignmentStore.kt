package app.kite.probe.data.align

import android.content.Context
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.ManualAlign

/** The manual alignment in preferences "alignment" (in the backup), written at once: the car may lose power. */
class PrefsAlignmentStore(context: Context) : AlignmentStore {
    private val prefs = context.applicationContext.getSharedPreferences("alignment", Context.MODE_PRIVATE)

    override fun load(): CameraAlignment {
        val start = ManualAlign.initial()
        fun quads(prefix: String, fallback: List<List<RoadPoint>>) =
            fallback.mapIndexed { i, q -> prefs.getString("$prefix$i", null)?.let(ManualAlign::decode) ?: q }
        return CameraAlignment(
            on = prefs.getBoolean("on", false),
            picture = AlignPicture.entries.firstOrNull { it.name == prefs.getString("picture", null) } ?: start.picture,
            corrected = quads("corrected", start.corrected),
            fisheye = quads("fisheye", start.fisheye),
        )
    }

    override fun save(alignment: CameraAlignment) {
        val e = prefs.edit()
        e.putBoolean("on", alignment.on)
        e.putString("picture", alignment.picture.name)
        alignment.corrected.forEachIndexed { i, q -> e.putString("corrected$i", ManualAlign.encode(q)) }
        alignment.fisheye.forEachIndexed { i, q -> e.putString("fisheye$i", ManualAlign.encode(q)) }
        e.commit()
    }
}
