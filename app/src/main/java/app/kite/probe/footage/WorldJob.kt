package app.kite.probe.footage

import android.content.Context
import android.net.Uri
import app.kite.probe.domain.usecase.BuildOrder
import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.ViewBudget
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.KeyPicker
import app.kite.probe.domain.usecase.LiveMesh
import app.kite.probe.domain.usecase.MeshMoment
import app.kite.probe.domain.usecase.MeshStore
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Builds one video's measured world (D93, REALITY-PLAN V3.3), in the background while its
 * movement is read, where the video is watched first ([BuildOrder], V4.1). A second pass over the frames: at each key moment ([KeyPicker]) the chosen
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

    /**
     * Where the viewer is, read by the builder: the video's time, whether it plays, whether the
     * movement is read to the end, and whether the reading stopped on an error (then only the
     * part read is built). Set by the screen.
     */
    class Watch(
        val sec: () -> Float,
        val playing: () -> Boolean,
        val readDone: () -> Boolean,
        val readFailed: () -> Boolean = { false },
    )

    /**
     * Builds the world, where [watch] is first (REALITY-PLAN V4.1), while the movement is still
     * being read; [onProgress] gets the share built, 0..1. Throws when the video or the model
     * cannot be read.
     */
    suspend fun build(context: Context, uri: Uri, track: FootageTrack, splats: SplatCloud, store: SplatStore, mesh: MeshStore, watch: Watch, views: IntArray = ALL_VIEWS, full: Boolean = false, onProgress: (Float) -> Unit): KWorld.World =
        GlFrames.onOwnThread {
            // Behind the reading and the video: those must stay smooth.
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            buildOnThread(context, uri, track, splats, store, mesh, watch, views, full, onProgress)
        }

    /**
     * Moments of the last build that got fewer than all its views (the budget while playing,
     * D106). Above 0, the world is built again with every view after it (D127, [build] with full).
     */
    @Volatile var lastThin = 0; private set

    private suspend fun buildOnThread(context: Context, uri: Uri, track: FootageTrack, splats: SplatCloud, store: SplatStore, mesh: MeshStore, watch: Watch, views: IntArray, full: Boolean, onProgress: (Float) -> Unit): KWorld.World {
        val gl = GlFrames()
        try {
            DepthModel.open(context).use { model ->
                // Some devices run only so many video decoders at once (the reading has one, the
                // player another): then this one waits for the reading to end.
                val dec = try {
                    FrameDecoder(context, uri, gl)
                } catch (e: Exception) {
                    if (watch.readDone() || watch.readFailed()) throw e
                    AppLog.i("world", "Second decoder not started (${e.message}); the world waits for the reading")
                    while (!watch.readDone() && !watch.readFailed()) delay(500)
                    FrameDecoder(context, uri, gl)
                }
                val fuser = Executors.newSingleThreadExecutor { r ->
                    Thread({
                        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                        r.run()
                    }, "kite-fuse")
                }
                try {
                    dec.use { return pass(it, gl, model, fuser, track, splats, store, mesh, watch, views, full, onProgress) }
                } finally {
                    // Stopped half way: what the fuse thread still does finishes before all is let go.
                    fuser.shutdown()
                    runCatching { fuser.awaitTermination(5, TimeUnit.SECONDS) }
                }
            }
        } finally {
            gl.release()
        }
    }

    private suspend fun pass(dec: FrameDecoder, gl: GlFrames, model: DepthModel, fuser: ExecutorService, track: FootageTrack, splats: SplatCloud, store: SplatStore, mesh: MeshStore, watch: Watch, views: IntArray, full: Boolean, onProgress: (Float) -> Unit): KWorld.World {
        AppLog.i("world", "Building the world of ${dec.description}; ${views.size} views a moment${if (full) ", every one at every moment (D127)" else ""}, where the video is watched first")
        var thin = 0
        // Two of each (D128): while one view is fused into the world on the fuse thread, the
        // next one's picture is cut out and its depth found here.
        val road = RoadTables()
        val rgbaB = Array(2) { ByteBuffer.allocateDirect(DepthModel.N * 4).order(ByteOrder.nativeOrder()) }
        val dispB = Array(2) { FloatArray(DepthModel.N) }
        val fitB = Array(2) { RoadScale(road.capacity) }
        val pending = arrayOfNulls<Future<*>>(2)
        fun waitFor(b: Int) { pending[b]?.get(); pending[b] = null }
        var slot = 0
        val grid = WorldGrid()
        val builder = WorldBuilder(grid)
        val splatter = SplatBuilder(splats)
        val moment = MeshMoment()
        val out = ByteBuffer.allocate(RETIRE_BUFFER * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var rx = Float.NaN; var ry = 0f
        fun retire(x: Float, y: Float, farM: Float) = synchronized(splats) {
            do {
                out.clear()
                val n = splats.retire(x, y, farM, out)
                out.flip()
                if (n > 0) store.append(out, n)
            } while (splats.hasFar(x, y, farM))
        }
        val keys = KeyPicker(KEY_MIN_M)
        val budget = ViewBudget()
        var viewsUsed = 0L
        val pose = FloatArray(6)
        val fittedPerView = IntArray(DepthViews.ALL.size)
        var moments = 0; var runs = 0; var modelMs = 0L; var jumps = 0
        // Where a view's time goes, ns summed over all views (D125): picture, model input, model,
        // road fit, world grid, splats (and the wait for the view's lock), live mesh.
        val stage = LongArray(8)
        val started = System.nanoTime()
        val duration = dec.durationSec.coerceAtLeast(0.1f)
        val order = BuildOrder(duration)
        var at = -1f          // the decoder's last frame
        var drovenTo = 0f     // our car's path is marked to here
        var lead = 0f
        while (!order.done) {
            currentCoroutineContext().ensureActive()
            val readTo = if (watch.readDone()) duration else track.readToSec()
            // The reading stopped: past what it read there is no movement, so nothing to build.
            if (watch.readFailed() && !watch.readDone()) order.markFrom(order.spanOf(readTo) + 1)
            // Where our car drove nothing stands: its whole path as far as read, before any
            // splat is made there.
            while (drovenTo <= readTo && track.at(drovenTo, pose)) {
                grid.drove(pose[0], pose[1], pose[2])
                synchronized(splats) { splats.drove(pose[0], pose[1], pose[2]) }
                drovenTo += DROVE_STEP_S
            }
            val w = watch.sec()
            val span = order.next(at, w, if (watch.playing()) lead else 0f, readTo)
            if (span < 0) { delay(WAIT_MS); continue }
            val start = order.startOf(span)
            val end = order.endOf(span)
            if (at < 0f || at < start - CONTIGUOUS_S || at > start + CONTIGUOUS_S) {
                // Another part of the video: what was being built goes to the store first.
                retire(0f, 0f, -1f)
                dec.seekTo(start)
                keys.reset()
                rx = Float.NaN
                jumps++
            }
            val spanStarted = System.nanoTime()
            var ended = false
            while (true) {
                val sec = dec.next(null, start.toDouble())
                if (sec < 0) { ended = true; break }
                at = sec.toFloat()
                if (track.at(at, pose) && keys.take(pose[0], pose[1], pose[2])) {
                    moments++
                    synchronized(splats) { splats.moment = moments }
                    // While playing: only the views that fit before the car reaches the next moment (D103, D106).
                    val want = if (full) views.size else budget.count(watch.playing(), at - watch.sec(), pose[3], keys.minM)
                    moment.begin(at, pose[0], pose[1], pose[2])
                    var done = 0
                    for (vi in budget.order) {
                        if (done >= want) break
                        if (vi !in views) continue
                        done++
                        val v = DepthViews.ALL[vi]
                        val b = slot
                        slot = 1 - slot
                        val v0 = System.nanoTime()
                        waitFor(b)
                        val rgba = rgbaB[b]; val disp = dispB[b]; val fit = fitB[b]
                        val vw = System.nanoTime()
                        gl.view(v, rgba)
                        val v1 = System.nanoTime()
                        model.run(rgba, disp)
                        val v2 = System.nanoTime()
                        runs++; modelMs += model.lastMs
                        stage[0] += v1 - vw; stage[1] += model.lastPrepNs; stage[2] += v2 - v1 - model.lastPrepNs
                        val ok = fit.fit(disp, road.idx[vi], road.invZ[vi], road.count[vi])
                        stage[3] += System.nanoTime() - v2
                        if (ok) {
                            fittedPerView[vi]++
                            val cx = pose[0]; val cy = pose[1]; val ch = pose[2]
                            // Fused on the fuse thread, while the next view is made here (D128).
                            pending[b] = fuser.submit(Runnable {
                                val f0 = System.nanoTime()
                                builder.addView(v, disp, fit, rgba, cx, cy, ch)
                                val f1 = System.nanoTime()
                                stage[4] += f1 - f0
                                var f3 = f1
                                synchronized(splats) {
                                    val f2 = System.nanoTime()
                                    stage[6] += f2 - f1
                                    splatter.addView(v, disp, fit, rgba, cx, cy, ch)
                                    f3 = System.nanoTime()
                                    stage[5] += f3 - f2
                                }
                                LiveMesh.fill(vi, v, disp, fit, rgba, moment)
                                stage[7] += System.nanoTime() - f3
                            })
                        }
                        budget.record((System.nanoTime() - v0) / 1e6f)
                    }
                    // The moment is whole only when its last views are fused.
                    waitFor(0); waitFor(1)
                    viewsUsed += done
                    if (done < views.size) thin++
                    // The moment's surfaces for the live mesh (D108).
                    if (moment.views > 0) mesh.append(moment)
                    msPerView = budget.msPerView
                    viewsPerMoment = done
                    if (moments % STAGES_EVERY == 1) stages = stageText(stage, runs)
                    // What the car has left behind goes to the store; a full working set too.
                    val cloudFull = splats.full
                    if (rx.isNaN() || kotlin.math.hypot(pose[0] - rx, pose[1] - ry) > RETIRE_EVERY_M || cloudFull) {
                        retire(pose[0], pose[1], if (cloudFull) RETIRE_FULL_M else RETIRE_SPLATS_M)
                        rx = pose[0]; ry = pose[1]
                    }
                    grid.retireFar(pose[0], pose[1], RETIRE_M)
                }
                if (at >= end - 1e-3f) break
            }
            if (ended) order.markFrom(span) else order.markBuilt(span)
            // Keep up with the viewer: a jump lands as far ahead as a span takes to build.
            val took = (System.nanoTime() - spanStarted) / 1e9f
            lead = (took * order.spanS * 1.3f).coerceIn(0.5f, MAX_LEAD_S)
            // Moments stay KEY_MIN_M apart (D106): wider, the surfaces stop fusing (clip B with 12
            // views: 93,305 splats at 1 m, 43,718 at 2 m), so a slow device builds slower, not thinner.
            // How long the rest will take, from how fast spans were built lately.
            spanMs = if (spanMs <= 0f) took * 1000f else spanMs * 0.8f + took * 1000f * 0.2f
            etaSec = ((order.spans - order.builtCount) * spanMs / 1000f).toInt()
            onProgress((order.builtCount.toFloat() / order.spans).coerceIn(0f, 0.99f))
        }
        lastThin = thin
        grid.finish()
        retire(0f, 0f, -1f)
        store.finish()
        mesh.finish()
        onProgress(1f)
        val ms = (System.nanoTime() - started) / 1_000_000
        val used = views.joinToString(" ") { "${DepthViews.ALL[it].cam.name[0].uppercaseChar()}${DepthViews.ALL[it].yawDeg.toInt()}:${fittedPerView[it]}" }
        AppLog.i(
            "world",
            "World built in ${ms / 1000} s ($jumps jumps): $moments moments, ${grid.points} points, ${grid.tiles().size} tiles; " +
                "${store.splats} splats in ${store.chunks} chunks (fused from ${splats.samples} depth samples; ${splats.unconfirmed} surface cells seen by one moment only let go, ${splats.refused} votes found no free block); " +
                "live mesh ${mesh.count} moments, ${mesh.bytes / 1024} KB; $thin moments with fewer than all views; " +
                "model ${if (runs > 0) modelMs / runs else 0} ms a view, ${budget.msPerView.toInt()} ms with the cut-out, ${if (moments > 0) "%.1f".format(viewsUsed.toFloat() / moments) else "0"} views a moment; road fit per view (of $moments): $used; " +
                "ms a view: ${stageText(stage, runs)}",
        )
        return KWorld.World(grid, null)
    }

    private fun stageText(t: LongArray, runs: Int): String {
        val n = runs.coerceAtLeast(1) * 1e6
        val names = arrayOf("picture", "input", "model", "fit", "world", "splats", "lock", "mesh")
        return names.indices.joinToString(" ") { "${names[it]} ${"%.1f".format(t[it] / n)}" }
    }

    /** For the page (D103): the device's time for one view, ms, and the views the last moment got. */
    @Volatile var msPerView = 0f; private set
    @Volatile var viewsPerMoment = 0; private set
    /** Seconds the rest of the world will take at the recent pace; -1 until known. */
    @Volatile var etaSec = -1; private set
    /** Where a view's time goes on this device, ms (D125), for the page; empty until known. */
    @Volatile var stages = ""; private set
    private const val STAGES_EVERY = 5
    private var spanMs = 0f

    /** Every this many metres what is farther than [RETIRE_SPLATS_M] from the car goes to the store as splats. */
    private const val RETIRE_EVERY_M = 4f
    private const val RETIRE_SPLATS_M = 10f
    /** Splats a store chunk holds at most. */
    private const val RETIRE_BUFFER = 32_768
    /** When the working set is nearly full, all but this near go. */
    private const val RETIRE_FULL_M = 6f

    /** Tiles farther than this from the car are packed. */
    private const val RETIRE_M = 30f

    /** Key moments at least this far apart, metres (D106: fixed; wider ones do not fuse). */
    private const val KEY_MIN_M = 1f
    /** A jump lands at most this far ahead of the viewer, seconds. */
    private const val MAX_LEAD_S = 8f
    /** The decoder's last frame this near a span's start goes straight on into it, seconds. */
    private const val CONTIGUOUS_S = 0.2f
    /** Our car's path is marked at this step, seconds. */
    private const val DROVE_STEP_S = 0.1f
    /** Nothing to build yet (not read): look again after this, ms. */
    private const val WAIT_MS = 300L
}

