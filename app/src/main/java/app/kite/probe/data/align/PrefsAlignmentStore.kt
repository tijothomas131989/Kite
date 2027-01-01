package app.kite.probe.data.align

import android.content.Context
import android.content.SharedPreferences
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.ManualAlign

/**
 * The manual alignment in preferences "alignment" (in the backup), written at once: the car may
 * lose power. An edit not yet saved is kept apart, in "alignment_draft".
 */
class PrefsAlignmentStore(context: Context) : AlignmentStore {
    private val prefs = context.applicationContext.getSharedPreferences("alignment", Context.MODE_PRIVATE)
    private val drafts = context.applicationContext.getSharedPreferences("alignment_draft", Context.MODE_PRIVATE)

    override fun load(): CameraAlignment = read(prefs)

    override fun save(alignment: CameraAlignment) = write(prefs.edit(), alignment)

    override fun draft(): CameraAlignment? = if (drafts.contains("picture")) read(drafts) else null

    override fun keepDraft(alignment: CameraAlignment?) {
        if (alignment != null) write(drafts.edit(), alignment)
        else if (drafts.contains("picture")) drafts.edit().clear().commit()
    }

    private fun read(from: SharedPreferences): CameraAlignment {
        val start = ManualAlign.initial()
        fun quads(prefix: String, fallback: List<List<RoadPoint>>) =
            fallback.mapIndexed { i, q -> from.getString("$prefix$i", null)?.let(ManualAlign::decode) ?: q }
        fun pins(prefix: String): List<List<AlignPin>> =
            List(ManualAlign.CAMERAS) { i -> from.getString("$prefix$i", null)?.let(ManualAlign::decodePins) ?: emptyList() }
        return CameraAlignment(
            on = from.getBoolean("on", false),
            picture = AlignPicture.entries.firstOrNull { it.name == from.getString("picture", null) } ?: start.picture,
            corrected = quads("corrected", start.corrected),
            fisheye = quads("fisheye", start.fisheye),
            correctedPins = pins("correctedPins"),
            fisheyePins = pins("fisheyePins"),
        )
    }

    private fun write(e: SharedPreferences.Editor, alignment: CameraAlignment) {
        e.putBoolean("on", alignment.on)
        e.putString("picture", alignment.picture.name)
        alignment.corrected.forEachIndexed { i, q -> e.putString("corrected$i", ManualAlign.encode(q)) }
        alignment.fisheye.forEachIndexed { i, q -> e.putString("fisheye$i", ManualAlign.encode(q)) }
        alignment.correctedPins.forEachIndexed { i, q -> e.putString("correctedPins$i", ManualAlign.encodePins(q)) }
        alignment.fisheyePins.forEachIndexed { i, q -> e.putString("fisheyePins$i", ManualAlign.encodePins(q)) }
        e.commit()
    }
}
