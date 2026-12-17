package app.kite.probe.data.world

/**
 * The Rust world core's functions (D58, core/src/jni.rs). The names, the
 * package and the argument types must match the Rust side exactly. Only
 * [WorldCore] calls these, one call at a time.
 */
internal object WorldNative {
    /** A new, empty world; returns its handle. */
    @JvmStatic external fun open(): Long

    @JvmStatic external fun close(handle: Long)

    /** Reads one `.kmap` file. 0 = read; 1–5 = map file error; negative = bad call. */
    @JvmStatic external fun add(handle: Long, bytes: ByteArray): Int

    /** Reads one `.klc` land cover file; same answers as [add]. */
    @JvmStatic external fun addLandCover(handle: Long, bytes: ByteArray): Int

    /** ESA WorldCover class at a point, 0 where unknown. */
    @JvmStatic external fun landCover(handle: Long, lat: Double, lon: Double): Int

    @JvmStatic external fun grounds(handle: Long): Int

    /** Metres above sea level, or NaN. */
    @JvmStatic external fun height(handle: Long, lat: Double, lon: Double): Double

    /** Percent, uphill positive, or NaN. */
    @JvmStatic external fun grade(handle: Long, lat: Double, lon: Double, heading: Float, ahead: Float, behind: Float): Float

    /** Writes [percent, downhill bearing] into [out]; false where there is no ground. */
    @JvmStatic external fun slope(handle: Long, lat: Double, lon: Double, half: Float, out: FloatArray): Boolean

    /** Words for an [add] result, for the log. */
    fun addResult(code: Int): String = when (code) {
        0 -> "read"
        1 -> "not a Kite map file"
        2 -> "newer map file version"
        3 -> "file cut short"
        4 -> "bad data in file"
        5 -> "unknown section (newer file?)"
        else -> "bad call ($code)"
    }
}