/**
 * Where built worlds are kept (D93): `cache/worlds/<id>.kworld`, one per video, named by a hash
 * of the video's address and length (no names or places in the file name). In the cache, as
 * they can always be built again; never in backups. Writes are atomic (temporary file, then
 * rename), so a cut write never leaves a broken world.
 */
object WorldStore {
    /**
     * The builder's own version: raise it whenever what [WorldJob] makes changes (fusion,
     * colours, filters), even if the file layout stays the same. A world built by another
     * builder is never shown: it is dropped and built again (D102: the tablet kept showing the
     * splats an older APK had built for the same video).
     */
    const val BUILDER = 14
    private const val PREFIX = "b$BUILDER-"
    /** Name ending of a store being built; [FULL_PART] for the build with every view (D127). */
    const val PART = ".part"
    const val FULL_PART = ".fullpart"

    /** Marks that the video's saved world has every view at every moment (D127). */
    private fun fullFile(context: Context, uri: Uri, durationSec: Float): File = File(file(context, uri, durationSec).path.removeSuffix(".kworld") + ".full")
    fun isFull(context: Context, uri: Uri, durationSec: Float): Boolean = fullFile(context, uri, durationSec).isFile
    fun markFull(context: Context, uri: Uri, durationSec: Float) { runCatching { fullFile(context, uri, durationSec).createNewFile() } }

