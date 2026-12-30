package app.kite.probe.family

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.FamilyMember
import app.kite.probe.domain.usecase.FamilyRules

/**
 * Connect to family (D71): the family list, in prefs `family` on this device (and
 * in backups). No account and no server. What this device is (car screen or
 * phone) lives in [CarLink] (D157).
 */
object FamilyStore {
    const val PREFS = "family"

    var members by mutableStateOf<List<FamilyMember>>(emptyList())
        private set

    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        members = FamilyRules.decode(p.getString("members", "") ?: "")
    }

    fun save(context: Context, m: FamilyMember): String? =
        FamilyRules.save(members, m).fold({ set(context, it); null }, { it.message })

    fun remove(context: Context, id: String) = set(context, FamilyRules.remove(members, id))

    private fun set(context: Context, list: List<FamilyMember>) {
        members = list
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("members", FamilyRules.encode(list)).apply()
    }
}
