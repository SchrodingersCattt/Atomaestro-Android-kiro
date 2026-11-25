package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

@OptIn(ExperimentalCoroutinesApi::class)
class UnitCellDisplayTest {
    @get:Rule val tmp = TemporaryFolder()

    private val cubic10 = listOf(listOf(10.0, 0.0, 0.0), listOf(0.0, 10.0, 0.0), listOf(0.0, 0.0, 10.0))
    private val triclinic = listOf(listOf(10.0, 0.0, 0.0), listOf(2.0, 9.0, 0.0), listOf(1.0, 2.0, 8.0))

    private fun snapshot(
        sites: List<JSONObject>,
        bonds: List<JSONObject> = emptyList(),
        cell: List<List<Double>>? = cubic10,
    ): Structure {
        val root = JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray(bonds)).put("revision", 1)
        if (cell != null) root.put("cell", JSONArray(cell.map { JSONArray(it) }))
        return SnapshotParser.parse(root.toString())
    }

    private fun site(symbol: String, x: Double, y: Double, z: Double, frac: List<Double>? = null, occ: Double = 1.0, group: String = ".") =
        TestData.site(symbol, x, y, z, occ, group).also { if (frac != null) it.put("fractional_position", JSONArray(frac)) }

    private fun bond(l: Int, r: Int, vec: List<Double>?, role: String = "covalent") =
        JSONObject().put("left", l).put("right", r).put("role", role).also { if (vec != null) it.put("vector_A", JSONArray(vec)) }

    private fun cart(f: List<Double>, cell: List<List<Double>>) =
        List(3) { k -> f[0] * cell[0][k] + f[1] * cell[1][k] + f[2] * cell[2][k] }

    /** Fractional coordinates of scene node [i] with respect to the cell, using the scene's own corner 0 as origin. */
    private fun frac(scene: SceneModel, lat: Lattice, i: Int): DoubleArray {
        val c = scene.cellCorners!!
        return lat.toFractional((scene.x[i] - c[0]).toDouble(), (scene.y[i] - c[1]).toDouble(), (scene.z[i] - c[2]).toDouble())
    }

    private fun assertFrac(expected: List<Double>, actual: DoubleArray, tol: Double = 1e-4) {
        for (k in 0..2) assertEquals("f$k", expected[k], actual[k], tol)
    }

    private fun cylinders(b: FrameBatcher) =
        (0 until b.opaqueCylinderCount).map { b.opaqueCylinders.copyOfRange(it * 15, it * 15 + 15) } +
            (0 until b.translucentCylinderCount).map { b.translucentCylinders.copyOfRange(it * 15, it * 15 + 15) }

    private fun len(c: FloatArray) = sqrt(((c[4] - c[0]) * (c[4] - c[0]) + (c[5] - c[1]) * (c[5] - c[1]) + (c[6] - c[2]) * (c[6] - c[2])).toDouble())

    private fun batch(s: SceneModel) = FrameBatcher().also { it.rebuild(s, null) }

    // ---- wrapping -------------------------------------------------------------------------------------------

    @Test fun cubicSitesAreWrappedIntoTheHomeCellFromCartesianWhenNoCanonicalFraction() {
        val st = snapshot(listOf(
            site("C", 12.0, -3.0, 5.0),    // f = (1.2, -0.3, 0.5)
            site("N", 0.0, 10.0, -20.5),   // f = (0, 1, -2.05): exact edges wrap to 0
            site("O", 4.0, 5.0, 6.0),      // already inside
        ))
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        val lat = st.lattice!!
        assertEquals(DisplayMode.UNIT_CELL, s.mode)
        val home = s.boundary!!.homeNode
        assertFrac(listOf(0.2, 0.7, 0.5), frac(s, lat, home[0]))
        assertFrac(listOf(0.0, 0.0, 0.95), frac(s, lat, home[1]))
        assertFrac(listOf(0.4, 0.5, 0.6), frac(s, lat, home[2]))
        for (i in 0 until s.siteCount) for (f in frac(s, lat, home[i])) assertTrue("f=$f", f >= -1e-6 && f < 1.0)
        // N at (0, 0, 0.95) is on the x and y faces only: z = 0.95 is 0.05 from the z = 1 face, outside the upstream
        // 0.03 face tolerance (needs z >= 0.97). So N is drawn 2 x 2 = 4 times; C and O add none.
        assertEquals(1 + 4 + 1, s.atomCount)
        assertEquals(s.siteCount, st.sites.size)
    }

    @Test fun faceToleranceDecidesWhetherANearFaceCoordinateGetsAReplica() {
        fun atoms(z: Double): Int {
            // Cubic edge 10: x = y = 5 stay interior; only z is varied.
            val s = SceneModel(snapshot(listOf(site("N", 5.0, 5.0, z))), DisplayMode.UNIT_CELL)
            return s.atomCount
        }
        assertEquals(2, atoms(0.0))    // exactly on the z = 0 face: one image on z = 1
        assertEquals(2, atoms(9.8))    // f = 0.98, within 0.03 of z = 1
        assertEquals(1, atoms(9.5))    // f = 0.95, outside the tolerance
        assertEquals(1, atoms(5.0))    // interior
    }

    @Test fun canonicalFractionalPositionIsUsedWhenConsistent() {
        // Cartesian is unwrapped (x = 13 -> f = 1.3); the canonical wrapped fraction is 0.3.
        val st = snapshot(listOf(site("C", 13.0, 5.0, 5.0, frac = listOf(0.3, 0.5, 0.5))))
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        assertFrac(listOf(0.3, 0.5, 0.5), frac(s, st.lattice!!, 0))
    }

    @Test fun inconsistentCanonicalFractionIsIgnoredAndComputedFromCartesian() {
        // 0.8 is not congruent to 1.3 modulo 1, so the Cartesian position decides (0.3), never moving the atom off its lattice point.
        val st = snapshot(listOf(site("C", 13.0, 5.0, 5.0, frac = listOf(0.8, 0.5, 0.5))))
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        assertFrac(listOf(0.3, 0.5, 0.5), frac(s, st.lattice!!, 0))
    }

    @Test fun triclinicSitesWrapWithTheActualLatticeVectors() {
        val f = listOf(1.3, -0.4, 2.7)
        val p = cart(f, triclinic)
        val st = snapshot(listOf(site("C", p[0], p[1], p[2])), cell = triclinic)
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        assertFrac(listOf(0.3, 0.6, 0.7), frac(s, st.lattice!!, 0), 1e-4)
        // The same site with a canonical fraction gives the same place.
        val canon = snapshot(listOf(site("C", p[0], p[1], p[2], frac = f)), cell = triclinic)
        val sc = SceneModel(canon, DisplayMode.UNIT_CELL)
        assertFrac(listOf(0.3, 0.6, 0.7), frac(sc, canon.lattice!!, 0), 1e-4)
        assertFalse(st.lattice!!.isOrthogonal)
    }

    @Test fun wrappingMovesBySingleLatticeTranslationsOnly() {
        val st = snapshot(listOf(site("C", 12.0, -3.0, 5.0), site("O", 13.0, -3.0, 5.0)))
        val asLoaded = SceneModel(st, DisplayMode.AS_LOADED)
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        // Both sites moved by whole cells (multiples of 10 A), so their separation is preserved here.
        assertEquals(asLoaded.x[1] - asLoaded.x[0], unit.x[1] - unit.x[0], 1e-4f)
    }

    // ---- fallback -------------------------------------------------------------------------------------------

    @Test fun missingOrInvalidCellStaysAsLoadedWithNoCellDrawn() {
        val sites = listOf(site("C", 12.0, -3.0, 5.0))
        val bad = listOf(
            null,
            listOf(listOf(0.0, 0.0, 0.0), listOf(0.0, 10.0, 0.0), listOf(0.0, 0.0, 10.0)),       // zero a
            listOf(listOf(10.0, 0.0, 0.0), listOf(20.0, 0.0, 0.0), listOf(0.0, 0.0, 10.0)),     // coplanar / degenerate
            listOf(listOf(10.0, 0.0, 0.0), listOf(0.0, 10.0, 0.0)),                              // two rows
        )
        for (cell in bad) {
            val st = snapshot(sites, cell = cell)
            assertNull("$cell", st.lattice)
            val s = SceneModel(st, DisplayMode.UNIT_CELL)
            assertEquals(DisplayMode.AS_LOADED, s.mode)
            assertEquals(0, s.cellEdgeCount)
            assertNull(s.cellCorners)
            assertEquals(0, s.cellEdgeInstances().size)
            assertNull(s.homeRotation())
            // Positions are the loaded ones: a single site is centred on itself either way, so compare with a pair.
        }
        val two = snapshot(listOf(site("C", 12.0, -3.0, 5.0), site("O", -7.0, 4.0, 5.0)), cell = null)
        val unit = SceneModel(two, DisplayMode.UNIT_CELL)
        val loaded = SceneModel(two, DisplayMode.AS_LOADED)
        assertArrayEquals(loaded.x, unit.x, 0f)
        assertArrayEquals(loaded.y, unit.y, 0f)
        assertEquals(DisplayMode.AS_LOADED, DisplayMode.effective(two, DisplayMode.UNIT_CELL))
        assertEquals(DisplayMode.AS_LOADED, DisplayMode.effective(null, DisplayMode.UNIT_CELL))
    }

    @Test fun nonFiniteCellIsRejectedByTheParserAndNeverShown() {
        val root = JSONObject().put("sites", JSONArray(listOf(site("C", 0.0, 0.0, 0.0))))
            .put("cell", JSONArray("[[10,0,0],[0,10,0],[0,0,\"x\"]]"))
        val st = SnapshotParser.parse(root.toString())
        assertNull(st.cell)
        assertNull(st.lattice)
    }

    @Test fun asLoadedKeepsTheUnwrappedSceneAndHidesTheCell() {
        val st = snapshot(listOf(site("C", 12.0, -3.0, 5.0), site("O", 4.0, 5.0, 6.0)))
        val s = SceneModel(st, DisplayMode.AS_LOADED)
        assertEquals(DisplayMode.AS_LOADED, s.mode)
        assertEquals(0, s.cellEdgeCount)
        assertEquals(8f, s.x[0] - s.x[1], 1e-5f) // 12 - 4: positions exactly as loaded
        assertNotNull(s.cellAxes) // the axis key still orients the lattice
    }

    // ---- bonds after wrapping ---------------------------------------------------------------------------------

    @Test fun periodicBondKeepsItsCanonicalVectorAndGetsAnImageEndpointOutsideTheCell() {
        // C at x = 9.5 (inside). O was kept contiguous at x = 10.5; wrapped it sits at 0.5, but the bond still runs +1 A from C.
        val st = snapshot(
            listOf(site("C", 9.5, 5.0, 5.0), site("O", 10.5, 5.0, 5.0)),
            listOf(bond(0, 1, listOf(1.0, 0.0, 0.0))),
        )
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        val lat = st.lattice!!
        // Finite C-O molecule across the +a face: the base placement (C 0.95, O 1.05) and the copy shifted by -a (C -0.05, O 0.05)
        // that puts O in the home cell; each copy is complete and keeps the canonical 1 A bond.
        assertEquals(4, unit.atomCount)
        assertEquals(2, unit.bondCount)
        val home = unit.boundary!!.homeNode
        assertFrac(listOf(0.95, 0.5, 0.5), frac(unit, lat, home[0]))
        assertFrac(listOf(0.05, 0.5, 0.5), frac(unit, lat, home[1]))
        val fracsX = (0 until unit.atomCount).map { frac(unit, lat, it)[0] }.sorted()
        assertEquals(listOf(-0.05, 0.05, 0.95, 1.05), fracsX.map { Math.round(it * 100) / 100.0 })
        val cyl = cylinders(batch(unit))
        assertEquals(2, cyl.size)
        for (c in cyl) assertEquals(1.0, len(c), 1e-5)
        assertEquals(1, unit.boundary!!.finiteComponents)
        assertEquals(0, unit.boundary!!.periodicComponents)
        // The unwrapped scene needs no image: the vector lands on the loaded O.
        assertEquals(2, SceneModel(st, DisplayMode.AS_LOADED).atomCount)
    }

    @Test fun bondWithBothEndsWrappedTogetherNeedsNoImage() {
        val st = snapshot(
            listOf(site("C", 10.5, 5.0, 5.0), site("O", 11.5, 5.0, 5.0)),
            listOf(bond(0, 1, listOf(1.0, 0.0, 0.0))),
        )
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        assertEquals(2, unit.atomCount)
        assertEquals(1.0, len(cylinders(batch(unit)).single()), 1e-5)
    }

    @Test fun triclinicBondVectorIsPreservedExactly() {
        val a = cart(listOf(0.9, 0.5, 0.5), triclinic)
        val b = cart(listOf(1.0, 0.5, 0.5), triclinic) // would wrap onto the near face (f = 0)
        val v = List(3) { b[it] - a[it] }
        val st = snapshot(listOf(site("C", a[0], a[1], a[2]), site("O", b[0], b[1], b[2])), listOf(bond(0, 1, v)), cell = triclinic)
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        assertEquals(4, unit.atomCount) // base placement + the copy shifted by -a that brings O home
        val cyl = cylinders(batch(unit))
        assertEquals(2, cyl.size)
        for (c in cyl) {
            assertEquals(v[0].toFloat(), c[4] - c[0], 1e-4f)
            assertEquals(v[1].toFloat(), c[5] - c[1], 1e-4f)
            assertEquals(v[2].toFloat(), c[6] - c[2], 1e-4f)
        }
    }

    @Test fun selfImageBondIsAPeriodicChainDrawnOneHopFromBothSides() {
        val st = snapshot(listOf(site("C", 10.5, 5.0, 5.0)), listOf(bond(0, 0, listOf(10.0, 0.0, 0.0))))
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        val lat = st.lattice!!
        // C bonded to its own +a image is a chain, not a molecule: one home atom and its two image neighbours, nothing more.
        assertEquals(1, unit.boundary!!.periodicComponents)
        assertEquals(0, unit.boundary!!.finiteComponents)
        assertEquals(3, unit.atomCount)
        assertEquals(2, unit.bondCount)
        assertFrac(listOf(0.05, 0.5, 0.5), frac(unit, lat, unit.boundary!!.homeNode[0]))
        val xs = (0 until 3).map { Math.round(frac(unit, lat, it)[0] * 100) / 100.0 }.sorted()
        assertEquals(listOf(-0.95, 0.05, 1.05), xs)
        for (c in cylinders(batch(unit))) assertEquals(10.0, len(c), 1e-5)
    }

    @Test fun coordinationRecordsStayOutOfSticksAndOutOfTheFitInUnitCellMode() {
        val st = snapshot(
            listOf(site("C", 1.0, 5.0, 5.0), site("Zn", 3.0, 5.0, 5.0)),
            listOf(bond(0, 1, listOf(80.0, 0.0, 0.0), role = "coordination")),
        )
        val unit = SceneModel(st, DisplayMode.UNIT_CELL)
        assertEquals(2, unit.atomCount)
        assertEquals(0, unit.bondCount)
        assertTrue(unit.boundRadius < 10f)
    }

    @Test fun occupancyAndGroupsFollowWrappedSitesAndImages() {
        val st = snapshot(
            listOf(site("C", 9.5, 5.0, 5.0), site("O", 10.5, 5.0, 5.0, occ = 0.4, group = "2")),
            listOf(bond(0, 1, listOf(1.0, 0.0, 0.0))),
        )
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        assertEquals(4, s.atomCount) // C, O and the copy shifted by -a
        for (i in 0 until s.atomCount) {
            val site = st.sites[s.nodeSite[i]]
            assertEquals(site.group, s.groups[i])
            assertEquals(SnapshotRules.calculateAlpha(site.occupancy) / 255f, s.alpha[i], 0f)
        }
        // Group 1 selected: the ordered C copies stay, the group 2 O copies and their bonds disappear.
        val b = FrameBatcher().also { it.rebuild(s, "1") }
        assertEquals(2, b.opaqueSphereCount + b.translucentSphereCount)
        assertEquals(0, b.opaqueCylinderCount + b.translucentCylinderCount)
        val all = FrameBatcher().also { it.rebuild(s, "2") }
        assertEquals(4, all.opaqueSphereCount + all.translucentSphereCount)
        assertEquals(2, all.translucentCylinderCount)
    }

    // ---- cell outline ---------------------------------------------------------------------------------------

    @Test fun cellOutlineHasTwelveEdgesBetweenTheEightCornersWithTheRightLengths() {
        val st = snapshot(listOf(site("C", 1.0, 1.0, 1.0)), cell = triclinic)
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        assertEquals(12, s.cellEdgeCount)
        val inst = s.cellEdgeInstances()
        assertEquals(12 * FrameBatcher.CYLINDER_FLOATS, inst.size)
        val lengths = (0 until 12).map { len(inst.copyOfRange(it * 15, it * 15 + 15)) }
        val la = sqrt(100.0); val lb = sqrt(4.0 + 81.0); val lc = sqrt(1.0 + 4.0 + 64.0)
        for (l in listOf(la, lb, lc)) assertEquals(4, lengths.count { abs(it - l) < 1e-3 })
        // Every end point is one of the 8 corners; every corner is used by exactly three edges.
        val corners = s.cellCorners!!
        val uses = IntArray(8)
        for (e in 0 until 12) for (end in intArrayOf(0, 4)) {
            val p = inst.copyOfRange(e * 15 + end, e * 15 + end + 3)
            val k = (0 until 8).single { c -> (0..2).all { abs(corners[c * 3 + it] - p[it]) < 1e-5f } }
            uses[k]++
        }
        assertTrue(uses.all { it == 3 })
        // Subtle, neutral, opaque and thin.
        assertEquals(SceneModel.CELL_EDGE_RADIUS, inst[3], 0f)
        assertTrue(SceneModel.CELL_EDGE_RADIUS < ElementStyle.BOND_RADIUS / 2f)
        assertEquals(1f, inst[10], 0f)
        assertEquals(inst[7], inst[11], 0f)
    }

    @Test fun cellCornersMatchTheLatticeGeometryRelativeToTheSites() {
        // One site at the cell origin corner: the opposite corner is a + b + c away from it.
        val st = snapshot(listOf(site("C", 0.0, 0.0, 0.0)), cell = triclinic)
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        val c = s.cellCorners!!
        assertEquals(13f, c[21] - c[0], 1e-4f)
        assertEquals(11f, c[22] - c[1], 1e-4f)
        assertEquals(8f, c[23] - c[2], 1e-4f)
        assertEquals(0f, s.x[0] - c[0], 1e-4f)
    }

    // ---- fit and camera -------------------------------------------------------------------------------------

    @Test fun cubicHomeViewLooksAlongTheCellNormalWithAUpAndRight() {
        val lat = Lattice.from(cubic10.map { r -> r.map { it.toFloat() } })!!
        val r = CellView.homeRotation(lat)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), r, 1e-6f)
        assertEquals(0f to 0f, CellView.homeTilt(lat))
        val v = ViewTransform().also { it.setHome(r, 0f, 0f); it.rotateBy(0.3f, 0.2f); it.reset() }
        val out = FloatArray(9); v.copyRotation(out)
        assertArrayEquals(r, out, 1e-6f)
        assertEquals(1f, v.zoom, 0f)
    }

    private fun ViewTransform.rotateBy(yaw: Float, pitch: Float) { rotateScreen(yaw, pitch) }

    @Test fun triclinicHomeViewIsAnOrthonormalRotationWithAFixedSkewTilt() {
        val lat = Lattice.from(triclinic.map { r -> r.map { it.toFloat() } })!!
        val r = CellView.homeRotation(lat)
        for (i in 0..2) for (j in 0..2) {
            val d = (0..2).sumOf { (r[i * 3 + it] * r[j * 3 + it]).toDouble() }
            assertEquals(if (i == j) 1.0 else 0.0, d, 1e-5)
        }
        // View z is the a x b normal; a points right in the screen plane.
        val n = lat.abNormal()
        for (k in 0..2) assertEquals(n[k].toFloat(), r[6 + k], 1e-5f)
        val a = lat.unitAxis(0)
        assertEquals(1f, (0..2).sumOf { (r[it] * a[it]).toDouble() }.toFloat(), 1e-5f)
        assertEquals(CellView.SKEW_YAW to CellView.SKEW_PITCH, CellView.homeTilt(lat))
        val v = ViewTransform().also { it.setHome(r, CellView.SKEW_YAW, CellView.SKEW_PITCH); it.reset() }
        val first = FloatArray(9); v.copyRotation(first)
        v.rotateScreen(1f, 1f); v.reset()
        val again = FloatArray(9); v.copyRotation(again)
        assertArrayEquals(first, again, 1e-6f)
    }

    @Test fun setHomeIgnoresUnusableRotationsAndFallsBackToTheDefaultOrbitStart() {
        val reference = FloatArray(9).also { ViewTransform().copyRotation(it) }
        val v = ViewTransform()
        v.setHome(floatArrayOf(Float.NaN, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
        v.reset()
        val out = FloatArray(9); v.copyRotation(out)
        assertArrayEquals(reference, out, 1e-6f)
        v.setHome(null); v.reset(); v.copyRotation(out)
        assertArrayEquals(reference, out, 1e-6f)
    }

    /** All projected extents of balls, image endpoints and corners must lie inside the orthographic viewport. */
    private fun assertEverythingInsideViewport(s: SceneModel, rot: FloatArray, aspect: Float) {
        val ext = FloatArray(2)
        s.fitExtents(rot, ext)
        val halfH = OrthoCamera.halfHeight(ext[0], ext[1], aspect)
        val halfW = halfH * aspect
        fun proj(x: Float, y: Float, z: Float) =
            floatArrayOf(rot[0] * x + rot[1] * y + rot[2] * z, rot[3] * x + rot[4] * y + rot[5] * z)
        for (i in 0 until s.atomCount) {
            val p = proj(s.x[i], s.y[i], s.z[i])
            assertTrue("atom $i x", abs(p[0]) + s.radius[i] <= halfW * OrthoCamera.FILL + 1e-4f)
            assertTrue("atom $i y", abs(p[1]) + s.radius[i] <= halfH * OrthoCamera.FILL + 1e-4f)
        }
        val c = s.cellCorners
        if (c != null) for (k in 0 until 8) {
            val p = proj(c[k * 3], c[k * 3 + 1], c[k * 3 + 2])
            assertTrue("corner $k x", abs(p[0]) <= halfW * OrthoCamera.FILL && abs(p[1]) <= halfH * OrthoCamera.FILL)
        }
    }

    @Test fun fitIncludesTheCellCornersAndPeriodicImageEndpointsAtAnyAspectAndOrientation() {
        val st = snapshot(
            listOf(site("C", 9.5, 5.0, 5.0), site("O", 10.5, 5.0, 5.0), site("N", 2.0, 2.0, 2.0)),
            listOf(bond(0, 1, listOf(1.0, 0.0, 0.0))),
        )
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        val home = s.homeRotation()!!
        val rnd = java.util.Random(11)
        for (aspect in floatArrayOf(0.45f, 1f, 1.8f)) {
            assertEverythingInsideViewport(s, home, aspect)
            val v = ViewTransform().also { it.setHome(home) }
            repeat(40) {
                v.rotateScreen((rnd.nextFloat() - 0.5f) * 3f, (rnd.nextFloat() - 0.5f) * 3f)
                val r = FloatArray(9); v.copyRotation(r)
                assertEverythingInsideViewport(s, r, aspect)
            }
        }
        // The image endpoint at 1.05 cells really widens the fit beyond the plain cell.
        val ext = FloatArray(2); s.fitExtents(home, ext)
        assertTrue(ext[0] > 5.3f)
    }

    @Test fun faceOnCubicFitIsATightSquareFilledAboutNinetyPercent() {
        val st = snapshot(listOf(site("C", 5.0, 5.0, 5.0), site("O", 6.0, 5.0, 5.0)))
        val s = SceneModel(st, DisplayMode.UNIT_CELL)
        val ext = FloatArray(2)
        s.fitExtents(s.homeRotation()!!, ext)
        // Half side 5 A of the cell (+ the thin stroke): equal in x and y, not the bounding sphere (8.7 A).
        assertEquals(ext[0], ext[1], 1e-4f)
        assertEquals(5f + SceneModel.CELL_EDGE_RADIUS, ext[0], 1e-3f)
        assertTrue(s.boundRadius > 8f)
        val h = OrthoCamera.halfHeight(ext[0], ext[1], 1f)
        assertEquals(OrthoCamera.FILL, ext[1] / h, 1e-4f)
    }

    @Test fun orthographicProjectionHasNoPerspectiveAndZoomScalesIt() {
        val p = FloatArray(16)
        OrthoCamera.projection(5f, 5f, 8f, 1f, 1f, p)
        assertEquals(1f, p[15], 0f)
        assertEquals(0f, p[11], 0f)
        val scale1 = p[0]
        OrthoCamera.projection(5f, 5f, 8f, 1f, 2f, p)
        assertEquals(2f * scale1, p[0], 1e-6f)
        // Depth range contains the whole bounding sphere around the model-view origin.
        val d = OrthoCamera.distance(8f)
        assertTrue(OrthoCamera.near(8f) > 0f && OrthoCamera.near(8f) < d - 8f)
        assertTrue(OrthoCamera.far(8f) > d + 8f)
    }

    // ---- axis labels ----------------------------------------------------------------------------------------

    @Test fun axisLabelsAndArrowsStayInsideTheViewForAnyOrientation() {
        val axes = Array(3) { Lattice.from(triclinic.map { r -> r.map { it.toFloat() } })!!.unitAxis(it) }
        val cubicAxes = arrayOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f))
        val rnd = java.util.Random(5)
        val labelW = 14f; val labelH = 30f
        for (size in floatArrayOf(250f, 160f)) {
            for (set in listOf(axes, cubicAxes)) {
                val v = ViewTransform()
                v.setHome(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
                v.reset()
                repeat(300) { n ->
                    if (n > 0) v.rotateScreen((rnd.nextFloat() - 0.5f) * 3f, (rnd.nextFloat() - 0.5f) * 3f)
                    val r = FloatArray(9); v.copyRotation(r)
                    val l = AxisLayout.layout(r, set, size, size, labelW, labelH, margin = 2f, pad = 3f)
                    for (i in 0 until 3) {
                        assertTrue(l.labelX[i] - labelW / 2f >= 2f - 1e-3f)
                        assertTrue(l.labelX[i] + labelW / 2f <= size - 2f + 1e-3f)
                        assertTrue(l.labelY[i] - labelH / 2f >= 2f - 1e-3f)
                        assertTrue(l.labelY[i] + labelH / 2f <= size - 2f + 1e-3f)
                        assertTrue(l.tipX[i] in 0f..size && l.tipY[i] in 0f..size)
                    }
                }
            }
        }
    }

    @Test fun axisLabelOfAnAxisPointingAtTheViewerSitsBesideTheOriginAndNotOnTopOfAnArrow() {
        val cubicAxes = arrayOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f))
        val l = AxisLayout.layout(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), cubicAxes, 250f, 250f, 14f, 30f, 2f, 3f)
        assertTrue(l.foreshortened[2])
        assertFalse(l.foreshortened[0] || l.foreshortened[1])
        assertTrue(l.labelX[0] > l.originX && abs(l.labelY[0] - l.originY) < 1f) // a to the right
        assertTrue(l.labelY[1] < l.originY && abs(l.labelX[1] - l.originX) < 1f) // b up
        val dxC = l.labelX[2] - l.originX; val dyC = l.labelY[2] - l.originY
        assertTrue(dxC * dxC + dyC * dyC > 0f)
        // c's label must not overlap the a or b labels.
        for (j in 0..1) assertTrue(abs(l.labelX[2] - l.labelX[j]) >= 14f || abs(l.labelY[2] - l.labelY[j]) >= 30f)
    }

    // ---- mode switching never mutates data ----------------------------------------------------------------------

    @Test fun buildingScenesInEitherModeNeverMutatesTheStructure() {
        val st = snapshot(
            listOf(site("C", 9.5, 5.0, 5.0, frac = listOf(0.95, 0.5, 0.5)), site("O", 10.5, 5.0, 5.0, frac = listOf(1.05, 0.5, 0.5))),
            listOf(bond(0, 1, listOf(1.0, 0.0, 0.0))),
        )
        val sitesBefore = st.sites.toList(); val bondsBefore = st.bonds.toList(); val cellBefore = st.cell
        repeat(3) {
            SceneModel(st, DisplayMode.UNIT_CELL)
            SceneModel(st, DisplayMode.AS_LOADED)
        }
        assertEquals(sitesBefore, st.sites)
        assertEquals(bondsBefore, st.bonds)
        assertEquals(cellBefore, st.cell)
    }

    @Test fun parserReadsCanonicalFractionAndImageShiftAndIgnoresMalformedOnes() {
        val s = snapshot(listOf(
            site("C", 1.0, 2.0, 3.0, frac = listOf(0.1, 0.2, 0.3)).put("image_shift", JSONArray(listOf(1, 0, -1))),
            site("N", 1.0, 2.0, 3.0).put("fractional_position", JSONArray(listOf(0.1, 0.2))).put("image_shift", JSONArray(listOf(0.5, 0, 0))),
            site("O", 1.0, 2.0, 3.0),
        ))
        assertEquals(Vec3(0.1f, 0.2f, 0.3f), s.sites[0].fractional)
        assertEquals(listOf(1, 0, -1), s.sites[0].imageShift)
        assertNull(s.sites[1].fractional); assertNull(s.sites[1].imageShift)
        assertNull(s.sites[2].fractional); assertNull(s.sites[2].imageShift)
    }

    // ---- session: mode is display state only -------------------------------------------------------------------------

    private fun TestScope.controllerFixture(): Pair<SessionController, GatedBackend> {
        val backend = GatedBackend()
        val c = SessionController(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            io = StandardTestDispatcher(testScheduler),
            tempDir = File(tmp.root, "cif"),
            backend = backend,
        )
        return c to backend
    }

    private fun cellSnapshotJson(withCell: Boolean = true) = JSONObject()
        .put("sites", JSONArray(listOf(site("C", 9.5, 5.0, 5.0, group = "1", occ = 0.6), site("O", 10.5, 5.0, 5.0, group = "2", occ = 0.4))))
        .put("bonds", JSONArray(listOf(bond(0, 1, listOf(1.0, 0.0, 0.0)))))
        .put("revision", 1)
        .apply { if (withCell) put("cell", JSONArray(cubic10.map { JSONArray(it) })) }

    @Test fun unitCellIsTheDefaultAndSwitchingModesChangesNoDataOrExport() = runTest {
        val (c, backend) = controllerFixture()
        c.load("dap.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.single().result.complete(cellSnapshotJson().toString())
        advanceUntilIdle()
        assertEquals(DisplayMode.UNIT_CELL, c.state.value.displayMode)
        assertTrue(c.state.value.canChooseDisplayMode)

        c.commit()
        advanceUntilIdle()
        backend.commitCalls.single().result.complete(TestData.commitJson(cellSnapshotJson().put("revision", 2), TestData.CIF_TEXT))
        advanceUntilIdle()
        val committed = c.state.value
        assertTrue(committed.committed)
        assertEquals(DisplayMode.UNIT_CELL, committed.displayMode) // commit keeps the user's mode choice

        c.setDisplayMode(DisplayMode.AS_LOADED)
        val asLoaded = c.state.value
        assertEquals(DisplayMode.AS_LOADED, asLoaded.displayMode)
        c.setDisplayMode(DisplayMode.UNIT_CELL)
        val back = c.state.value
        for (s in listOf(asLoaded, back)) {
            assertSame(committed.structure, s.structure)
            assertSame(committed.exportCif, s.exportCif)
            assertEquals(committed.committed, s.committed)
            assertEquals(committed.selection, s.selection)
            assertEquals(committed.sourceName, s.sourceName)
            assertEquals(committed.phase, s.phase)
        }
        assertEquals(TestData.CIF_TEXT, back.exportCif)
        assertEquals(1, backend.analyzeCalls.size) // no analysis was rerun
        assertEquals(1, backend.commitCalls.size)
    }

    @Test fun controllerFallsBackToAsLoadedWithoutACellAndOffersNoChoice() = runTest {
        val (c, backend) = controllerFixture()
        c.load("nocell.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.single().result.complete(cellSnapshotJson(withCell = false).toString())
        advanceUntilIdle()
        assertEquals(DisplayMode.AS_LOADED, c.state.value.displayMode)
        assertFalse(c.state.value.canChooseDisplayMode)
        assertEquals(DisplayMode.UNIT_CELL, c.state.value.requestedDisplayMode) // request is kept, just not applicable
    }

    @Test fun newLoadReturnsToTheUnitCellDefault() = runTest {
        val (c, backend) = controllerFixture()
        c.load("a.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.last().result.complete(cellSnapshotJson().toString())
        advanceUntilIdle()
        c.setDisplayMode(DisplayMode.AS_LOADED)
        c.load("b.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.last().result.complete(cellSnapshotJson().toString())
        advanceUntilIdle()
        assertEquals(DisplayMode.UNIT_CELL, c.state.value.displayMode)
    }

    @Test fun emptyDisorderSectionIsHiddenWhenThereAreNoSelectableGroups() = runTest {
        val (c, backend) = controllerFixture()
        c.load("ordered.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.single().result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertTrue(c.state.value.structure!!.groups.isEmpty())
        assertFalse(c.state.value.canSelect)
        // Groups present: selectable again.
        c.load("disordered.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        backend.analyzeCalls.last().result.complete(cellSnapshotJson().toString())
        advanceUntilIdle()
        assertTrue(c.state.value.canSelect)
    }
}
