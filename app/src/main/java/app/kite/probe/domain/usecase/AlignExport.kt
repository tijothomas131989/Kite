package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint

/**
 * The manual alignment as a file, so it can be made the app's starting placing in a later build.
 * The dots of the top view and of the 3D bowl are the same ones (D171), so one file holds both,
 * for the corrected picture and for the fisheye one. It carries the starting dots too: a warp is
 * only known from where its dots started. Dot positions and the app's version, nothing else.
 */
object AlignExport {
    const val FORMAT = 1
    private val CAMERAS = listOf("front", "rear", "left", "right")

    /** JSON; [about] names the version and device, [at] when it was made. */
    fun text(alignment: CameraAlignment, about: String, at: String): String {
        val out = StringBuilder("{\n")
        out.append("  \"kite\": \"camera alignment\",\n")
        out.append("  \"format\": $FORMAT,\n")
        out.append("  \"app\": ${quoted(about)},\n")
        out.append("  \"made\": ${quoted(at)},\n")
        out.append("  \"units\": \"metres on the road from the middle of the car, x to the right and y ahead\",\n")
        out.append("  \"order\": \"each camera: far left, far right, near right, near left, seen from above with the front up\",\n")
        out.append("  \"picture\": ${quoted(alignment.picture.name)},\n")
        out.append("  \"on\": ${alignment.on},\n")
        quads(out, "start", ManualAlign.DEFAULTS)
        out.append(",\n")
        quads(out, "corrected", alignment.corrected)
        out.append(",\n")
        quads(out, "fisheye", alignment.fisheye)
        return out.append("\n}\n").toString()
    }

    /** One camera a line, its four dots as [ManualAlign.encode] writes them. */
    private fun quads(out: StringBuilder, name: String, quads: List<List<RoadPoint>>) {
        out.append("  \"$name\": {\n")
        quads.forEachIndexed { i, q ->
            out.append("    \"${CAMERAS[i]}\": \"${ManualAlign.encode(q)}\"")
            out.append(if (i < quads.lastIndex) ",\n" else "\n")
        }
        out.append("  }")
    }

    private fun quoted(text: String): String =
        "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").map { if (it < ' ') ' ' else it }.joinToString("") + "\""
}
