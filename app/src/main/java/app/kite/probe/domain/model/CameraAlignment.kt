package app.kite.probe.domain.model

/** Which picture of a camera the dots place. */
enum class AlignPicture {
    /** The lens curve taken out first, as the app's views do. */
    CORRECTED,
    /** The raw fisheye picture, stretched as it is. */
    FISHEYE,
}

/** A point on the road, car frame, metres: [x] to the right, [y] forward. */
data class RoadPoint(val x: Float, val y: Float)

/**
 * The owner's manual alignment (docs/MANUAL-ALIGN.md, D168): where the four corner dots of each
 * camera's picture have been put. One set for each kind of picture, so the two can be compared.
 * Cameras are in the rig's order (front, rear, left, right); a camera's four dots go round as
 * seen from above with the front up: far left, far right, near right, near left.
 */
data class CameraAlignment(
    /** The views use these dots; false: the app's own placing. */
    val on: Boolean,
    val picture: AlignPicture,
    val corrected: List<List<RoadPoint>>,
    val fisheye: List<List<RoadPoint>>,
) {
    /** The dots of the picture kind in use. */
    val quads: List<List<RoadPoint>> get() = if (picture == AlignPicture.CORRECTED) corrected else fisheye

    fun withQuad(camera: Int, quad: List<RoadPoint>): CameraAlignment {
        val next = quads.mapIndexed { i, q -> if (i == camera) quad else q }
        return if (picture == AlignPicture.CORRECTED) copy(corrected = next) else copy(fisheye = next)
    }
}
