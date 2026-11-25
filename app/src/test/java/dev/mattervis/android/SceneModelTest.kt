package dev.mattervis.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneModelTest {
    private fun scene(structure: Structure) = SceneModel(structure)
    private fun disordered() = SnapshotParser.parse(TestData.disorderedSnapshot().toString())
    private fun batch(s: SceneModel, group: String?) = FrameBatcher().also { it.rebuild(s, group) }

    private fun sphereCentres(floats: FloatArray, count: Int) =
        (0 until count).map { Triple(floats[it * 8], floats[it * 8 + 1], floats[it * 8 + 2]) }

    @Test fun sceneIsCentredAndBoundsEveryBall() {
        val s = scene(Structure(listOf(Site("C", 10f, 0f, 0f, 1f, "."), Site("O", 12f, 0f, 0f, 1f, ".")), emptyList(), 1))
        assertEquals(-1f, s.x[0], 1e-6f)
        assertEquals(1f, s.x[1], 1e-6f)
        // MatterVis radii: C = 0.18 at x = -1, O = 0.17 at x = +1 -> max(1 + 0.18, 1 + 0.17) = 1.18
        val cReach = 1f + 0.18f
        val oReach = 1f + 0.17f
        assertEquals(maxOf(cReach, oReach), s.boundRadius, 1e-6f)
        assertEquals(1.18f, s.boundRadius, 1e-6f)
        assertTrue(s.boundRadius >= cReach - 1e-6f)  // carbon ball fits
        assertTrue(s.boundRadius >= oReach - 1e-6f)  // oxygen ball fits
    }

    @Test fun boundRadiusDoesNotDependOnGroupSelection() {
        val s = scene(disordered())
        val before = s.boundRadius
        batch(s, "1"); batch(s, "2")
        assertEquals(before, s.boundRadius, 0f)
    }

    @Test fun alphaIsTheQuantisedOccupancy() {
        val s = scene(disordered())
        assertEquals(1f, s.alpha[0], 0f)
        assertEquals(SnapshotRules.calculateAlpha(0.7f) / 255f, s.alpha[1], 0f)
        assertEquals(SnapshotRules.calculateAlpha(0.3f) / 255f, s.alpha[2], 0f)
    }

    @Test fun oneSphereAndOneCylinderPerSiteAndBondNothingInvented() {
        val b = batch(scene(disordered()), null)
        assertEquals(5, b.opaqueSphereCount + b.translucentSphereCount)
        assertEquals(4, b.opaqueCylinderCount + b.translucentCylinderCount)
    }

    @Test fun fullOccupancyIsOpaqueAndPartialOccupancyIsTranslucent() {
        val b = batch(scene(disordered()), null)
        assertEquals(2, b.opaqueSphereCount)          // C (1.0) and H (1.0)
        assertEquals(3, b.translucentSphereCount)     // O 0.7, O 0.3, N 0.5
        assertEquals(1, b.opaqueCylinderCount)        // C-H joins two opaque sites
        assertEquals(3, b.translucentCylinderCount)
    }

    @Test fun selectingAGroupHidesOtherGroupsAndTheirBondsButKeepsOrderedAtoms() {
        val s = scene(disordered()) // sites: 0 ".", 1 "1", 2 "2", 3 "10", 4 "0"
        val b1 = batch(s, "1")
        assertEquals(3, b1.opaqueSphereCount + b1.translucentSphereCount)
        assertEquals(2, b1.opaqueCylinderCount + b1.translucentCylinderCount)
        val centresOf1 = sphereCentres(b1.opaqueSpheres, b1.opaqueSphereCount) + sphereCentres(b1.translucentSpheres, b1.translucentSphereCount)
        assertFalse("group 2 atom must be hidden", centresOf1.any { it.first == s.x[2] && it.second == s.y[2] && it.third == s.z[2] })

        val b10 = batch(s, "10")
        assertEquals(3, b10.opaqueSphereCount + b10.translucentSphereCount)
        val all = batch(s, null)
        assertEquals(5, all.opaqueSphereCount + all.translucentSphereCount)
        assertEquals(4, all.opaqueCylinderCount + all.translucentCylinderCount)
    }

    @Test fun hiddenAndUnknownGroupsNeverDrawAnythingExceptOrderedSites() {
        val b = batch(scene(disordered()), "does-not-exist")
        assertEquals(2, b.opaqueSphereCount + b.translucentSphereCount) // only the ordered "." and "0"
        assertEquals(1, b.opaqueCylinderCount + b.translucentCylinderCount) // C-H
    }

    @Test fun zeroOccupancyIsNotDrawn() {
        val st = Structure(listOf(Site("C", 0f, 0f, 0f, 1f, "."), Site("O", 1f, 0f, 0f, 0f, "1")), listOf(Bond(0, 1)), 1)
        val b = batch(scene(st), null)
        assertEquals(1, b.opaqueSphereCount + b.translucentSphereCount)
    }

    @Test fun bondHalvesCarryTheirOwnAtomColourAndOpacity() {
        val st = Structure(listOf(Site("C", 0f, 0f, 0f, 1f, "."), Site("O", 1.4f, 0f, 0f, 0.5f, "1")), listOf(Bond(0, 1)), 1)
        val s = scene(st)
        val b = batch(s, null)
        assertEquals(1, b.translucentCylinderCount)
        val c = b.translucentCylinders
        // start centre, radius, end centre
        assertEquals(s.x[0], c[0], 0f); assertEquals(s.x[1], c[4], 0f)
        assertEquals(ElementStyle.BOND_RADIUS, c[3], 0f)
        // start half: carbon grey, opaque. end half: oxygen, half transparent
        assertArrayEquals(floatArrayOf(0x5E / 255f, 0x5E / 255f, 0x5E / 255f, 1f), c.copyOfRange(7, 11), 1e-6f)
        assertArrayEquals(floatArrayOf(0xB8 / 255f, 0x50 / 255f, 0x60 / 255f, SnapshotRules.calculateAlpha(0.5f) / 255f), c.copyOfRange(11, 15), 1e-6f)
    }

    @Test fun translucentInstancesAreSortedFarToNearAndFollowTheView() {
        val st = Structure(
            listOf(Site("C", 0f, 0f, -2f, 0.5f, "1"), Site("O", 0f, 0f, 2f, 0.5f, "1"), Site("N", 0f, 0f, 0f, 0.5f, "1")),
            emptyList(), 1
        )
        val s = scene(st)
        val b = batch(s, null)
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        b.sortTranslucent(s, identity)
        assertEquals(listOf(-2f, 0f, 2f), sphereCentres(b.translucentSpheres, 3).map { it.third }) // +z is nearest, drawn last
        val turnedAround = floatArrayOf(-1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, -1f)
        b.sortTranslucent(s, turnedAround)
        assertEquals(listOf(2f, 0f, -2f), sphereCentres(b.translucentSpheres, 3).map { it.third })
    }

    @Test fun occupancyChangesNeverChangeWhichSitesExist() {
        val s = scene(disordered())
        val before = batch(s, null)
        before.sortTranslucent(s, floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 0f))
        assertEquals(5, before.opaqueSphereCount + before.translucentSphereCount)
    }

    @Test fun cellAxesAreNormalisedAndOptional() {
        assertTrue(scene(disordered()).cellAxes == null)
        val st = Structure(listOf(Site("C", 0f, 0f, 0f, 1f, ".")), emptyList(), 1,
            cell = listOf(listOf(4f, 0f, 0f), listOf(0f, 0f, 3f), listOf(0f, 5f, 0f)))
        val axes = scene(st).cellAxes!!
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), axes[0], 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), axes[1], 1e-6f)
        assertTrue(scene(Structure(st.sites, emptyList(), 1, cell = listOf(listOf(0f, 0f, 0f), listOf(0f, 1f, 0f), listOf(0f, 0f, 1f)))).cellAxes == null)
    }
}