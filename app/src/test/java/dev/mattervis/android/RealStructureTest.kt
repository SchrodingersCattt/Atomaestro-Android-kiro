package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeNotNull
import kotlin.math.abs

/**
 * A real MatterVis analysis result: MolCrysKit's DAP-4.cif (368 sites, 344 bonds, 32 sites at 0.5 occupancy),
 * produced by mat_viewer.phone.analyze_cif. Not a hand-made sample.
 */
class RealStructureTest {
    private val json: String by lazy {
        optionalRealStructureTestFixture().bufferedReader().readText()
    }
    private val structure by lazy { SnapshotParser.parse(json) }

    @Test fun parsesAllSitesBondsAndTheCell() {
        assertEquals(368, structure.sites.size)
        assertEquals(344, structure.bonds.size)
        assertNotNull(structure.cell)
    }

    @Test fun everyElementIsStyledFromTheMatterVisPaletteNotTheFallback() {
        val symbols = structure.sites.map { ElementStyle.normalize(it.symbol) }.toSet()
        assertEquals(setOf("C", "Cl", "H", "N", "O"), symbols)
        for (s in symbols) assertTrue(s, ElementStyle.styleFor(s) != ElementStyle.DEFAULT)
    }

    @Test fun batchesAreExactlyTheStructureWithPartialOccupancyTranslucent() {
        val scene = SceneModel(structure)
        val b = FrameBatcher().also { it.rebuild(scene, null) }
        assertEquals(368, b.opaqueSphereCount + b.translucentSphereCount)
        assertEquals(344, b.opaqueCylinderCount + b.translucentCylinderCount)
        assertEquals(structure.sites.count { it.occupancy < 1f }, b.translucentSphereCount)
        assertTrue(b.translucentSphereCount > 0)
    }

    @Test fun wholeCellFitsTheViewAtAnyRotation() {
        val scene = SceneModel(structure)
        val v = ViewTransform()
        val rot = FloatArray(9); val mv = FloatArray(16); val p = FloatArray(16); val mvp = FloatArray(16); val clip = FloatArray(4)
        val aspect = 0.5f // tall phone viewport
        for (yaw in listOf(0f, 1f, 2f, 3f)) for (pitch in listOf(0f, 0.8f, 1.5f)) {
            v.reset(); v.rotateScreen(yaw, pitch); v.copyRotation(rot)
            Camera.modelView(rot, Camera.distance(scene.boundRadius, aspect), mv)
            Camera.projection(scene.boundRadius, aspect, 1f, p)
            Camera.multiply(p, mv, mvp)
            for (i in 0 until scene.atomCount) {
                Camera.transform(mvp, scene.x[i], scene.y[i], scene.z[i], clip)
                assertTrue(abs(clip[0] / clip[3]) <= 1f && abs(clip[1] / clip[3]) <= 1f)
            }
        }
    }

    @Test fun groupSelectionOnRealDataKeepsGeometryStable() {
        val scene = SceneModel(structure)
        val r = scene.boundRadius
        FrameBatcher().rebuild(scene, "1")
        assertEquals(r, scene.boundRadius, 0f)
    }
}
private fun optionalRealStructureTestFixture(): java.io.InputStream {
    val stream = object {}.javaClass.getResourceAsStream("/dap4_snapshot.json")
    assumeNotNull(stream)
    return requireNotNull(stream)
}
