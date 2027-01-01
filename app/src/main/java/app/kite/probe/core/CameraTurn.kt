package app.kite.probe.core

/**
 * A car unit's screen is landscape by nature, and Android requires a camera's long side to
 * lie along the screen's: its sensor orientation can then only be 0 or 180. The unit of the
 * field report of 30 Dec 2026 says 90 for its 360° camera, and Android turns the picture on
 * its side. That turn is undone here. Phones (portrait by nature) keep theirs.
 */
object CameraTurn {
    /** The sensor's turn (degrees clockwise) that Kite must take back. */
    fun toUndo(sensorOrientation: Int, naturalLandscape: Boolean): Int =
        if (naturalLandscape && sensorOrientation % 180 != 0) sensorOrientation else 0

    /**
     * Where the camera texture is read for the copy's corners (bottom left, bottom right,
     * top left, top right), turning the copy back by [undo] degrees anticlockwise.
     */
    fun corners(undo: Int): FloatArray = when (undo) {
        90 -> floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)
        270 -> floatArrayOf(1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f)
        else -> floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    }
}
