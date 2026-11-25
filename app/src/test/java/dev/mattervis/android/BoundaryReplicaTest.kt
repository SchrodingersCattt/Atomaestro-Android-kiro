package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeNotNull
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Unit cell display = MatterVis desktop boundary replicas: complete finite molecules at bounded translations, one-hop
 * image endpoints for periodic networks. The structure itself (sites, bonds, counts) is never changed.
 */
class BoundaryReplicaTest {
    private val cubic10 = listOf(listOf(10.0, 0.0, 0.0), listOf(0.0, 10.0, 0.0), listOf(0.0, 0.0, 10.0))
    private val triclinic = listOf(listOf(10.0, 0.0, 0.0), listOf(2.0, 9.0, 0.0), listOf(1.0, 2.0, 8.0))

    private fun site(symbol: String, x: Double, y: Double, z: Double, occ: Double = 1.0, group: String = ".") =
        TestData.site(symbol, x, y, z, occ, group)

    private fun bond(l: Int, r: Int, vec: List<Double>?, shift: List<Int>? = null, role: String = "covalent") =
        JSONObject().put("left", l).put("right", r).put("role", role).also {
            if (vec != null) it.put("vector_A", JSONArray(vec))
            if (shift != null) it.put("right_image_shift", JSONArray(shift))
        }

