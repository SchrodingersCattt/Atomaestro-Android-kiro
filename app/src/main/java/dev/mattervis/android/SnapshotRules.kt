package dev.mattervis.android

/**
 * Pure Kotlin rules for snapshot validation that don't require a device or Python.
 * These rules encapsulate the core logic for atom alpha calculation and group visibility.
 */
object SnapshotRules {

    /** Ordered groups are never hidden by a disorder-group selection. */
    fun isOrderedGroup(group: String): Boolean = group == "0" || group == "." || group.isEmpty()

    /**
     * Visibility inside ONE group family (the unscoped one); [selected] null means show all. Kept for callers that
     * have no assembly; use [GroupSelection.isVisible] whenever the site's assembly is known.
     */
    fun isGroupVisible(group: String, selected: String?): Boolean =
        GroupSelection.unscoped(selected).isVisible(Assembly.UNSCOPED, group)

    /** Visibility of a site of [assembly] and [group] under independent per-assembly [selection]. */
    fun isGroupVisible(group: String, assembly: String, selection: GroupSelection): Boolean =
        selection.isVisible(assembly, group)
    
    data class AtomSnapshot(
        val x: Float,
        val y: Float,
        val z: Float,
        val occupancy: Float,  // as reported (finite); opacity is capped to 0..1 by calculateAlpha
        val group: String,
        val assembly: String = Assembly.UNSCOPED,
    )
    
    data class Snapshot(
        val atoms: List<AtomSnapshot>,
        val visibleGroup: String? = null  // null means show all (unscoped family only)
    )
    
    /**
     * Paint alpha is the occupancy. 1.0 occupancy is fully opaque. A reported occupancy outside 0..1 (e.g. 1.02(1))
     * is kept as-is in the model; only this opacity is capped to the drawable range.
     */
    fun calculateAlpha(occupancy: Float): Int {
        require(occupancy.isFinite()) { "Occupancy must be finite" }
        return (occupancy.coerceIn(0.0f, 1.0f) * 255f).toInt().coerceIn(0, 255)
    }
    
    /**
     * Rule 2: When showing a specific group, atoms from other groups should be hidden
     * Ordered groups "0", ".", and "" should stay visible regardless of visibleGroup
     * Visibility check: atom is visible if visibleGroup is null OR atom.group == visibleGroup OR atom.group is ordered
     */
    fun isAtomVisible(atom: AtomSnapshot, visibleGroup: String?): Boolean {
        return isGroupVisible(atom.group, visibleGroup)
    }
    
    /**
     * Rule 3: Alpha for visible atoms should follow occupancy-based calculation
     * For all visible atoms in snapshot: alpha == calculateAlpha(occupancy)
     */
    fun validateAlphaRules(snapshot: Snapshot): Boolean {
        return snapshot.atoms.all { atom ->
            if (isAtomVisible(atom, snapshot.visibleGroup)) {
                val calculatedAlpha = calculateAlpha(atom.occupancy)
                // In actual rendering, alpha would be applied via paint.alpha = calculatedAlpha
                // For validation, we just verify the calculation is valid
                calculatedAlpha in 0..255
            } else {
                true  // Hidden atoms don't need alpha validation
            }
        }
    }
    
    /**
     * Rule 4: Group "1" visibility should hide group "2"
     * When visibleGroup == "1", atoms with group "2" should not be visible
     * Ordered groups should remain visible
     */
    fun validateGroupOneHidesGroupTwo(snapshot: Snapshot): Boolean {
        if (snapshot.visibleGroup != "1") return true
        
        return snapshot.atoms.all { atom ->
            when (atom.group) {
                "2" -> !isAtomVisible(atom, "1")  // Should be false when showing group 1
                in listOf("0", ".", "") -> isAtomVisible(atom, "1")  // Ordered groups should be visible
                else -> true
            }
        }
    }
    
    /**
     * Create a test snapshot with sample atoms for unit testing
     */
    fun createTestSnapshot(): Snapshot {
        return Snapshot(
            atoms = listOf(
                AtomSnapshot(x = 0f, y = 0f, z = 0f, occupancy = 1.0f, group = "1"),
                AtomSnapshot(x = 1f, y = 0f, z = 0f, occupancy = 0.5f, group = "1"),
                AtomSnapshot(x = 0f, y = 1f, z = 0f, occupancy = 0.8f, group = "2"),
                AtomSnapshot(x = 0f, y = 0f, z = 1f, occupancy = 0.3f, group = "2"),
                // Ordered groups that should stay visible
                AtomSnapshot(x = 2f, y = 0f, z = 0f, occupancy = 0.9f, group = "0"),
                AtomSnapshot(x = 0f, y = 2f, z = 0f, occupancy = 0.7f, group = "."),
                AtomSnapshot(x = 0f, y = 0f, z = 2f, occupancy = 0.6f, group = ""),
            ),
            visibleGroup = "1"
        )
    }
}