    private fun dir(context: Context) = File(context.cacheDir, "worlds")

    fun file(context: Context, uri: Uri, durationSec: Float): File {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(uri.toString().toByteArray())
        md.update("%.2f".format(java.util.Locale.ROOT, durationSec).toByteArray())
        val id = md.digest().take(12).joinToString("") { "%02x".format(it) }
        return File(dir(context), "$PREFIX$id.kworld")
    }

    /** Worlds and splats of other builders go (they would be shown as if new). Returns how many. */
    fun dropOld(context: Context): Int {
        val old = dir(context).listFiles()?.filter { !it.name.startsWith(PREFIX) }.orEmpty()
        var n = 0
        for (f in old) if (f.delete()) n++
        if (n > 0) AppLog.i("world", "Dropped $n saved world files of older builders; this is builder $BUILDER")
        return n
    }

    /** The video's splats (D95), next to its world: `<id>.ksplat`, written as `<id>.ksplat.part` until finished. */
    fun splatFile(context: Context, uri: Uri, durationSec: Float): File = File(file(context, uri, durationSec).path.removeSuffix(".kworld") + ".ksplat")

    /** The video's live mesh moments (D108), next to its splats: `<id>.kmesh`, `.part` until finished. */
    fun meshFile(context: Context, uri: Uri, durationSec: Float): File = File(file(context, uri, durationSec).path.removeSuffix(".kworld") + ".kmesh")

