package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Colour and radius mapping must follow MatterVis's canonical config (mat_viewer/config), not generic CPK. */
class MatterVisStyleTest {
    private fun rgb(symbol: String) = ElementStyle.styleFor(symbol).color and 0xFFFFFF

    @Test fun sceneColoursAreTheMatterVisMutedPalette() {
        assertEquals(0x5E5E5E, rgb("C"))
        assertEquals(0xDDDDDD, rgb("H"))
        assertEquals(0x2C61AF, rgb("N"))
        assertEquals(0xB85060, rgb("O"))
        assertEquals(0x218E6A, rgb("Cl"))
        assertEquals(0xB87333, rgb("Cu"))
        assertEquals(0xB7410E, rgb("Fe"))
    }

    @Test fun elementsWithoutAnOverrideUseTheJmolBase() {
        assertEquals(0xFFFF30, rgb("S"))
        assertEquals(0xA62929, rgb("Br"))
        assertEquals(0xFF8000, rgb("P"))
    }

    @Test fun colourIsOpaqueArgb() {
        assertEquals(0xFF, ElementStyle.styleFor("C").color ushr 24)
    }

    @Test fun displayRadiiAreTheCompactSceneRadii() {
        assertEquals(0.18f, ElementStyle.styleFor("C").displayRadius, 1e-6f)
        assertEquals(0.18f, ElementStyle.styleFor("N").displayRadius, 1e-6f)
        assertEquals(0.17f, ElementStyle.styleFor("O").displayRadius, 1e-6f)
        assertEquals(0.24f, ElementStyle.styleFor("Cl").displayRadius, 1e-6f)
        assertEquals(0.22f, ElementStyle.styleFor("Fe").displayRadius, 1e-6f)
    }

    @Test fun otherRadiiAreDerivedAndClampedLikeUpstream() {
        // clamp(0.22 * covalent, 0.15, 0.28): Ne (0.58) is raised to the floor, Na (1.66) cut to the ceiling.
        assertEquals(0.15f, ElementStyle.styleFor("Ne").displayRadius, 1e-6f)
        assertEquals(0.28f, ElementStyle.styleFor("Na").displayRadius, 1e-6f)
        assertEquals(0.231f, ElementStyle.styleFor("S").displayRadius, 1e-6f)
    }

    @Test fun hydrogenNeverDrawsSmallerThanOneAndAHalfBondRadii() {
        assertEquals(0.15f, ElementStyle.BOND_RADIUS, 0f)
        val h = ElementStyle.styleFor("H").displayRadius
        assertEquals(1.5f * ElementStyle.BOND_RADIUS, h, 1e-6f)
        assertTrue(h > ElementStyle.BOND_RADIUS)
        assertEquals(h, ElementStyle.styleFor("D").displayRadius, 0f)
    }

    @Test fun everyBallIsThickerThanTheBondThatLeavesIt() {
        for (e in listOf("H", "C", "N", "O", "F", "Cl", "S", "Fe", "Cu", "Na", "Ne", "Zn")) {
            assertTrue(e, ElementStyle.styleFor(e).displayRadius >= ElementStyle.BOND_RADIUS)
        }
    }

    @Test fun cifLabelsResolveToTheirElement() {
        assertEquals(ElementStyle.styleFor("Cl"), ElementStyle.styleFor("CL"))
        assertEquals(ElementStyle.styleFor("Cl"), ElementStyle.styleFor("Cl1A"))
        assertEquals(ElementStyle.styleFor("O"), ElementStyle.styleFor("O2-"))
        assertEquals(ElementStyle.styleFor("N"), ElementStyle.styleFor("N1"))
        assertEquals("", ElementStyle.normalize("123"))
    }

    @Test fun unknownElementsGetTheUpstreamDefaultGreyNotAnInventedColour() {
        val unknown = ElementStyle.styleFor("Xx")
        assertEquals(0x808080, unknown.color and 0xFFFFFF)
        assertEquals(0.18f, unknown.displayRadius, 0f)
        assertNotEquals(ElementStyle.styleFor("C").color, unknown.color)
    }

    @Test fun mainOrganicAndHalogenColoursAreDistinct() {
        val colours = listOf("C", "N", "O", "H", "Cl", "S", "Fe").map { rgb(it) }
        assertEquals(colours.size, colours.toSet().size)
    }
}