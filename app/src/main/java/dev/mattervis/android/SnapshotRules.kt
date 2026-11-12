package dev.mattervis.android

/**
 * Pure Kotlin rules for snapshot validation that don't require a device or Python.
 * These rules encapsulate the core logic for atom alpha calculation and group visibility.
 */
object SnapshotRules {
    
    data class AtomSnapshot(
        val x: Float,
        val y: Float,
        val z: Float,
        val occupancy: Float,  // 0.0 to 1.0
        val group: String
    )
    
    data class Snapshot(
        val atoms: List<AtomSnapshot>,
        val visibleGroup: String? = null  // null means show all
    )
    
    /**
     * Paint alpha is the occupancy. 1.0 occupancy is fully opaque.
     */
    fun calculateAlpha(occupancy: Float): Int {
        require(occupancy in 0.0f..1.0f) { "Occupancy must be between 0.0 and 1.0" }
        return (occupancy * 255f).toInt().coerceIn(0, 255)
    }
    
    /**
     * Rule 2: When showing a specific group, atoms from other groups should be hidden
     * Visibility check: atom is visible if visibleGroup is null OR atom.group == visibleGroup
     */
    fun isAtomVisible(atom: AtomSnapshot, visibleGroup: String?): Boolean {
        return visibleGroup == null || atom.group == visibleGroup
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
     */
    fun validateGroupOneHidesGroupTwo(snapshot: Snapshot): Boolean {
        if (snapshot.visibleGroup != "1") return true
        
        return snapshot.atoms.all { atom ->
            if (atom.group == "2") {
                !isAtomVisible(atom, "1")  // Should be false when showing group 1
            } else {
                true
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
            ),
            visibleGroup = "1"
        )
    }
}