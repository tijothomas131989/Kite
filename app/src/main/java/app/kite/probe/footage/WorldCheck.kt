package app.kite.probe.footage

import android.content.Context
import android.net.Uri
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.SplatCloud
import app.kite.probe.domain.usecase.SplatNear
import app.kite.probe.domain.usecase.SplatStore
import app.kite.probe.domain.usecase.LiveMesh
import app.kite.probe.domain.usecase.MeshGeometry
import app.kite.probe.domain.usecase.MeshMoment
import app.kite.probe.domain.usecase.MeshStore
import app.kite.probe.domain.usecase.ViewBudget
import app.kite.probe.log.AppLog
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Debug-build check of the whole world path on the device (D102), as the reality view runs it:
 * the movement read ([FootageReader]), the depth model, [WorldJob] building the splats, the
 * store, and the pick the GPU view draws from ([SplatNear]). CI runs it on an emulator with the
 * development clip (tools/footage_check.sh) and renders the splats it wrote on the computer.
 *
 * Logs under tag "worldcheck" (the builder's own lines under "world"); all splats go to
 * files/shot/splats.bin as [SplatCloud.pack] writes them (little-endian).
 */
object WorldCheck {
    private var out: java.io.PrintWriter? = null

    /** To the log and to files/shot/worldcheck.txt (the emulator's log buffer can lose early lines). */
    private fun say(msg: String) {
        AppLog.i("worldcheck", msg)
        out?.let { it.println(msg); it.flush() }
    }

    fun start(context: Context, file: File) {
        Thread({
            out = runCatching { java.io.PrintWriter(File(file.parentFile, "worldcheck.txt")) }.getOrNull()
            runCatching { run(context.applicationContext, file) }
                .onFailure { say("World check failed: ${it.javaClass.simpleName}: ${it.message}") }
        }, "kite-world-check").start()
    }

    private fun run(context: Context, file: File) = runBlocking {
        val uri = Uri.fromFile(file)
        say("World check of ${file.name} (${file.length()} bytes), builder ${WorldStore.BUILDER}")
        val t0 = System.nanoTime()
        val track = FootageTrack()
        FootageReader.read(context, uri, track) { }
        say("Movement read: ${track.size} rows in ${(System.nanoTime() - t0) / 1_000_000} ms")
        File(file.parentFile, "track.csv").printWriter().use { w ->
            w.println("t,x,y,heading")
            for (i in 0 until track.size) w.println("${track.timeAt(i)},${track.xAt(i)},${track.yAt(i)},${track.headingAt(i)}")
        }
        val storeFile = File(file.parentFile, "check.ksplat")
        storeFile.delete()
        val splats = SplatCloud()
        val t1 = System.nanoTime()
        val meshFile = File(file.parentFile, "check.kmesh")
        val mesh = MeshStore.create(meshFile)
        val world = SplatStore.create(storeFile).use { store ->
            val watch = WorldJob.Watch(sec = { 0f }, playing = { false }, readDone = { true }, readFailed = { false })
            var shown = -1
            // The four most useful views a moment (as a slow device does while behind): the
            // emulator's CPU is slow, and the whole path is still run.
            val views = ViewBudget().order.copyOf(CHECK_VIEWS)
            val w = WorldJob.build(context, uri, track, splats, store, mesh, watch, views) { p ->
                val pc = (p * 10).toInt()
                if (pc != shown) { shown = pc; say("built ${pc * 10} %") }
            }
            say("World built in ${(System.nanoTime() - t1) / 1_000_000} ms: ${store.splats} splats in ${store.chunks} chunks, ${w.grid.tiles().size} road tiles; live mesh ${mesh.count} moments, ${mesh.bytes / 1024} KB")
            // The live mesh (D108) as the GPU view would draw it, at the same places.
            val geo = MeshGeometry()
            val mv = ByteBuffer.allocateDirect(LiveMesh.MAX_VERTS * LiveMesh.VERT_FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val mi = ByteBuffer.allocateDirect(LiveMesh.MAX_INDICES * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            val mm = MeshMoment()
            val mp = FloatArray(6)
            for (sec in floatArrayOf(3f, 8f, 13f, 17.5f)) {
                if (!track.at(sec, mp)) continue
                val i = mesh.find(sec, mp[0], mp[1], MESH_NEAR_M)
                if (i < 0) { say("at $sec s: no mesh moment"); continue }
                val t0m = System.nanoTime()
                mesh.read(i, mm)
                val n = geo.build(mm, mv, mi)
                say("at $sec s: mesh of ${"%.2f".format(mesh.time(i))} s, ${mm.views} views, ${geo.vertices} vertices, ${n / 3} triangles in ${(System.nanoTime() - t0m) / 1_000_000} ms")
            }
            // What the GPU view would draw, at a few places along the drive.
            val buf = ByteBuffer.allocateDirect(SPLAT_GPU * SplatCloud.BYTES).order(ByteOrder.nativeOrder())
            var order = IntArray(0)
            val pose = FloatArray(6)
            for (sec in floatArrayOf(3f, 8f, 13f, 17.5f)) {
                if (!track.at(sec, pose)) { say("no pose at $sec s"); continue }
                val (n, o) = SplatNear.gather(store, null, pose[0], pose[1], NEAR_M, SPLAT_GPU, buf, order)
                order = o
                say("at $sec s (${"%.1f".format(pose[0])}, ${"%.1f".format(pose[1])}): $n splats to draw within $NEAR_M m")
            }
            // All of them, for the computer.
            File(file.parentFile, "splats.bin").outputStream().buffered().use { out ->
                val one = ByteBuffer.allocate(CHUNK_MAX * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until store.chunks) {
                    one.clear()
                    if (store.count(i) > CHUNK_MAX) continue
                    store.load(i, one)
                    out.write(one.array(), 0, one.position())
                }
            }
            w
        }
        mesh.close()
        meshFile.delete()
        storeFile.delete()
        say("World check done: ${world.grid.tiles().size} tiles, splats written")
    }

    private const val SPLAT_GPU = 400_000  // as RealityThread
    private const val NEAR_M = 40f  // as RealityThread
    private const val MESH_NEAR_M = 8f  // as RealityThread
    private const val CHUNK_MAX = 65_536
    private const val CHECK_VIEWS = 4
}
