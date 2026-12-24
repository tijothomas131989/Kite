package app.kite.probe.footage

import android.content.Context
import android.net.Uri
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.KeyPicker
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.domain.usecase.RoadTables
import app.kite.probe.domain.usecase.SplatBuilder
import app.kite.probe.domain.usecase.SplatCloud
import app.kite.probe.domain.usecase.SplatStore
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
 * their points go into the [WorldGrid] (the road and where things stand) and, for what stands,
 * into the [SplatCloud] (D95), at the car's pose from the [FootageTrack]. Splats the car has
 * left behind go to the video's [SplatStore] every few metres; the reality view reads both as
 * they come, so the world appears while the video plays. Views where no
 * road line is found are left out (logged). Tiles the car has left are packed as it goes. The
 * result is kept as a `.kworld` file in the app's cache ([WorldStore]), so the video opens with
 * its world at once next time.
 */
object WorldJob {
    /** Every view: three a camera. Fewer views build faster and see less to the sides. */
    val ALL_VIEWS = IntArray(DepthViews.ALL.size) { it }

    /** Builds the world; [onProgress] gets 0..1. Throws when the video or the model cannot be read. */
    suspend fun build(context: Context, uri: Uri, track: FootageTrack, splats: SplatCloud, store: SplatStore, views: IntArray = ALL_VIEWS, onProgress: (Float) -> Unit): KWorld.World =
        GlFrames.onOwnThread { buildOnThread(context, uri, track, splats, store, views, onProgress) }

    private suspend fun buildOnThread(context: Context, uri: Uri, track: FootageTrack, splats: SplatCloud, store: SplatStore, views: IntArray, onProgress: (Float) -> Unit): KWorld.World {
        val gl = GlFrames()
        try {
            DepthModel.open(context).use { model ->
                FrameDecoder(context, uri, gl).use { dec -> return pass(dec, gl, model, track, splats, store, views, onProgress) }
            }
        } finally {
            gl.release()
        }
    }

    private suspend fun pass(dec: FrameDecoder, gl: GlFrames, model: DepthModel, track: FootageTrack, splats: SplatCloud, store: SplatStore, views: IntArray, onProgress: (Float) -> Unit): KWorld.World {
        AppLog.i("world", "Building the world of ${dec.description}; ${views.size} views a moment")
        val rgba = ByteBuffer.allocateDirect(DepthModel.N * 4).order(ByteOrder.nativeOrder())
        val disp = FloatArray(DepthModel.N)
        val road = RoadTables()
        val fit = RoadScale(road.capacity)
        val grid = WorldGrid()
        val builder = WorldBuilder(grid)
        val splatter = SplatBuilder(splats)
        val out = ByteBuffer.allocate(splats.capacity * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var rx = Float.NaN; var ry = 0f
        fun retire(x: Float, y: Float, farM: Float) = synchronized(splats) {
            out.clear()
            val n = splats.retire(x, y, farM, out)
            out.flip()
            store.append(out, n)
        }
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
            synchronized(splats) { splats.drove(pose[0], pose[1], pose[2]) }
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
                    synchronized(splats) { splatter.addView(v, disp, fit, rgba, pose[0], pose[1], pose[2]) }
                }
            }
            synchronized(splats) { splats.sweep() }
            // Splats the car has left behind go to the store; a full working set too.
            if (rx.isNaN() || kotlin.math.hypot(pose[0] - rx, pose[1] - ry) > RETIRE_EVERY_M || splats.count > splats.capacity * 0.9f) {
                retire(pose[0], pose[1], if (splats.count > splats.capacity * 0.9f) RETIRE_FULL_M else RETIRE_SPLATS_M)
                rx = pose[0]; ry = pose[1]
            }
            grid.retireFar(pose[0], pose[1], RETIRE_M)
            onProgress((sec / duration).toFloat().coerceIn(0f, 0.99f))
        }
        grid.finish()
        retire(0f, 0f, 0f)
        store.finish()
        onProgress(1f)
        val ms = (System.nanoTime() - started) / 1_000_000
        val used = views.joinToString(" ") { "${DepthViews.ALL[it].cam.name[0].uppercaseChar()}${DepthViews.ALL[it].yawDeg.toInt()}:${fittedPerView[it]}" }
        AppLog.i(
            "world",
            "World built in ${ms / 1000} s: $moments moments, ${grid.points} points, ${grid.tiles().size} tiles; " +
                "${store.splats} splats in ${store.chunks} chunks (${splats.swept} on our path dropped, ${splats.coarser} coarser views left out, ${splats.refused} refused); " +
                "model ${if (runs > 0) modelMs / runs else 0} ms a view; road fit per view (of $moments): $used",
        )
        return KWorld.World(grid, null)
    }

    /** Every this many metres the splats farther than [RETIRE_SPLATS_M] from the car go to the store. */
    private const val RETIRE_EVERY_M = 8f
    private const val RETIRE_SPLATS_M = 15f
    /** When the working set is nearly full, all but this near go. */
    private const val RETIRE_FULL_M = 6f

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

    /** The video's splats (D95), next to its world: `<id>.ksplat`, written as `<id>.ksplat.part` until finished. */
    fun splatFile(context: Context, uri: Uri, durationSec: Float): File = File(file(context, uri, durationSec).path.removeSuffix(".kworld") + ".ksplat")

    /** The video's finished splats, or null (none, or damaged: then deleted, to be built again). */
    fun openSplats(context: Context, uri: Uri, durationSec: Float): SplatStore? {
        val f = splatFile(context, uri, durationSec)
        if (!f.isFile) return null
        return runCatching { SplatStore.open(f) }
            .onFailure { AppLog.i("world", "Saved splats not used (${it.message}); building them again"); f.delete() }
            .getOrNull()
    }

    /** A new store for the video's splats, at the `.part` name until [keepSplats]. */
    fun newSplats(context: Context, uri: Uri, durationSec: Float): SplatStore =
        SplatStore.create(File(splatFile(context, uri, durationSec).path + ".part"))

    /** A half-built store goes. */
    fun dropSplats(context: Context, uri: Uri, durationSec: Float) {
        File(splatFile(context, uri, durationSec).path + ".part").delete()
    }

    /** The finished splats under their own name. */
    fun keepSplats(context: Context, uri: Uri, durationSec: Float) {
        val f = splatFile(context, uri, durationSec)
        if (!File(f.path + ".part").renameTo(f)) error("could not save the splats")
        AppLog.i("world", "Splats saved: ${f.length() / 1024} KB")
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
