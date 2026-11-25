package dev.mattervis.android

/**
 * Read-only facts for the Analysis layer, computed from an immutable [Structure] snapshot. Nothing is invented:
 * every value is counted or derived from the snapshot itself, and building the facts never calls Python.
 */
class AnalysisFacts private constructor(
    val sourceName: String?,
    val revision: Int,
    val siteCount: Int,
    /** Bonds drawn as sticks (role covalent). */
    val bondCount: Int,
    /** Coordination records (role coordination), never drawn as sticks. */
    val coordinationCount: Int,
    /** Bonds that end at a periodic image of their right site (non-zero vector_A different from right - left). */
    val periodicBondCount: Int,
    val committed: Boolean,
    /** Site / bond counts of the snapshot as first loaded; differs from the current ones only after a commit. */
    val loadedSiteCount: Int,
    val loadedBondCount: Int,
    /** Lattice vectors a, b, c (rows) as reported, or null when the snapshot has no valid cell. */
    val cellVectors: List<List<Float>>?,
    val cellParameters: Lattice.Parameters?,
    val elements: List<ElementFact>,
    val partialSiteCount: Int,
    val minOccupancy: Float,
    /** Largest reported occupancy; above 1 (e.g. 1.02(1)) it is shown as reported, only opacity is capped. */
    val maxOccupancy: Float,
    /** Sites whose reported occupancy exceeds 1 (drawn fully opaque; value unchanged). */
    val aboveOneSiteCount: Int,
    /** Disorder groups actually present (ordered "0", "." and "" excluded), flattened over [assemblies] in display order. */
    val groups: List<GroupFact>,
    /** The same groups per disorder assembly; the unscoped family (no assembly reported) is its own entry. */
    val assemblies: List<AssemblyFact>,
    /** Sites that are ordered ("0", "." or empty group) and therefore never hidden by a group choice. */
    val orderedSiteCount: Int,
    /** Sites drawn under the current display [selection] (a view fact; the snapshot itself is unchanged). */
    val visibleSiteCount: Int,
    /** Name of the generated candidate being previewed (e.g. "candidate-002"); null when the source itself is shown. */
    val preview: String? = null,
) {
    data class ElementFact(val symbol: String, val sites: Int, val partialSites: Int, val minOccupancy: Float)
    data class GroupFact(val name: String, val sites: Int, val assembly: String = Assembly.UNSCOPED, val shown: Boolean = true)
    data class AssemblyFact(
        val key: String,
        /** Sites belonging to a disorder group of this assembly. */
        val sites: Int,
        val groups: List<GroupFact>,
        /** The group currently isolated in this assembly, or null when all its groups are shown. */
        val selectedGroup: String?,
    ) {
        val isUnscoped: Boolean get() = key == Assembly.UNSCOPED
    }

    val hasDisorder: Boolean get() = groups.isNotEmpty()

    companion object {
        /**
         * Facts for the current [structure]; [loaded] is the first-loaded snapshot (defaults to [structure]).
         * [selection] only labels which groups are currently shown; it never changes any count of the snapshot.
         */
        fun of(
            structure: Structure,
            sourceName: String?,
            committed: Boolean = false,
            loaded: Structure = structure,
            selection: GroupSelection = GroupSelection.ALL,
            preview: String? = null,
        ): AnalysisFacts {
            val order = LinkedHashMap<String, MutableList<Site>>()
            for (s in structure.sites) order.getOrPut(ElementStyle.normalize(s.symbol).ifBlank { "?" }) { ArrayList() }.add(s)
            val elements = order.map { (symbol, sites) ->
                ElementFact(symbol, sites.size, sites.count { it.occupancy < 1f }, sites.minOf { it.occupancy })
            }.sortedWith(compareByDescending<ElementFact> { it.sites }.thenBy { it.symbol })
            val assemblies = structure.assemblies.map { a ->
                val members = structure.sites.filter { it.assembly == a.key && !SnapshotRules.isOrderedGroup(it.group) }
                val pick = selection.groupOf(a.key)?.takeIf { it in a.groups }
                AssemblyFact(
                    key = a.key,
                    sites = members.size,
                    groups = a.groups.map { g ->
                        GroupFact(g, members.count { it.group == g }, a.key, shown = pick == null || pick == g)
                    },
                    selectedGroup = pick,
                )
            }
            val groups = assemblies.flatMap { it.groups }
            val periodic = structure.bonds.count { b ->
                val v = b.vector
                if (!b.isStick || v == null) return@count false
                val l = structure.sites[b.left]
                val r = structure.sites[b.right]
                val dx = v.x - (r.x - l.x); val dy = v.y - (r.y - l.y); val dz = v.z - (r.z - l.z)
                dx * dx + dy * dy + dz * dz > PERIODIC_TOLERANCE_SQ
            }
            return AnalysisFacts(
                sourceName = sourceName?.trim()?.takeIf { it.isNotEmpty() },
                revision = structure.revision,
                siteCount = structure.sites.size,
                bondCount = structure.bonds.count { it.isStick },
                coordinationCount = structure.bonds.count { !it.isStick },
                periodicBondCount = periodic,
                committed = committed,
                loadedSiteCount = loaded.sites.size,
                loadedBondCount = loaded.bonds.count { it.isStick },
                cellVectors = structure.lattice?.let { structure.cell },
                cellParameters = structure.lattice?.parameters(),
                elements = elements,
                partialSiteCount = structure.sites.count { it.occupancy < 1f },
                minOccupancy = structure.sites.minOf { it.occupancy },
                maxOccupancy = structure.sites.maxOf { it.occupancy },
                aboveOneSiteCount = structure.sites.count { it.occupancy > 1f },
                groups = groups,
                assemblies = assemblies,
                orderedSiteCount = structure.sites.count { SnapshotRules.isOrderedGroup(it.group) },
                visibleSiteCount = structure.sites.count { selection.isVisible(it.assembly, it.group) },
                preview = preview,
            )
        }

        private const val PERIODIC_TOLERANCE_SQ = 1e-4f
    }
}
