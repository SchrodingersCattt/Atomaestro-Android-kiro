package dev.mattervis.android

import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests for SnapshotRules that don't require a device or Python.
 * Tests the pure Kotlin rules for alpha calculation and group visibility.
 */
class SnapshotRulesTest {
    
    @Test
    fun testCalculateAlpha() {
        // Test full occupancy (1.0) -> alpha should be 255
        assertEquals(255, SnapshotRules.calculateAlpha(1.0f))
        
        // Test zero occupancy (0.0) -> alpha should be 0
        assertEquals(0, SnapshotRules.calculateAlpha(0.0f))
        
        // Test 0.5 occupancy -> 127
        assertEquals(127, SnapshotRules.calculateAlpha(0.5f))
        
        // Test 0.8 occupancy -> 204
        assertEquals(204, SnapshotRules.calculateAlpha(0.8f))
        
        // Test edge cases
        assertEquals(0, SnapshotRules.calculateAlpha(0.001f))
        assertEquals(254, SnapshotRules.calculateAlpha(0.999f))
    }
    
    @Test
    fun testIsAtomVisible() {
        val atomGroup1 = SnapshotRules.AtomSnapshot(0f, 0f, 0f, 1.0f, "1")
        val atomGroup2 = SnapshotRules.AtomSnapshot(1f, 0f, 0f, 0.5f, "2")
        val atomGroup0 = SnapshotRules.AtomSnapshot(0f, 1f, 0f, 0.8f, "0")
        val atomGroupDot = SnapshotRules.AtomSnapshot(1f, 1f, 0f, 0.6f, ".")
        val atomGroupEmpty = SnapshotRules.AtomSnapshot(0f, 0f, 1f, 0.7f, "")
        
        // When visibleGroup is null, all atoms should be visible
        assertTrue(SnapshotRules.isAtomVisible(atomGroup1, null))
        assertTrue(SnapshotRules.isAtomVisible(atomGroup2, null))
        assertTrue(SnapshotRules.isAtomVisible(atomGroup0, null))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupDot, null))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupEmpty, null))
        
        // When showing group "1", only group 1 atoms and ordered groups should be visible
        assertTrue(SnapshotRules.isAtomVisible(atomGroup1, "1"))
        assertFalse(SnapshotRules.isAtomVisible(atomGroup2, "1"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroup0, "1"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupDot, "1"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupEmpty, "1"))
        
        // When showing group "2", only group 2 atoms and ordered groups should be visible
        assertFalse(SnapshotRules.isAtomVisible(atomGroup1, "2"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroup2, "2"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroup0, "2"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupDot, "2"))
        assertTrue(SnapshotRules.isAtomVisible(atomGroupEmpty, "2"))
    }
    
    @Test
    fun testValidateAlphaRules() {
        // Create a valid snapshot with group 1 visible
        val snapshot = SnapshotRules.Snapshot(
            atoms = listOf(
                SnapshotRules.AtomSnapshot(0f, 0f, 0f, 1.0f, "1"),
                SnapshotRules.AtomSnapshot(1f, 0f, 0f, 0.5f, "1"),
                SnapshotRules.AtomSnapshot(0f, 1f, 0f, 0.8f, "2"),  // Hidden
                SnapshotRules.AtomSnapshot(0f, 0f, 1f, 0.3f, "2"),  // Hidden
            ),
            visibleGroup = "1"
        )
        
        assertTrue("Alpha rules should be valid for snapshot", 
            SnapshotRules.validateAlphaRules(snapshot))
    }
    
    @Test
    fun testValidateGroupOneHidesGroupTwo() {
        // Test with group 1 visible - group 2 should be hidden, ordered groups should be visible
        val snapshotGroup1Visible = SnapshotRules.Snapshot(
            atoms = listOf(
                SnapshotRules.AtomSnapshot(0f, 0f, 0f, 1.0f, "1"),
                SnapshotRules.AtomSnapshot(1f, 0f, 0f, 0.5f, "2"),
                SnapshotRules.AtomSnapshot(2f, 0f, 0f, 0.8f, "0"),
            ),
            visibleGroup = "1"
        )
        
        assertTrue("Group 2 should be hidden when showing group 1, ordered groups visible",
            SnapshotRules.validateGroupOneHidesGroupTwo(snapshotGroup1Visible))
        
        // Test with null visibleGroup - rule should pass
        val snapshotAllVisible = snapshotGroup1Visible.copy(visibleGroup = null)
        assertTrue("Rule should pass when showing all groups",
            SnapshotRules.validateGroupOneHidesGroupTwo(snapshotAllVisible))
        
        // Test with group 2 visible - rule should pass (only applies to group 1)
        val snapshotGroup2Visible = snapshotGroup1Visible.copy(visibleGroup = "2")
        assertTrue("Rule should pass when showing group 2",
            SnapshotRules.validateGroupOneHidesGroupTwo(snapshotGroup2Visible))
    }
    
    @Test
    fun testCreateTestSnapshot() {
        val testSnapshot = SnapshotRules.createTestSnapshot()
        
        assertEquals("Test snapshot should have 7 atoms", 7, testSnapshot.atoms.size)
        assertEquals("Test snapshot should show group 1", "1", testSnapshot.visibleGroup)
        
        // Verify atom properties
        val atom1 = testSnapshot.atoms[0]
        assertEquals(1.0f, atom1.occupancy)
        assertEquals("1", atom1.group)
        
        val atom2 = testSnapshot.atoms[1]
        assertEquals(0.5f, atom2.occupancy)
        assertEquals("1", atom2.group)
        
        val atom3 = testSnapshot.atoms[2]
        assertEquals(0.8f, atom3.occupancy)
        assertEquals("2", atom3.group)
        
        val atom4 = testSnapshot.atoms[3]
        assertEquals(0.3f, atom4.occupancy)
        assertEquals("2", atom4.group)
        
        // Verify ordered groups
        val atom5 = testSnapshot.atoms[4]
        assertEquals(0.9f, atom5.occupancy)
        assertEquals("0", atom5.group)
        
        val atom6 = testSnapshot.atoms[5]
        assertEquals(0.7f, atom6.occupancy)
        assertEquals(".", atom6.group)
        
        val atom7 = testSnapshot.atoms[6]
        assertEquals(0.6f, atom7.occupancy)
        assertEquals("", atom7.group)
    }
    
    @Test
    fun testSnapshotRulesIntegration() {
        // Create a comprehensive test case
        val snapshot = SnapshotRules.createTestSnapshot()
        
        // Test all rules together
        assertTrue("Alpha rules should be valid", 
            SnapshotRules.validateAlphaRules(snapshot))
        
        assertTrue("Group 1 should hide group 2",
            SnapshotRules.validateGroupOneHidesGroupTwo(snapshot))
        
        // Verify individual atom visibility
        val atomGroup1 = snapshot.atoms[0]
        val atomGroup2 = snapshot.atoms[2]
        
        assertTrue("Group 1 atom should be visible",
            SnapshotRules.isAtomVisible(atomGroup1, snapshot.visibleGroup))
        
        assertFalse("Group 2 atom should be hidden",
            SnapshotRules.isAtomVisible(atomGroup2, snapshot.visibleGroup))
        
        // Verify alpha calculations
        val alpha1 = SnapshotRules.calculateAlpha(atomGroup1.occupancy)
        assertEquals(255, alpha1)  // 1.0 occupancy -> 255 alpha
        
        val alpha2 = SnapshotRules.calculateAlpha(atomGroup2.occupancy)
        assertEquals(204, alpha2)  // 0.8 occupancy -> 204 alpha
    }
}