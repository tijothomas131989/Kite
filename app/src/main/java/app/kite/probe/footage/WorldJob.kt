package app.kite.probe.footage

import android.content.Context
import android.net.Uri
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.KeyPicker
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.domain.usecase.RoadTables
import app.kite.probe.domain.usecase.WorldBuilder
import app.kite.probe.domain.usecase.WorldGrid
import app.kite.probe.log.AppLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Builds one video's measured world (D93, REALITY-PLAN V3.3), in the background after its
 * movement is read. A second pass over the frames: at each key moment ([KeyPicker]) the chosen
 * flat views go through the depth model, get their metric scale from the road ([RoadScale]) and
 * their points go into the [WorldGrid] at the car's pose from the [FootageTrack]. Views where no
 * road line is found are left out (logged). Tiles the car has left are packed as it goes. The
 * result is kept as a `.kworld` file in the app's cache ([WorldStore]), so the video opens with
 * its world at once next time.
 */
object WorldJob {
    /** Every view: three a camera. Fewer views build faster and see less to the sides. */
    val ALL_VIEWS = IntArray(DepthViews.ALL.size) { it }

    /** Builds the world; [onProgress] gets 0..1. Throws when the video or the model cannot be read. */
    suspend fun build(context: Context, uri: Uri, track: FootageTrack, views: IntArray = ALL_VIEWS, onProgress: (Float) -> Unit): KWorld.World =
        GlFrames.onOwnThread { buildOnThread(context, uri, track, views, onProgress) }

    private suspend fun buildOnThread(context: Context, uri: Uri, track: FootageTrack, views: IntArray, onProgress: (Float) -> Unit): KWorld.World {
        val gl = GlFrames()
        try {
            DepthModel.open(context).use { model ->
                FrameDecoder(context, uri, gl).use { dec -> return pass(dec, gl, model, track, views, onProgress) }
            }
        } finally {
            gl.release()
        }
    }

    private suspend fun pass(dec: FrameDecoder, gl: GlFrames, model: DepthModel, track: FootageTrack, views: IntArray, onProgress: (Float) -> Unit): KWorld.World {
        AppLog.i("world", "Building the world of ${dec.description}; ${views.size} views a moment")
        val rgba = ByteBuffer.allocateDirect(DepthModel.N * 4).order(ByteOrder.nativeOrder())
        val disp = FloatArray(DepthModel.N)
        val road = RoadTables()
        val fit = RoadScale(road.capacity)
        val grid = WorldGrid()
        val builder = WorldBuilder(grid)
        val keys = KeyPicker()
        val pose = FloatArray(6)
        val fittedPerView = IntArray(DepthViews.ALL.size)
        var moments = 0; var runs = 0; var modelMs = 0L
        val started = System.nanoTime()
        val duration = dec.durationSec.coerceAtLeast(0.1f)
        while (true) {
            val sec = dec.next(null)
            if (sec < 0) break
            if (!track.at(sec.toFloat(), pose)) continue
            grid.drove(pose[0], pose[1], pose[2])
            if (!keys.take(pose[0], pose[1], pose[2])) continue
            moments++
            for (vi in views) {
                val v = DepthViews.ALL[vi]
                gl.view(v, rgba)
                model.run(rgba, disp)
                runs++; modelMs += model.lastMs
                if (fit.fit(disp, road.idx[vi], road.invZ[vi], road.count[vi])) {
                    fittedPerView[vi]++
                    builder.addView(v, disp, fit, rgba, pose[0], pose[1], pose[2])
                }
            }
            grid.retireFar(pose[0], pose[1], RETIRE_M)
            onProgress((sec / duration).toFloat().coerceIn(0f, 0.99f))
        }
        grid.finish()
        onProgress(1f)
        val ms = (System.nanoTime() - started) / 1_000_000
        val used = views.joinToString(" ") { "${DepthViews.ALL[it].cam.name[0].uppercaseChar()}${DepthViews.ALL[it].yawDeg.toInt()}:${fittedPerView[it]}" }
        AppLog.i(
            "world",
            "World built in ${ms / 1000} s: $moments moments, ${grid.points} points, ${grid.tiles().size} tiles; " +
                "model ${if (runs > 0) modelMs / runs else 0} ms a view; road fit per view (of $moments): $used",
        )
        return KWorld.World(grid, null)
    }

    /** Tiles farther than this from the car are packed. */
    private const val RETIRE_M = 30f
}

/**
 * Where built worlds are kept (D93): `cache/worlds/<id>.kworld`, one per video, named by a hash
 * of the video's address and length (no names or places in the file name). In the cache, as
 * they can always be built again; never in backups. Writes are atomic (temporary file, then
 * rename), so a cut write never leaves a broken world.
 */
object WorldStore {
    private fun dir(context: Context) = File(context.cacheDir, "worlds")

    fun file(context: Context, uri: Uri, durationSec: Float): File {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(uri.toString().toByteArray())
        md.update("%.2f".format(java.util.Locale.ROOT, durationSec).toByteArray())
        val id = md.digest().take(12).joinToString("") { "%02x".format(it) }
        return File(dir(context), "$id.kworld")
    }

    fun load(context: Context, uri: Uri, durationSec: Float): KWorld.World? {
        val f = file(context, uri, durationSec)
        if (!f.isFile) return null
        return runCatching { f.inputStream().buffered().use { KWorld.read(it) } }
            .onFailure { AppLog.i("world", "Saved world not used (${it.message}); building it again"); f.delete() }
            .getOrNull()
    }

    fun save(context: Context, uri: Uri, durationSec: Float, world: KWorld.World) {
        val f = file(context, uri, durationSec)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".part")
        tmp.outputStream().buffered().use { KWorld.write(world, it) }
        if (!tmp.renameTo(f)) { tmp.delete(); error("could not save the world file") }
        AppLog.i("world", "World saved: ${f.length() / 1024} KB")
    }
}