    private fun structure(sites: List<JSONObject>, bonds: List<JSONObject>, cell: List<List<Double>> = cubic10): Structure {
        val root = JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray(bonds)).put("revision", 1)
            .put("cell", JSONArray(cell.map { JSONArray(it) }))
        return SnapshotParser.parse(root.toString())
    }

    private fun cart(f: List<Double>, cell: List<List<Double>>) =
        List(3) { k -> f[0] * cell[0][k] + f[1] * cell[1][k] + f[2] * cell[2][k] }

    private fun diff(a: List<Double>, b: List<Double>) = List(3) { b[it] - a[it] }

    private fun unit(st: Structure) = SceneModel(st, DisplayMode.UNIT_CELL)

    /** Fractional coordinates of node [i] with respect to the cell (scene corner 0 is the cell origin). */
    private fun frac(s: SceneModel, lat: Lattice, i: Int): DoubleArray {
        val c = s.cellCorners!!
        return lat.toFractional((s.x[i] - c[0]).toDouble(), (s.y[i] - c[1]).toDouble(), (s.z[i] - c[2]).toDouble())
    }

    private fun degrees(s: SceneModel): IntArray {
        val d = IntArray(s.atomCount)
        for (b in 0 until s.bondCount) { d[s.bondA[b]]++; d[s.bondB[b]]++ }
        return d
    }

    private fun length(s: SceneModel, b: Int): Double {
        val dx = (s.x[s.bondA[b]] - s.x[s.bondB[b]]).toDouble()
        val dy = (s.y[s.bondA[b]] - s.y[s.bondB[b]]).toDouble()
        val dz = (s.z[s.bondA[b]] - s.z[s.bondB[b]]).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** Every site has exactly one node at its home-cell position and that node shows every real bond of the site. */
    private fun assertHomeAtomsComplete(st: Structure, s: SceneModel) {
        val expected = IntArray(st.sites.size)
        for (b in st.bonds) if (b.isStick) { expected[b.left]++; expected[b.right]++ }
        val deg = degrees(s)
        val home = s.boundary!!.homeNode
        val lat = st.lattice!!
        for (i in st.sites.indices) {
            assertEquals("site $i is the node's site", i, s.nodeSite[home[i]])
            assertEquals("bonds shown on home atom of site $i", expected[i], deg[home[i]])
            val f = frac(s, lat, home[i])
            for (k in 0..2) assertTrue("home fraction ${f[k]}", f[k] >= -1e-4 && f[k] < 1.0 + 1e-4)
        }
    }

    private fun assertMetadataUntouched(st: Structure, sitesBefore: List<Site>, bondsBefore: List<Bond>) {
        assertEquals(sitesBefore, st.sites)
        assertEquals(bondsBefore, st.bonds)
    }

    // ---- real DAP-4 fixture -------------------------------------------------------------------------------------

    private val dap4Json: String by lazy {
        optionalBoundaryReplicaTestFixture().bufferedReader().readText()
    }
    private val dap4 by lazy { SnapshotParser.parse(dap4Json) }

    @Test fun dap4HasEveryHomeAtomWithAllItsBondsAndCompleteMolecules() {
        val st = dap4
        val before = st.sites.toList() to st.bonds.toList()
        val s = unit(st)
        val b = s.boundary!!
        // 40 molecules, none periodic. The upstream rule (face tolerance 0.03) and a closed-cell translation rule agree here:
        // 689 displayed spheres (368 sites + 321 boundary copies) and 616 sticks (344 + 272), re-derived independently.
        assertEquals(40, b.finiteComponents)
        assertEquals(0, b.periodicComponents)
        assertEquals(0, b.downgradedComponents)
        assertEquals(689, s.atomCount)
        assertEquals(616, s.bondCount)
        assertHomeAtomsComplete(st, s)
        // The 79 bonds that cross a face in the loaded coordinates no longer leave isolated atoms: no node is bondless.
        assertEquals(79, st.bonds.count { bd ->
            val l = st.sites[bd.left]; val r = st.sites[bd.right]
            val fl = st.lattice!!.homeFraction(l); val fr = st.lattice!!.homeFraction(r)
            val d = st.lattice!!.toFractional((r.x - l.x).toDouble(), (r.y - l.y).toDouble(), (r.z - l.z).toDouble())
            (0..2).any { abs(fl[it] + d[it] - fr[it]) > 0.5 }
        })
        assertTrue(degrees(s).all { it > 0 })
        // Structure metadata is the real one.
        assertEquals(368, st.sites.size)
        assertEquals(344, st.bonds.size)
        assertEquals(before.first, st.sites)
        assertEquals(before.second, st.bonds)
        assertEquals("368 atoms · 344 bonds", ViewLabels.summary(st))
    }

    @Test fun dap4SticksAreRealBondsOnly() {
        val st = dap4
        val s = unit(st)
        val real = st.bonds.map { bd ->
            val l = st.sites[bd.left]; val r = st.sites[bd.right]
            sqrt(((r.x - l.x) * (r.x - l.x) + (r.y - l.y) * (r.y - l.y) + (r.z - l.z) * (r.z - l.z)).toDouble())
        }
        val maxReal = real.max()
        // Not one displayed stick is longer than the longest real bond (no spurious cell-spanning bond), and each one
        // joins two copies of the two sites of one record, with that record's length.
        val lengths = real.map { Math.round(it * 1000.0) }.toSet()
        for (k in 0 until s.bondCount) {
            val len = length(s, k)
            assertTrue("stick $k length $len", len <= maxReal + 1e-3)
            assertTrue("stick $k length $len is a real bond length", Math.round(len * 1000.0) in lengths ||
                (Math.round(len * 1000.0) - 1 in lengths) || (Math.round(len * 1000.0) + 1 in lengths))
        }
        // All displayed atoms stay in or near the home cell (within one face tolerance + a bond of the cell).
        val lat = st.lattice!!
        for (i in 0 until s.atomCount) for (f in frac(s, lat, i)) assertTrue("f=$f", f > -0.15 && f < 1.15)
    }

    @Test fun dap4CopiesCarrySiteElementOccupancyAndGroup() {
        val st = dap4
        val s = unit(st)
        var partial = 0
        for (i in 0 until s.atomCount) {
            val site = st.sites[s.nodeSite[i]]
            assertEquals(site.group, s.groups[i])
            assertEquals(SnapshotRules.calculateAlpha(site.occupancy) / 255f, s.alpha[i], 0f)
            assertEquals(ElementStyle.styleFor(site.symbol).color and 0xFFFFFF, s.color[i])
            assertEquals(ElementStyle.styleFor(site.symbol).displayRadius, s.radius[i], 0f)
            if (site.occupancy < 1f) partial++
        }
        val batch = FrameBatcher().also { it.rebuild(s, null) }
        assertEquals(partial, batch.translucentSphereCount)
        assertEquals(689, batch.opaqueSphereCount + batch.translucentSphereCount)
        assertEquals(616, batch.opaqueCylinderCount + batch.translucentCylinderCount)
    }

    @Test fun dap4WithCanonicalFieldsGivesTheSameSceneAndAsLoadedIsUntouched() {
        // The same structure the way current MatterVis reports it: fractional_position, image_shift, vector_A and right_image_shift.
        val root = JSONObject(dap4Json)
        val lat = dap4.lattice!!
        val sites = root.getJSONArray("sites")
        for (i in 0 until sites.length()) {
            val p = sites.getJSONObject(i).getJSONArray("position")
            val f = lat.toFractional(p.getDouble(0), p.getDouble(1), p.getDouble(2))
            sites.getJSONObject(i).put("fractional_position", JSONArray(f.toList()))
                .put("image_shift", JSONArray(listOf(Math.floor(f[0]).toInt(), Math.floor(f[1]).toInt(), Math.floor(f[2]).toInt())))
        }
        val bonds = root.getJSONArray("bonds")
        for (k in 0 until bonds.length()) {
            val bd = bonds.getJSONObject(k)
            val l = dap4.sites[bd.getInt("left")]; val r = dap4.sites[bd.getInt("right")]
            val v = listOf((r.x - l.x).toDouble(), (r.y - l.y).toDouble(), (r.z - l.z).toDouble())
            val fl = lat.homeFraction(l); val fr = lat.homeFraction(r); val fv = lat.toFractional(v[0], v[1], v[2])
            bd.put("role", "covalent").put("vector_A", JSONArray(v))
                .put("right_image_shift", JSONArray(List(3) { Math.rint(fl[it] + fv[it] - fr[it]).toInt() }))
        }
        val rich = SnapshotParser.parse(root.toString())
        val a = unit(dap4); val b = unit(rich)
        assertEquals(a.atomCount, b.atomCount)
        assertEquals(a.bondCount, b.bondCount)
        assertEquals(689, b.atomCount)
        assertEquals(616, b.bondCount)
        assertHomeAtomsComplete(rich, b)
        // As loaded: exactly the reported structure, nothing replicated.
        val loaded = SceneModel(dap4, DisplayMode.AS_LOADED)
        assertNull(loaded.boundary)
        assertEquals(368, loaded.atomCount)
        assertEquals(344, loaded.bondCount)
    }

    @Test fun dap4IsInvariantToWholeCellTranslationOfTheLoadedCoordinates() {
        val lat = dap4.lattice!!
        val root = JSONObject(dap4Json)
        val shiftCart = lat.toCartesian(1.0, -2.0, 3.0)
        val sites = root.getJSONArray("sites")
        for (i in 0 until sites.length()) {
            val p = sites.getJSONObject(i).getJSONArray("position")
            sites.getJSONObject(i).put("position", JSONArray(List(3) { p.getDouble(it) + shiftCart[it] }))
        }
        val moved = SnapshotParser.parse(root.toString())
        val s = unit(moved)
        assertEquals(689, s.atomCount)
        assertEquals(616, s.bondCount)
        assertHomeAtomsComplete(moved, s)
    }

    // ---- boundary-crossing molecule --------------------------------------------------------------------------------

    // C(0.92) - O(1.04, i.e. across the +a face) - H(1.10): contiguous in the loaded coordinates.
    private val crossingSites = listOf(site("C", 9.2, 5.0, 5.0), site("O", 10.4, 5.0, 5.0), site("H", 11.0, 5.0, 5.0))
    private val crossingBonds = listOf(
        bond(0, 1, listOf(1.2, 0.0, 0.0), listOf(1, 0, 0)),
        bond(1, 2, listOf(0.6, 0.0, 0.0), listOf(0, 0, 0)),
    )

    @Test fun boundaryCrossingMoleculeIsDrawnCompleteAtEveryRequiredTranslation() {
        val st = structure(crossingSites, crossingBonds)
        val s = unit(st)
        val lat = st.lattice!!
        // Base placement (anchor C home) and the copy shifted by -a that brings O and H home.
        assertEquals(6, s.atomCount)
        assertEquals(4, s.bondCount)
        assertEquals(1, s.boundary!!.finiteComponents)
        assertEquals(2, s.boundary!!.copies)
        assertHomeAtomsComplete(st, s)
        val deg = degrees(s)
        val home = s.boundary!!.homeNode
        assertEquals(listOf(1, 2, 1), home.map { deg[it] }) // O has both its bonds at home, not a lone endpoint
        // Both copies hold all three atoms, a lattice vector apart, with the canonical bond lengths.
        for (site in 0..2) {
            val xs = (0 until s.atomCount).filter { s.nodeSite[it] == site }.map { frac(s, lat, it)[0] }.sorted()
            assertEquals(2, xs.size)
            assertEquals(1.0, xs[1] - xs[0], 1e-4)
        }
        val lens = (0 until s.bondCount).map { length(s, it) }.sorted()
        assertEquals(listOf(0.6, 0.6, 1.2, 1.2), lens.map { Math.round(it * 10) / 10.0 })
        // Each displayed bond joins two atoms of the same copy (no bond spans the cell).
        for (k in 0 until s.bondCount) assertTrue(length(s, k) < 2.0)
    }

    @Test fun explicitAndDerivedImageShiftsGiveTheSameScene() {
        val withShift = unit(structure(crossingSites, crossingBonds))
        val without = unit(structure(crossingSites, crossingBonds.map { b -> JSONObject(b.toString()).also { it.remove("right_image_shift") } }))
        assertEquals(withShift.atomCount, without.atomCount)
        assertEquals(withShift.bondCount, without.bondCount)
        for (i in 0 until withShift.atomCount) {
            assertEquals(withShift.x[i], without.x[i], 1e-5f)
            assertEquals(withShift.y[i], without.y[i], 1e-5f)
        }
    }

    @Test fun cornerMoleculeGetsAllEightFaceEdgeAndCornerImages() {
        // O at the (0,0,0) corner (0.01 each), H a bond away along +a (still inside).
        val st = structure(
            listOf(site("O", 0.1, 0.1, 0.1), site("H", 0.9, 0.1, 0.1)),
            listOf(bond(0, 1, listOf(0.8, 0.0, 0.0), listOf(0, 0, 0))),
        )
        val s = unit(st)
        assertEquals(16, s.atomCount) // 8 complete copies of the O-H molecule
        assertEquals(8, s.bondCount)
        assertEquals(8, s.boundary!!.copies)
        assertHomeAtomsComplete(st, s)
    }

    @Test fun faceToleranceIsUpstreamsThreeHundredthsOfACell() {
        assertEquals(0.03, BoundaryReplicas.FACE_TOLERANCE, 0.0)
        // 0.25 A in a 10 A cell is 0.025 (inside the tolerance), 0.4 A is 0.04 (outside).
        val near = unit(structure(listOf(site("C", 5.0, 5.0, 0.25)), emptyList()))
        val far = unit(structure(listOf(site("C", 5.0, 5.0, 0.4)), emptyList()))
        assertEquals(2, near.atomCount)
        assertEquals(1, far.atomCount)
        assertEquals(2, unit(structure(listOf(site("C", 5.0, 5.0, 9.75)), emptyList())).atomCount)
        assertEquals(1, unit(structure(listOf(site("C", 5.0, 5.0, 9.6)), emptyList())).atomCount)
    }

    // ---- non-orthogonal cell -----------------------------------------------------------------------------------

    @Test fun triclinicCellCopiesAreTranslatedByTheExactLatticeVector() {
        // C at b-fraction 0.98 bonded to O across the b face (1.02), cell with skewed b and c.
        val fa = listOf(0.5, 0.98, 0.5); val fb = listOf(0.5, 1.02, 0.5)
        val pa = cart(fa, triclinic); val pb = cart(fb, triclinic)
        val st = structure(
            listOf(site("C", pa[0], pa[1], pa[2]), site("O", pb[0], pb[1], pb[2])),
            listOf(bond(0, 1, diff(pa, pb), listOf(0, 1, 0))),
            cell = triclinic,
        )
        assertFalse(st.lattice!!.isOrthogonal)
        val s = unit(st)
        assertEquals(4, s.atomCount)
        assertEquals(2, s.bondCount)
        assertHomeAtomsComplete(st, s)
        // The two C nodes differ by exactly the b vector (2, 9, 0), not by a Cartesian y step.
        val cs = (0 until s.atomCount).filter { s.nodeSite[it] == 0 }
        assertEquals(2, cs.size)
        val d = listOf((s.x[cs[1]] - s.x[cs[0]]).toDouble(), (s.y[cs[1]] - s.y[cs[0]]).toDouble(), (s.z[cs[1]] - s.z[cs[0]]).toDouble())
        val sign = if (d[1] > 0) 1.0 else -1.0
        assertEquals(2.0, sign * d[0], 1e-3)
        assertEquals(9.0, sign * d[1], 1e-3)
        assertEquals(0.0, sign * d[2], 1e-3)
        for (k in 0 until s.bondCount) assertEquals(sqrt(pb.indices.sumOf { (pb[it] - pa[it]) * (pb[it] - pa[it]) }), length(s, k), 1e-3)
    }

    // ---- partial occupancy, disorder groups, mixed components --------------------------------------------------------

    @Test fun mixedGroupComponentKeepsGeometryAndFiltersOnlyVisibility() {
        // C(.) bonded to two alternative O positions (groups 1 and 2) across the +a face.
        val st = structure(
            listOf(site("C", 9.5, 5.0, 5.0), site("O", 10.5, 5.0, 5.0, 0.6, "1"), site("O", 10.6, 5.3, 5.0, 0.4, "2")),
            listOf(
                bond(0, 1, listOf(1.0, 0.0, 0.0), listOf(1, 0, 0)),
                bond(0, 2, listOf(1.1, 0.3, 0.0), listOf(1, 0, 0)),
            ),
        )
        val s = unit(st)
        assertEquals(6, s.atomCount) // one component (mixed groups), two copies
        assertEquals(4, s.bondCount)
        assertHomeAtomsComplete(st, s)
        for (i in 0 until s.atomCount) {
            val site = st.sites[s.nodeSite[i]]
            assertEquals(site.group, s.groups[i])
            assertEquals(SnapshotRules.calculateAlpha(site.occupancy) / 255f, s.alpha[i], 0f)
        }
        val all = FrameBatcher().also { it.rebuild(s, null) }
        assertEquals(6, all.opaqueSphereCount + all.translucentSphereCount)
        assertEquals(4, all.translucentSphereCount)
        assertEquals(4, all.translucentCylinderCount)
        val g1 = FrameBatcher().also { it.rebuild(s, "1") }
        assertEquals(4, g1.opaqueSphereCount + g1.translucentSphereCount) // C, C copy, O1, O1 copy
        assertEquals(2, g1.translucentCylinderCount)
        val g2 = FrameBatcher().also { it.rebuild(s, "2") }
        assertEquals(4, g2.opaqueSphereCount + g2.translucentSphereCount)
        assertEquals(2, g2.translucentCylinderCount)
        // Selection is view-only: the scene object is the same geometry for every selection.
        assertEquals(6, s.atomCount)
    }

    // ---- periodic networks and cycles ---------------------------------------------------------------------------------

    @Test fun chainWithNonzeroCycleIsPeriodicNotAFiniteMolecule() {
        // A(0.5) - B(3.8) - C(7.1) - A(10.4): closing the ring needs a +a image, so it is an infinite chain.
        val st = structure(
            listOf(site("C", 0.5, 5.0, 5.0), site("C", 3.8, 5.0, 5.0), site("C", 7.1, 5.0, 5.0)),
            listOf(
                bond(0, 1, listOf(3.3, 0.0, 0.0), listOf(0, 0, 0)),
                bond(1, 2, listOf(3.3, 0.0, 0.0), listOf(0, 0, 0)),
                bond(2, 0, listOf(3.4, 0.0, 0.0), listOf(1, 0, 0)),
            ),
        )
        val s = unit(st)
        assertEquals(1, s.boundary!!.periodicComponents)
        assertEquals(0, s.boundary!!.finiteComponents)
        // 3 home atoms + the +a image of A (end of C's bond) + the -a image of C (end of A's bond); 2 + 2 sticks.
        assertEquals(5, s.atomCount)
        assertEquals(4, s.bondCount)
        assertHomeAtomsComplete(st, s)
        assertEquals(listOf(3.3, 3.3, 3.4, 3.4), (0 until s.bondCount).map { Math.round(length(s, it) * 10) / 10.0 }.sorted())
    }

    @Test fun cubicNetOfOneAtomPerCellStaysBounded() {
        val a = 4.0
        val st = structure(
            listOf(site("Zn", 2.0, 2.0, 2.0)),
            listOf(
                bond(0, 0, listOf(a, 0.0, 0.0), listOf(1, 0, 0)),
                bond(0, 0, listOf(0.0, a, 0.0), listOf(0, 1, 0)),
                bond(0, 0, listOf(0.0, 0.0, a), listOf(0, 0, 1)),
            ),
            cell = listOf(listOf(a, 0.0, 0.0), listOf(0.0, a, 0.0), listOf(0.0, 0.0, a)),
        )
        val s = unit(st)
        assertEquals(1, s.boundary!!.periodicComponents)
        assertEquals(7, s.atomCount) // the atom and its six neighbours
        assertEquals(6, s.bondCount)
        assertHomeAtomsComplete(st, s)
        for (k in 0 until s.bondCount) assertEquals(a, length(s, k), 1e-3)
    }

    @Test fun largePeriodicFrameworkGrowsLinearlyAndKeepsEveryHomeBond() {
        // A 12 x 12 x 12 simple-cubic net (3 A spacing) whose boundary bonds wrap with nonzero image shifts, like a MOF.
        val n = 12; val d = 3.0; val edge = n * d
        val sites = ArrayList<JSONObject>(); val bonds = ArrayList<JSONObject>()
        fun id(i: Int, j: Int, k: Int) = ((i % n) * n + (j % n)) * n + (k % n)
        for (i in 0 until n) for (j in 0 until n) for (k in 0 until n) sites.add(site("Zn", d * i + 1.5, d * j + 1.5, d * k + 1.5))
        for (i in 0 until n) for (j in 0 until n) for (k in 0 until n) {
            bonds.add(bond(id(i, j, k), id(i + 1, j, k), listOf(d, 0.0, 0.0), listOf(if (i == n - 1) 1 else 0, 0, 0)))
            bonds.add(bond(id(i, j, k), id(i, j + 1, k), listOf(0.0, d, 0.0), listOf(0, if (j == n - 1) 1 else 0, 0)))
            bonds.add(bond(id(i, j, k), id(i, j, k + 1), listOf(0.0, 0.0, d), listOf(0, 0, if (k == n - 1) 1 else 0)))
        }
        val st = structure(sites, bonds, listOf(listOf(edge, 0.0, 0.0), listOf(0.0, edge, 0.0), listOf(0.0, 0.0, edge)))
        val s = unit(st)
        assertEquals(1, s.boundary!!.periodicComponents)
        assertEquals(0, s.boundary!!.finiteComponents)
        val wrapBonds = 3 * n * n
        assertEquals(n * n * n + 2 * wrapBonds, s.atomCount) // one image of each end of each wrapping bond, nothing else
        assertEquals(3 * n * n * n + wrapBonds, s.bondCount)
        assertTrue(s.atomCount <= st.sites.size + 2 * st.bonds.size)
        assertHomeAtomsComplete(st, s)
        for (k in 0 until s.bondCount) assertEquals(d, length(s, k), 1e-3)
        assertEquals(n * n * n, st.sites.size)
        assertEquals(3 * n * n * n, st.bonds.size)
    }

    @Test fun acyclicComponentSpanningTheCellIsTreatedAsPeriodicWithoutCopies() {
        val st = structure(
            listOf(site("C", 0.3, 5.0, 5.0), site("C", 3.4, 5.0, 5.0), site("C", 6.5, 5.0, 5.0), site("C", 9.8, 5.0, 5.0)),
            listOf(
                bond(0, 1, listOf(3.1, 0.0, 0.0), listOf(0, 0, 0)),
                bond(1, 2, listOf(3.1, 0.0, 0.0), listOf(0, 0, 0)),
                bond(2, 3, listOf(3.3, 0.0, 0.0), listOf(0, 0, 0)),
            ),
        )
        val s = unit(st)
        assertEquals(1, s.boundary!!.periodicComponents)
        assertEquals(4, s.atomCount)
        assertEquals(3, s.bondCount)
        assertHomeAtomsComplete(st, s)
    }

    @Test fun copyBudgetFallsBackToTheBoundedPeriodicRuleStillShowingEveryBond() {
        val st = structure(crossingSites, crossingBonds)
        val s = BoundaryReplicas.build(st, st.lattice!!, maxNodes = 5)
        assertEquals(0, s.finiteComponents)
        assertEquals(1, s.downgradedComponents)
        assertEquals(1, s.periodicComponents)
        assertEquals(5, s.graph.nodeCount) // 3 home atoms + one image of C and of O
        assertEquals(3, s.graph.edgeCount)
        val deg = IntArray(s.graph.nodeCount)
        for (e in 0 until s.graph.edgeCount) { deg[s.graph.edgeA[e]]++; deg[s.graph.edgeB[e]]++ }
        assertEquals(listOf(1, 2, 1), s.homeNode.map { deg[it] })
    }

    // ---- duplicates, odd records, fallbacks ----------------------------------------------------------------------------

    @Test fun duplicateAndMirroredRecordsDrawOneStick() {
        val st = structure(
            crossingSites.take(2),
            listOf(
                bond(0, 1, listOf(1.2, 0.0, 0.0), listOf(1, 0, 0)),
                bond(0, 1, listOf(1.2, 0.0, 0.0), listOf(1, 0, 0)),
                bond(1, 0, listOf(-1.2, 0.0, 0.0), listOf(-1, 0, 0)),
            ),
        )
        val s = unit(st)
        assertEquals(4, s.atomCount) // two copies of the two atoms
        assertEquals(2, s.bondCount) // one stick per copy, not three
        assertEquals(3, st.bonds.size) // the reported records are untouched
    }

    @Test fun coordinationRecordsNeverJoinComponentsOrBecomeSticks() {
        val st = structure(
            listOf(site("C", 1.0, 5.0, 5.0), site("Zn", 9.0, 5.0, 5.0)),
            listOf(bond(0, 1, listOf(-2.0, 0.0, 0.0), listOf(-1, 0, 0), role = "coordination")),
        )
        val s = unit(st)
        assertEquals(0, s.bondCount)
        assertEquals(2, s.boundary!!.finiteComponents) // two separate single-atom components
        assertEquals(2, s.atomCount)
    }

    @Test fun vectorThatIsNotALatticeDisplacementKeepsTheLegacyOneHopEndpoint() {
        // O is 1.5 A from C but the reported vector is 1.3 A: no integer shift reproduces it.
        val st = structure(
            listOf(site("C", 2.0, 5.0, 5.0), site("O", 3.5, 5.0, 5.0)),
            listOf(bond(0, 1, listOf(1.3, 0.0, 0.0))),
        )
        val s = unit(st)
        assertEquals(3, s.atomCount) // C, O and the shared endpoint of the 1.3 A stick
        assertEquals(1, s.bondCount)
        assertEquals(1.3, length(s, 0), 1e-4)
        assertEquals(s.boundary!!.homeNode[0], s.bondA[0])
    }

    @Test fun parserKeepsRightImageShiftAndIgnoresMalformedOnes() {
        val st = structure(
            listOf(site("C", 1.0, 1.0, 1.0), site("O", 2.0, 1.0, 1.0)),
            listOf(
                bond(0, 1, listOf(1.0, 0.0, 0.0), listOf(0, 1, -1)),
                bond(0, 1, listOf(1.0, 0.0, 0.0)),
                JSONObject().put("left", 0).put("right", 1).put("right_image_shift", JSONArray("[0.5,0,0]")),
            ),
        )
        assertEquals(listOf(0, 1, -1), st.bonds[0].rightImageShift)
        assertNull(st.bonds[1].rightImageShift)
        assertNull(st.bonds[2].rightImageShift)
        assertNotNull(st.bonds[0].vector)
    }

    @Test fun buildingTheSceneNeverChangesTheStructure() {
        val st = structure(crossingSites, crossingBonds)
        val before = st.sites.toList() to st.bonds.toList()
        repeat(2) { unit(st); SceneModel(st, DisplayMode.AS_LOADED) }
        assertMetadataUntouched(st, before.first, before.second)
        assertEquals("3 atoms · 2 bonds", ViewLabels.summary(st))
    }
}

private fun optionalBoundaryReplicaTestFixture(): java.io.InputStream {
    val stream = object {}.javaClass.getResourceAsStream("/dap4_snapshot.json")
    assumeNotNull(stream)
    return requireNotNull(stream)
}
