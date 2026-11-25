package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneProjectorTest {

    private fun structure(vararg sites: Site, bonds: List<Bond> = emptyList()) = Structure(sites.toList(), bonds, 1)

    private fun projectorFor(s: Structure) = SceneProjector().apply { setStructure(s) }

    private fun drawnAtoms(p: SceneProjector): List<Int> =
        (0 until p.drawCount).map { p.itemIndex(it) }.filterNot { p.isBond(it) }

    private fun drawnBonds(p: SceneProjector): List<Int> =
        (0 until p.drawCount).map { p.itemIndex(it) }.filter { p.isBond(it) }

    @Test fun smallAndLargeStructuresBothFitInsideTheViewAtAnyRotation() {
        val tiny = structure(Site("C", 0f, 0f, 0f, 1f, "."), Site("O", 1.2f, 0f, 0f, 1f, "."))
        val big = structure(
            *Array(200) { Site(if (it % 2 == 0) "C" else "N", (it % 10) * 8f, (it / 10) * 8f - 80f, (it % 7) * 9f, 1f, ".") }
        )
        val out = FloatArray(4)
        for (s in listOf(tiny, big)) {
            val p = projectorFor(s)
            for (w in listOf(320f, 1080f)) for (h in listOf(400f, 1200f)) {
                for (rx in listOf(0f, 0.7f, 1.57f, 3f)) for (ry in listOf(0f, 1f, 2.5f, -1.3f)) {
                    p.project(rx, ry, w, h, null)
                    assertTrue(p.screenBounds(out, null))
                    assertTrue("left ${out[0]} w=$w", out[0] >= -1f)
                    assertTrue("top ${out[1]} h=$h", out[1] >= -1f)
                    assertTrue("right ${out[2]} w=$w", out[2] <= w + 1f)
                    assertTrue("bottom ${out[3]} h=$h", out[3] <= h + 1f)
                }
            }
        }
    }

    @Test fun structureIsActuallyLargeEnoughToSee() {
        // A 1.2 A bond must not collapse to a speck: the molecule should use most of the short screen side.
        val p = projectorFor(structure(Site("C", 0f, 0f, 0f, 1f, "."), Site("O", 1.2f, 0f, 0f, 1f, ".")))
        p.project(0f, 0f, 1000f, 1000f, null)
        val out = FloatArray(4)
        p.screenBounds(out, null)
        assertTrue("width ${out[2] - out[0]}", out[2] - out[0] > 600f)
    }

    @Test fun fitDoesNotChangeWhenSelectingGroupsOrRotating() {
        val s = Structure(TestData.disorderedSnapshot().let { SnapshotParser.parse(it.toString()).sites }, emptyList(), 1)
        val p = projectorFor(s)
        val r = p.boundRadius
        p.project(0.3f, 0.2f, 800f, 800f, "1")
        p.project(2f, 1f, 800f, 800f, null)
        assertEquals(r, p.boundRadius, 0f)
    }

    @Test fun drawOrderIsBackToFrontAndFollowsRotation() {
        // Two atoms on the z axis: the one with larger z is nearer the camera and must be drawn last.
        val p = projectorFor(structure(Site("C", 0f, 0f, -2f, 1f, "."), Site("O", 0f, 0f, 2f, 1f, ".")))
        p.project(0f, 0f, 500f, 500f, null)
        assertEquals(listOf(0, 1), drawnAtoms(p))
        p.project(0f, Math.PI.toFloat(), 500f, 500f, null) // turn around: now atom 0 is nearer
        assertEquals(listOf(1, 0), drawnAtoms(p))
    }

    @Test fun nearerAtomsAreLargerAndBrighterThanFarOnes() {
        val p = projectorFor(structure(Site("C", 0f, 0f, -3f, 1f, "."), Site("C", 0f, 0f, 3f, 1f, ".")))
        p.project(0f, 0f, 500f, 500f, null)
        assertTrue(p.screenRadius(1) > p.screenRadius(0))
        val far = p.atomColor(0) and 0xff
        val near = p.atomColor(1) and 0xff
        assertTrue(near > far)
    }

    @Test fun alphaIsOccupancyForAtomsAndLowestOccupancyForBonds() {
        val s = structure(
            Site("C", 0f, 0f, 0f, 1f, "."), Site("O", 1f, 0f, 0f, 0.5f, "1"),
            bonds = listOf(Bond(0, 1)),
        )
        val p = projectorFor(s)
        p.project(0f, 0f, 300f, 300f, null)
        assertEquals(255, p.atomAlpha(0))
        assertEquals(SnapshotRules.calculateAlpha(0.5f), p.atomAlpha(1))
        val bond = drawnBonds(p).single()
        assertEquals(p.atomAlpha(1), p.bondAlpha(bond))
    }

    @Test fun selectedGroupHidesOtherGroupsAndTheirBondsButKeepsOrderedAtoms() {
        val s = Structure(SnapshotParser.parse(TestData.disorderedSnapshot().toString()).sites,
            SnapshotParser.parse(TestData.disorderedSnapshot().toString()).bonds, 1)
        val p = projectorFor(s)
        // sites: 0 "." , 1 "1", 2 "2", 3 "10", 4 "0"
        p.project(0f, 0f, 400f, 400f, "1")
        assertEquals(setOf(0, 1, 4), drawnAtoms(p).toSet())
        assertEquals("bonds to hidden atoms must not be drawn", 2, drawnBonds(p).size)

        p.project(0f, 0f, 400f, 400f, "10")
        assertEquals(setOf(0, 3, 4), drawnAtoms(p).toSet())

        p.project(0f, 0f, 400f, 400f, null)
        assertEquals(5, drawnAtoms(p).size)
        assertEquals(4, drawnBonds(p).size)
    }

    @Test fun elementsAreVisuallyDistinct() {
        val colors = listOf("C", "N", "O", "H", "Cl", "S", "Fe").map { ElementStyle.styleFor(it).color }
        assertEquals(colors.size, colors.toSet().size)
        assertNotEquals(ElementStyle.styleFor("C").color, ElementStyle.styleFor("Xx").color)
        assertTrue(ElementStyle.styleFor("H").covalentRadius < ElementStyle.styleFor("C").covalentRadius)
    }

    @Test fun cifStyleSymbolsAndLabelsResolveToElements() {
        assertEquals(ElementStyle.styleFor("Cl"), ElementStyle.styleFor("CL"))
        assertEquals(ElementStyle.styleFor("Cl"), ElementStyle.styleFor("Cl1A"))
        assertEquals(ElementStyle.styleFor("O"), ElementStyle.styleFor("O2-"))
        assertEquals(ElementStyle.styleFor("N"), ElementStyle.styleFor("N1"))
        assertEquals("", ElementStyle.normalize("123"))
    }

    @Test fun projectIsStableWhenNothingIsVisible() {
        val p = projectorFor(structure(Site("C", 0f, 0f, 0f, 1f, "1")))
        p.project(0f, 0f, 100f, 100f, "2")
        assertEquals(0, p.drawCount)
        assertFalse(p.screenBounds(FloatArray(4), "2"))
    }
}