    /** The video's finished mesh moments, or null (none, or damaged: then deleted, to be built again). */
    fun openMesh(context: Context, uri: Uri, durationSec: Float): MeshStore? {
        val f = meshFile(context, uri, durationSec)
        if (!f.isFile) return null
        return runCatching { MeshStore.open(f) }
            .onFailure { AppLog.i("world", "Saved mesh not used (${it.message}); building it again"); f.delete() }
            .getOrNull()
    }

    fun newMesh(context: Context, uri: Uri, durationSec: Float, part: String = PART): MeshStore =
        MeshStore.create(File(meshFile(context, uri, durationSec).path + part))

    fun dropMesh(context: Context, uri: Uri, durationSec: Float, part: String = PART) {
        File(meshFile(context, uri, durationSec).path + part).delete()
    }

    fun keepMesh(context: Context, uri: Uri, durationSec: Float, part: String = PART) {
        val f = meshFile(context, uri, durationSec)
        if (!File(f.path + part).renameTo(f)) error("could not save the mesh")
        AppLog.i("world", "Live mesh saved: ${f.length() / 1024} KB")
    }

    /** The video's finished splats, or null (none, or damaged: then deleted, to be built again). */
    fun openSplats(context: Context, uri: Uri, durationSec: Float): SplatStore? {
        val f = splatFile(context, uri, durationSec)
        if (!f.isFile) return null
        return runCatching { SplatStore.open(f) }
            .onFailure { AppLog.i("world", "Saved splats not used (${it.message}); building them again"); f.delete() }
            .getOrNull()
    }

    /** A new store for the video's splats, at the `.part` name until [keepSplats]. */
    fun newSplats(context: Context, uri: Uri, durationSec: Float, part: String = PART): SplatStore =
        SplatStore.create(File(splatFile(context, uri, durationSec).path + part))

    /** A half-built store goes. */
    fun dropSplats(context: Context, uri: Uri, durationSec: Float, part: String = PART) {
        File(splatFile(context, uri, durationSec).path + part).delete()
    }

    /**
     * The finished splats under their own name. Over a store the view still reads: that one
     * keeps its own (now nameless) file until it is closed.
     */
    fun keepSplats(context: Context, uri: Uri, durationSec: Float, part: String = PART) {
        val f = splatFile(context, uri, durationSec)
        if (!File(f.path + part).renameTo(f)) error("could not save the splats")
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
