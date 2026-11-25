package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proves the actual scene / instance geometry follows the canonical `vector_A`, not right-site minus left-site. */
class PeriodicBondGeometryTest {

    private fun bondJson(left: Int, right: Int, role: String?, vec: List<Double>?, shift: List<Int>? = null) =
        JSONObject().put("left", left).put("right", right).apply {
            if (role != null) put("role", role)
            if (vec != null) put("vector_A", JSONArray(vec))
            if (shift != null) put("right_image_shift", JSONArray(shift))
        }

    private fun parse(sites: List<JSONObject>, bonds: List<JSONObject>): Structure =
        SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray(bonds)).toString())

    /** All cylinders (opaque then translucent) as [start xyz, end xyz]. */
    private fun cylinders(b: FrameBatcher): List<FloatArray> =
        (0 until b.opaqueCylinderCount).map { b.opaqueCylinders.copyOfRange(it * 15, it * 15 + 15) } +
            (0 until b.translucentCylinderCount).map { b.translucentCylinders.copyOfRange(it * 15, it * 15 + 15) }

    private fun length(c: FloatArray) =
        Math.sqrt(((c[4] - c[0]) * (c[4] - c[0]) + (c[5] - c[1]) * (c[5] - c[1]) + (c[6] - c[2]) * (c[6] - c[2])).toDouble()).toFloat()

    private fun batch(s: SceneModel, g: String? = null) = FrameBatcher().also { it.rebuild(s, g) }

    private fun sphereCount(b: FrameBatcher) = b.opaqueSphereCount + b.translucentSphereCount

    // C at x=0.5, O stored at x=9.5 in a 10 A cell; the real bond is to the O image at x=-0.5 (vector -1,0,0).
    private val crossing = parse(
        listOf(TestData.site("C", 0.5, 0.0, 0.0), TestData.site("O", 9.5, 0.0, 0.0)),
        listOf(bondJson(0, 1, "covalent", listOf(-1.0, 0.0, 0.0), listOf(-1, 0, 0))),
    )

    @Test fun parserKeepsRoleVectorAndOlderSnapshotsFallBack() {
        val s = crossing.bonds.single()
        assertEquals(Bond(0, 1, "covalent", Vec3(-1f, 0f, 0f), listOf(-1, 0, 0)), s)
        val old = parse(listOf(TestData.site("C", 0.0, 0.0, 0.0), TestData.site("O", 1.2, 0.0, 0.0)), listOf(bondJson(0, 1, null, null)))
        assertEquals(Bond(0, 1, "covalent", null), old.bonds.single())
        assertNull(old.bonds.single().vector)
    }

    @Test fun parserKeepsSelfImageBondsButDropsZeroOrVectorlessSelfBonds() {
        val sites = listOf(TestData.site("C", 0.0, 0.0, 0.0))
        assertEquals(1, parse(sites, listOf(bondJson(0, 0, "covalent", listOf(3.0, 0.0, 0.0), listOf(1, 0, 0)))).bonds.size)
        assertEquals(0, parse(sites, listOf(bondJson(0, 0, "covalent", listOf(0.0, 0.0, 0.0)))).bonds.size)
        assertEquals(0, parse(sites, listOf(bondJson(0, 0, "covalent", null))).bonds.size)
    }

    @Test fun boundaryCrossingBondRunsFromLeftToLeftPlusVectorNotToTheRightSite() {
        val scene = SceneModel(crossing)
        assertEquals(3, scene.atomCount)  // two sites + the O image endpoint
        assertEquals(2, scene.siteCount)
        val c = cylinders(batch(scene)).single()
        // start == left centre; end == left + vector_A (Delta x = -1), not the right site (Delta x = +9).
        assertArrayEquals(floatArrayOf(scene.x[0], scene.y[0], scene.z[0]), c.copyOfRange(0, 3), 1e-5f)
        assertEquals(1f, length(c), 1e-5f)
        assertEquals(scene.x[0] - 1f, c[4], 1e-5f)
        assertEquals(scene.x[2], c[4], 1e-5f)
    }

    @Test fun imageEndpointIsDrawnAsASphereOfTheRightElementAndFitsTheView() {
        val scene = SceneModel(crossing)
        val ghost = 2
        assertEquals(scene.color[1], scene.color[ghost])
        assertEquals(scene.radius[1], scene.radius[ghost], 0f)
        assertEquals(scene.alpha[1], scene.alpha[ghost], 0f)
        assertEquals(3, sphereCount(batch(scene)))
        // Extent is -0.5 .. 9.5 so the centre is 4.5 and the bound reaches both ends plus the ball radius.
        assertEquals(-5f, scene.x[ghost], 1e-5f)
        assertEquals(5f, scene.x[1], 1e-5f)
        assertTrue(scene.boundRadius >= 5f + scene.radius[1])
    }

    @Test fun selfImageBondIsKeptWithALegalNonZeroLength() {
        val st = parse(listOf(TestData.site("C", 0.0, 0.0, 0.0)), listOf(bondJson(0, 0, "covalent", listOf(3.0, 0.0, 0.0), listOf(1, 0, 0))))
        val scene = SceneModel(st)
        assertEquals(2, scene.atomCount)
        assertEquals(1, scene.bondCount)
        val b = batch(scene)
        assertEquals(2, sphereCount(b))
        val c = cylinders(b).single()
        assertEquals(3f, length(c), 1e-5f)
        assertEquals(scene.x[0], c[0], 1e-5f)
        assertEquals(scene.x[1], c[4], 1e-5f)
        assertEquals(scene.color[0], scene.color[1])
    }

    @Test fun coordinationRecordsNeverBecomeSticksOrImageAtomsOrAffectTheFit() {
        val st = parse(
            listOf(TestData.site("C", 0.0, 0.0, 0.0), TestData.site("Zn", 2.0, 0.0, 0.0)),
            listOf(bondJson(0, 1, "coordination", listOf(50.0, 0.0, 0.0), listOf(5, 0, 0))),
        )
        val scene = SceneModel(st)
        assertEquals(1, st.bonds.size)
        assertEquals(2, scene.atomCount)
        assertEquals(0, scene.bondCount)
        val b = batch(scene)
        assertTrue(cylinders(b).isEmpty())
        assertEquals(2, sphereCount(b))
        assertTrue(scene.boundRadius < 3f)
        assertEquals("0 bonds", ViewLabels.summary(st).split(" · ")[1])
    }

    @Test fun vectorLandingOnTheRightSiteAddsNothing() {
        val st = parse(
            listOf(TestData.site("C", 0.0, 0.0, 0.0), TestData.site("O", 1.2, 0.0, 0.0)),
            listOf(bondJson(0, 1, "covalent", listOf(1.2, 0.0, 0.0), listOf(0, 0, 0))),
        )
        val scene = SceneModel(st)
        assertEquals(2, scene.atomCount)
        val c = cylinders(batch(scene)).single()
        assertEquals(scene.x[1], c[4], 1e-5f)
    }

    @Test fun missingVectorFallsBackToTheEndpointDifference() {
        val st = parse(listOf(TestData.site("C", 0.0, 0.0, 0.0), TestData.site("O", 1.2, 0.0, 0.0)), listOf(bondJson(0, 1, null, null)))
        val scene = SceneModel(st)
        assertEquals(2, scene.atomCount)
        assertEquals(1.2f, length(cylinders(batch(scene)).single()), 1e-5f)
    }

    @Test fun duplicateImageEndpointsAreSharedAndNotInvented() {
        val st = parse(
            listOf(TestData.site("C", 0.5, 0.0, 0.0), TestData.site("C", 0.5, 1.0, 0.0), TestData.site("O", 9.5, 0.0, 0.0)),
            listOf(
                bondJson(0, 2, "covalent", listOf(-1.0, 0.0, 0.0)),
                bondJson(0, 2, "covalent", listOf(-1.0, 0.0, 0.0)),
            ),
        )
        val scene = SceneModel(st)
        assertEquals(4, scene.atomCount) // one shared image of O, no extra topology
        assertEquals(2, scene.bondCount)
    }

    @Test fun groupFilterAndAlphaApplyToImageEndpointsAndTheirBonds() {
        val st = parse(
            listOf(TestData.site("C", 0.5, 0.0, 0.0), TestData.site("O", 9.5, 0.0, 0.0, 0.5, "1")),
            listOf(bondJson(0, 1, "covalent", listOf(-1.0, 0.0, 0.0))),
        )
        val scene = SceneModel(st)
        assertEquals("1", scene.groups[2])
        assertEquals(SnapshotRules.calculateAlpha(0.5f) / 255f, scene.alpha[2], 0f)
        val shown = batch(scene, "1")
        assertEquals(3, sphereCount(shown))
        assertEquals(1, shown.translucentCylinderCount)
        assertEquals(2, shown.translucentSphereCount) // O and its image
        val hidden = batch(scene, "2")
        assertEquals(1, sphereCount(hidden)) // only ordered C
        assertTrue(cylinders(hidden).isEmpty())
        assertFalse(sphereCount(hidden) > 1)
    }
}
