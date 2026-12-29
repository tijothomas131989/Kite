package app.kite.probe.check

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * Question 6: Kite as the home screen, only while the helper tests it. The
 * home entry is a switched-off alias of the main screen (field-test manifest),
 * so turning it off always gives the old home screen back. If Kite keeps
 * closing while it is the home screen, it turns itself off.
 */
object HomeTest {
    private const val ALIAS = "app.kite.probe.HomeAlias"
    private const val PREFS = "car_check"
    private const val STARTS = "unclean_starts"

    private fun alias(context: Context) = ComponentName(context.packageName, ALIAS)

    fun enabled(context: Context): Boolean =
        runCatching { context.packageManager.getComponentEnabledSetting(alias(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }.getOrDefault(false)

    fun set(context: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        context.packageManager.setComponentEnabledSetting(alias(context), state, PackageManager.DONT_KILL_APP)
        CarCheck.event(context, if (on) "home_offered" else "home_given_back")
    }

    private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** True when pressing Home opens Kite. */
    fun isHome(context: Context): Boolean =
        context.packageManager.resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName

    /** Android's own question "which home app?", where the unit has one. */
    fun chooser(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = context.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
            }
        }
        val settings = Intent(Settings.ACTION_HOME_SETTINGS)
        return if (settings.resolveActivity(context.packageManager) != null) settings else homeIntent()
    }

    fun report(context: Context, note: String) {
        val lines = CarCheck.answers["home"].orEmpty().lines().filter { it.isNotBlank() }.takeLast(5)
        CarCheck.answer(context, "home", (lines + note).joinToString("\n"))
    }

    /** MainActivity was started by the Home button or at startup. */
    fun startedAsHome(context: Context) {
        val upMin = SystemClock.elapsedRealtime() / 60_000
        CarCheck.event(context, "started_as_home", "unit up $upMin min")
        if (SystemClock.elapsedRealtime() < 5 * 60_000 && CarCheck.answers["home"]?.contains(AFTER_RESTART) != true) {
            report(context, "$AFTER_RESTART (unit up ${SystemClock.elapsedRealtime() / 1000} s).")
        }
    }

    private const val AFTER_RESTART = "Kite came up by itself after a restart"

    /** Called at every app start: a home screen that keeps closing must give up. */
    fun guard(context: Context) {
        if (!enabled(context)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val starts = prefs.getInt(STARTS, 0) + 1
        prefs.edit().putInt(STARTS, starts).commit()
        if (starts >= 4) {
            set(context, false)
            report(context, "Kite closed $starts times in a row as home screen and switched it off.")
        }
        Handler(Looper.getMainLooper()).postDelayed({ prefs.edit().putInt(STARTS, 0).apply() }, 20_000)
    }

    /** Every app the unit can open, so Kite as home never traps anyone. */
    fun apps(context: Context): List<Pair<String, Intent>> {
        val pm = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = runCatching {
            if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.queryIntentActivities(query, 0)
        }.getOrDefault(emptyList())
        return found.mapNotNull { r ->
            val a = r.activityInfo ?: return@mapNotNull null
            if (a.packageName == context.packageName) return@mapNotNull null
            val label = runCatching { r.loadLabel(pm).toString() }.getOrDefault(a.packageName)
            label to Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.packageName, a.name)
        }.sortedBy { it.first.lowercase() }
    }
}
