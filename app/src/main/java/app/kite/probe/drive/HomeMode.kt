package app.kite.probe.drive

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import app.kite.probe.log.AppLog
import app.kite.probe.ui.safeStart

/**
 * Kite as the unit's home screen, so it is there when the car starts. Offered
 * only when switched on; switching off gives the old home screen back.
 */
object HomeMode {
    private const val PREFS = "home_mode"

    private fun alias(context: Context) = ComponentName(context.packageName, "app.kite.probe.HomeAlias")

    fun isOffered(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(alias(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    private fun offer(context: Context, on: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            alias(context),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        AppLog.i("home", if (on) "Kite offered as home screen" else "Kite no longer a home screen")
    }

    /** True when the Home button now opens Kite. */
    fun isHome(context: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == context.packageName
    }

    /** Offers Kite as a home screen and opens Android's question about which one to use. */
    fun turnOn(context: Context) {
        offer(context, true)
        ask(context)
    }

    fun turnOff(context: Context) {
        offer(context, false)
        if (isHome(context)) ask(context)
    }

    /** Android's own place to choose the home screen; units differ, so each is tried in turn. */
    fun ask(context: Context) {
        if (Build.VERSION.SDK_INT >= 29 && context is Activity) {
            val roles = context.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                if (runCatching { context.startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 7) }.isSuccess) return
            }
        }
        val settings = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (settings.resolveActivity(context.packageManager) != null && runCatching { context.startActivity(settings) }.isSuccess) return
        safeStart(context, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "the home screen chooser")
    }

    /**
     * A home screen that keeps crashing would lock the unit. So: four starts in a
     * row that each end within twenty seconds make Kite stop offering itself.
     */
    fun guard(context: Context) {
        if (!isOffered(context)) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val starts = p.getInt("unclean", 0) + 1
        if (starts >= 4) {
            offer(context, false)
            p.edit().putInt("unclean", 0).apply()
            AppLog.i("home", "Kite kept closing: the old home screen is back")
            return
        }
        p.edit().putInt("unclean", starts).commit()
        Handler(Looper.getMainLooper()).postDelayed({ p.edit().putInt("unclean", 0).apply() }, 20_000)
    }

    data class App(val label: String, val intent: Intent)

    /** The apps on the unit, so Kite as home screen never locks anyone out of them. */
    fun apps(context: Context): List<App> {
        val pm = context.packageManager
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = pm.queryIntentActivities(launchable, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                App(
                    it.loadLabel(pm).toString(),
                    Intent(launchable).setClassName(it.activityInfo.packageName, it.activityInfo.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            .sortedBy { it.label.lowercase() }
        return listOf(App("Android settings", Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) + found
    }
}
