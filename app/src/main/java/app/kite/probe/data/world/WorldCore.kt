package app.kite.probe.data.world

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.log.AppLog

/**
 * The Rust world core in the app (D58, docs/MAP-PLAN.md M3). It holds the ground
 * of the map tiles on screen and answers terrain questions for the car: ground
 * height, the grade of the road ahead and the slope around it. This is what the
 * car's pitch and the follow camera build on (M5, M6).
 *
 * If the native library is missing (JVM unit tests, or a build without it) every
 * answer is null and the app carries on without it. Calls are cheap and
 * allocation-free on the Rust side; safe on every GPS fix.
 */
object WorldCore {
    private const val TAG = "WorldCore"

    /** True when libkite_core.so loaded. */
    val available: Boolean by lazy {
        try {
            System.loadLibrary("kite_core")
            AppLog.i(TAG, "world core loaded")
            true
        } catch (e: UnsatisfiedLinkError) {
            AppLog.i(TAG, "world core not in this build: ${e.message}")
            false
        } catch (e: SecurityException) {
            AppLog.i(TAG, "world core blocked: ${e.message}")
            false
        }
    }

    private var handle = 0L
    private val out = FloatArray(2)

    /** Ground grids in the world now (0: no terrain answers). Compose state. */
    var grounds by mutableIntStateOf(0)
        private set

    /** Replaces the world with these map and land cover files (the tiles on screen). Returns the map files read. */
    @Synchronized
    fun load(maps: List<ByteArray>, landCovers: List<ByteArray>, label: String): Int {
        if (!available) return 0
        if (handle != 0L) WorldNative.close(handle)
        handle = WorldNative.open()
        var read = 0
        val problems = ArrayList<String>()
        for ((i, bytes) in maps.withIndex()) {
            val r = WorldNative.add(handle, bytes)
            if (r == 0) read++ else problems += "#$i ${WorldNative.addResult(r)}"
        }
        var land = 0
        for ((i, bytes) in landCovers.withIndex()) {
            val r = WorldNative.addLandCover(handle, bytes)
            if (r == 0) land++ else problems += "land cover #$i ${WorldNative.addResult(r)}"
        }
        grounds = WorldNative.grounds(handle)
        AppLog.i(
            TAG,
            "world '$label': $read of ${maps.size} map files, $grounds ground grids, $land land cover tiles" +
                if (problems.isEmpty()) "" else "; " + problems.joinToString(),
        )
        return read
    }

    /** Empties the world (no map on screen). */
    @Synchronized
    fun clear() {
        if (handle != 0L) WorldNative.close(handle)
        handle = 0L
        grounds = 0
    }

    /** Ground height in metres, or null. */
    @Synchronized
    fun heightM(lat: Double, lon: Double): Double? {
        if (handle == 0L) return null
        return WorldNative.height(handle, lat, lon).takeUnless { it.isNaN() }
    }

    /**
     * Grade of the road along [headingDeg] in percent, uphill positive: from
     * [behindM] behind the car to [aheadM] in front. The ground grid is about 30 m
     * and includes trees and roofs, so the span stays near 100 m (MAP-PLAN M5).
     */
    @Synchronized
    fun gradePercent(lat: Double, lon: Double, headingDeg: Float, aheadM: Float = 60f, behindM: Float = 40f): Float? {
        if (handle == 0L) return null
        return WorldNative.grade(handle, lat, lon, headingDeg, aheadM, behindM).takeUnless { it.isNaN() }
    }

    /** ESA WorldCover class at a point (LandCover.TREES, …), or null where no tile covers it. */
    @Synchronized
    fun landCoverAt(lat: Double, lon: Double): Int? {
        if (handle == 0L) return null
        return WorldNative.landCover(handle, lat, lon).takeIf { it != 0 }
    }

    /** Steepest ground slope around a point: percent and the downhill bearing. */
    @Synchronized
    fun slope(lat: Double, lon: Double, halfM: Float = 50f): Slope? {
        if (handle == 0L) return null
        return if (WorldNative.slope(handle, lat, lon, halfM, out)) Slope(out[0], out[1]) else null
    }

    data class Slope(val percent: Float, val downhillDeg: Float)
}
