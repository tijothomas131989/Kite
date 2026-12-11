package app.kite.probe.camera

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.kite.probe.core.CameraAccess
import app.kite.probe.log.AppLog
import app.kite.probe.report.CameraAppInfo
import app.kite.probe.report.VideoNode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Looks for the car cameras outside the normal camera list (D40). Read-only:
 * it lists device nodes and apps, reads system properties, and never opens a
 * video device or talks to another app's service.
 */
class AccessProbe(private val context: Context) {

    /** /dev/video* nodes with driver names from sysfs. SELinux often hides them; that is a result too. */
    fun videoNodes(): List<VideoNode> {
        val names = HashMap<String, String?>()
        runCatching {
            File("/sys/class/video4linux").listFiles().orEmpty().forEach { dir ->
                names[dir.name] = runCatching { File(dir, "name").readText().trim().take(80) }.getOrNull()
            }
        }
        val fromDev = runCatching { File("/dev").list()?.filter { it.startsWith("video") } }.getOrNull()
        val candidates = (fromDev.orEmpty() + names.keys + (0..15).map { "video$it" }).toSortedSet(compareBy<String>({ it.length }, { it }))
        val out = ArrayList<VideoNode>()
        for (n in candidates) {
            val f = File("/dev/$n")
            val exists = runCatching { f.exists() }.getOrDefault(false)
            if (!exists && n !in names) continue
            out += VideoNode(
                path = f.path,
                name = names[n],
                exists = exists,
                readable = runCatching { f.canRead() }.getOrDefault(false),
                writable = runCatching { f.canWrite() }.getOrDefault(false),
            )
        }
        AppLog.i("camaccess", "Video nodes: ${out.joinToString { "${it.path}(${it.name ?: "?"}, r=${it.readable}, w=${it.writable})" }.ifEmpty { "none visible" }}")
        return out
    }

    /** Launcher apps that look like the maker's camera, 360 or DVR app. Needs the <queries> entry in the manifest. */
    fun cameraApps(): List<CameraAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching {
            if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
        }.getOrDefault(emptyList())
        val out = list.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            if (!CameraAccess.looksLikeCameraApp(pkg, label)) return@mapNotNull null
            val version = runCatching {
                if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)).versionName
                else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, 0).versionName
            }.getOrNull()
            CameraAppInfo(pkg, label, version)
        }.distinctBy { it.packageName }
        AppLog.i("camaccess", "Camera-like apps: ${out.joinToString { "${it.label} (${it.packageName})" }.ifEmpty { "none" }}")
        return out
    }

    /** Camera, AHD and 360 system properties from `getprop`. Identifiers are filtered out. */
    fun systemProps(): Map<String, String> {
        val lines = runCatching {
            val p = ProcessBuilder("getprop").redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().use { it.readLines() }
            p.waitFor(3, TimeUnit.SECONDS)
            p.destroy()
            text
        }.getOrDefault(emptyList())
        val props = CameraAccess.parseProps(lines)
        AppLog.i("camaccess", "getprop: ${lines.size} lines, ${props.size} about cameras")
        return props
    }

    /** Opens an app's start screen, for the screen capture test. */
    fun launch(packageName: String): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return runCatching {
            context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
