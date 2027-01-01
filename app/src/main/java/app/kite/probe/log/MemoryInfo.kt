package app.kite.probe.log

import android.app.ActivityManager
import android.content.Context

/** One line about memory, for the camera log before each camera opens. */
object MemoryInfo {
    fun line(context: Context): String {
        val am = context.getSystemService(ActivityManager::class.java) ?: return "Memory: unknown"
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
        return "Memory: ${mi.availMem / 1_048_576} MB free of ${mi.totalMem / 1_048_576} MB" +
            (if (mi.lowMemory) " (LOW)" else "") +
            ", low mark ${mi.threshold / 1_048_576} MB; app uses $used of ${rt.maxMemory() / 1_048_576} MB (class ${am.memoryClass} MB)"
    }
}
