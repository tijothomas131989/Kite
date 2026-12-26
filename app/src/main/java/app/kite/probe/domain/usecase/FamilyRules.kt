package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.DeviceKind
import app.kite.probe.domain.model.FamilyMember

/** Rules for the family list and the files sent to family (D71). Pure, unit-tested. */
object FamilyRules {
    /** Up to six family members (settled decision in CLAUDE.md). */
    const val MAX = 6

    /** Adds or replaces a member; returns the new list, or an error to show. */
    fun save(list: List<FamilyMember>, m: FamilyMember): Result<List<FamilyMember>> {
        val name = clean(m.name)
        if (name.isEmpty()) return Result.failure(IllegalArgumentException("Type a name"))
        val member = m.copy(name = name, relation = clean(m.relation))
        val others = list.filter { it.id != m.id }
        if (others.size == list.size && list.size >= MAX) return Result.failure(IllegalArgumentException("A family has up to $MAX members"))
        if (others.any { it.name.equals(name, ignoreCase = true) }) return Result.failure(IllegalArgumentException("$name is already in the list"))
        val at = list.indexOfFirst { it.id == m.id }
        return Result.success(if (at < 0) list + member else list.toMutableList().also { it[at] = member })
    }

    fun remove(list: List<FamilyMember>, id: String) = list.filter { it.id != id }

    /** One line per member, tab-separated, for the prefs file and backups. */
    fun encode(list: List<FamilyMember>): String =
        list.joinToString("\n") { listOf(it.id, it.name, it.relation, it.device.name).joinToString("\t") }

    fun decode(text: String): List<FamilyMember> = text.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 4 || f[0].isBlank() || f[1].isBlank()) return@mapNotNull null
        FamilyMember(f[0], f[1], f[2], DeviceKind.entries.firstOrNull { it.name == f[3] } ?: DeviceKind.PHONE)
    }.distinctBy { it.id }.take(MAX).toList()

    /** A file name for something sent to family: `kite-<what>-<yyyy-mm-dd>.<ext>`, safe on every phone. */
    fun fileName(what: String, date: String, ext: String): String {
        val w = what.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "file" }.take(30)
        return "kite-$w-$date.$ext"
    }

    /** Media too big to copy at once (the phone's free space is checked too). */
    const val MAX_MEDIA_BYTES = 2_000_000_000L

    private fun clean(s: String) = s.replace(Regex("[\\t\\n\\r]"), " ").trim().take(40)
}
