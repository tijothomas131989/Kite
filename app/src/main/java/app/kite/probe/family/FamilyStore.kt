package app.kite.probe.family

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.FamilyMember
import app.kite.probe.domain.usecase.FamilyRules

/**
 * Connect to family (D71): this device's role and the family list, in prefs `family`
 * on this device (and in backups). No account and no server.
 */
object FamilyStore {
    const val PREFS = "family"

    var members by mutableStateOf<List<FamilyMember>>(emptyList())
        private set
    /** True when this device is the car tablet (the hub); else a family phone or tablet. */
    var isCarTablet by mutableStateOf(false)
        private set
    var roleChosen by mutableStateOf(false)
        private set

    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        members = FamilyRules.decode(p.getString("members", "") ?: "")
        roleChosen = p.contains("car_tablet")
        isCarTablet = p.getBoolean("car_tablet", false)
    }

    fun setCarTablet(context: Context, on: Boolean) {
        isCarTablet = on
        roleChosen = true
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("car_tablet", on).apply()
    }

    fun save(context: Context, m: FamilyMember): String? =
        FamilyRules.save(members, m).fold({ set(context, it); null }, { it.message })

    fun remove(context: Context, id: String) = set(context, FamilyRules.remove(members, id))

    private fun set(context: Context, list: List<FamilyMember>) {
        members = list
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("members", FamilyRules.encode(list)).apply()
    }
}
