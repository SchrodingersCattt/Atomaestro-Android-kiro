package dev.mattervis.android

/**
 * One disorder assembly (IUCr `_atom_site_disorder_assembly`) and the disorder groups that occur inside it.
 * Disorder groups are only meaningful inside their assembly, so "group 1 of A" and "group 1 of B" are independent.
 *
 * [key] is the assembly name as reported, or [UNSCOPED] for sites whose snapshot gives no assembly (older snapshots,
 * `.`, `?` or empty). Unscoped sites form ONE explicit group family; nothing is inferred about how they relate.
 * [groups] lists only groups that need a user choice (ordered "0", "." and "" are never included).
 */
data class Assembly(val key: String, val groups: List<String>) {
    val isUnscoped: Boolean get() = key == UNSCOPED

    companion object {
        const val UNSCOPED = "."

        /** Normalises a reported assembly value; missing, empty, `.` and `?` all mean "no assembly given". */
        fun normalize(raw: String?): String {
            val v = raw?.trim().orEmpty()
            return if (v.isEmpty() || v == "." || v == "?") UNSCOPED else v
        }

        /** Named assemblies in natural order, the unscoped family last. */
        val ORDER: Comparator<String> = Comparator { a, b ->
            when {
                a == b -> 0
                a == UNSCOPED -> 1
                b == UNSCOPED -> -1
                else -> Structure.GROUP_ORDER.compare(a, b)
            }
        }
    }
}

/**
 * The user's display choice: for each assembly at most one selected disorder group. An assembly without an entry
 * shows all of its groups. Choices are independent per assembly, so A1 together with B2 is expressible.
 * Immutable; changing it is a local view change and never touches the structure.
 */
data class GroupSelection(val picks: Map<String, String> = emptyMap()) {
    val isShowAll: Boolean get() = picks.isEmpty()

    /** The selected group of [assembly], or null when that assembly shows all its groups. */
    fun groupOf(assembly: String): String? = picks[Assembly.normalize(assembly)]

    /** A copy with [assembly] restricted to [group], or reset to show-all when [group] is null. Other assemblies are unchanged. */
    fun with(assembly: String, group: String?): GroupSelection {
        val key = Assembly.normalize(assembly)
        val next = LinkedHashMap(picks)
        if (group == null) next.remove(key) else next[key] = group
        return GroupSelection(next)
    }

    /**
     * Whether a site of [assembly] and [group] is drawn. Ordered sites are always drawn, whatever their assembly. A
     * disordered site is hidden only by a different choice made in ITS OWN assembly.
     */
    fun isVisible(assembly: String, group: String): Boolean {
        if (SnapshotRules.isOrderedGroup(group)) return true
        val pick = picks[Assembly.normalize(assembly)] ?: return true
        return pick == group
    }

    /** Drops choices that no longer exist in [structure] (e.g. after a commit); the rest is kept. */
    fun retainedFor(structure: Structure): GroupSelection {
        val valid = picks.filter { (a, g) -> structure.assemblies.any { it.key == a && g in it.groups } }
        return if (valid.size == picks.size) this else GroupSelection(valid)
    }

    companion object {
        val ALL = GroupSelection()

        /** Selection of one group in the unscoped family (single or unspecified assembly). */
        fun unscoped(group: String?): GroupSelection = if (group == null) ALL else ALL.with(Assembly.UNSCOPED, group)
    }
}

/** Display text for assemblies and groups; pure so it can be tested. */
object DisorderLabels {
    /**
     * Title of an assembly's control row, or null when no title is needed: a structure with a single unspecified
     * assembly keeps the compact one-row control.
     */
    fun assemblyTitle(assembly: Assembly, onlyAssembly: Boolean): String? = when {
        assembly.isUnscoped && onlyAssembly -> null
        assembly.isUnscoped -> "No assembly"
        else -> "Assembly ${assembly.key}"
    }

    fun groupLabel(group: String): String = "Group $group"

    /** Accessibility text, e.g. "Assembly A, group 1". */
    fun groupDescription(assembly: Assembly, group: String): String =
        (if (assembly.isUnscoped) "" else "Assembly ${assembly.key}, ") + (if (assembly.isUnscoped) "Group" else "group") + " $group"

    /** Compact name used in facts: "A1", "B-1", or "1" for the unscoped family. */
    fun shortName(assembly: String, group: String): String =
        if (Assembly.normalize(assembly) == Assembly.UNSCOPED) group else assembly + group
}
