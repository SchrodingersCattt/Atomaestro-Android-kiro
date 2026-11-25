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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Disorder groups only mean something inside their assembly. The fixture mirrors the real local CIF
 * `upstream/MolCrysKit/tests/data/cif/synthetic_two_assemblies.cif`: an ordered O plus A1, A2, B1, B2.
 * Selecting A1 must hide A2 only; B stays whatever B was; A1 + B2 must be reachable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssemblyDisorderTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- fixture -------------------------------------------------------------------------------------------------

    private class Row(val name: String, val symbol: String, val x: Double, val y: Double, val z: Double, val occ: Double, val assembly: String?, val group: String)

    /** Same rows (in file order) as the real CIF: O1, H1 = A1, H2 = B1, H3 = A2, H4 = B2, 12 A cubic cell. */
    private val rows = listOf(
        Row("O", "O", 6.0000, 6.0000, 6.0000, 1.0, ".", "."),
        Row("A1", "H", 6.9564, 6.0000, 6.0000, 0.6, "A", "1"),
        Row("B1", "H", 5.7600, 6.9252, 6.0000, 0.6, "B", "1"),
        Row("A2", "H", 6.0000, 6.0000, 6.9564, 0.4, "A", "2"),
        Row("B2", "H", 6.0000, 6.9252, 5.7600, 0.4, "B", "2"),
    )
    private val names = rows.map { it.name }

    private fun siteJson(r: Row, withAssembly: Boolean = true): JSONObject =
        TestData.site(r.symbol, r.x, r.y, r.z, r.occ, r.group).also {
            if (withAssembly && r.assembly != null) it.put("disorder_assembly", r.assembly)
        }

    private fun bondJson(l: Int, r: Int): JSONObject {
        val a = rows[l]; val b = rows[r]
        return JSONObject().put("left", l).put("right", r).put("role", "covalent")
            .put("vector_A", JSONArray(listOf(b.x - a.x, b.y - a.y, b.z - a.z)))
            .put("right_image_shift", JSONArray(listOf(0, 0, 0)))
    }

    private fun snapshotJson(withAssembly: Boolean = true, withCell: Boolean = true, revision: Int = 1): JSONObject =
        JSONObject().put("revision", revision)
            .put("sites", JSONArray(rows.map { siteJson(it, withAssembly) }))
            .put("bonds", JSONArray((1..4).map { bondJson(0, it) }))
            .also { if (withCell) it.put("cell", JSONArray("[[12,0,0],[0,12,0],[0,0,12]]")) }

    private fun fixture(withAssembly: Boolean = true): Structure =
        SnapshotParser.parse(snapshotJson(withAssembly, withCell = false).toString())

    private fun A(g: String?) = GroupSelection.ALL.with("A", g)
    private fun sel(a: String?, b: String?) = GroupSelection.ALL.with("A", a).with("B", b)

    // ---- what the renderer actually draws ----------------------------------------------------------------------------

    private fun nodeAt(scene: SceneModel, x: Float, y: Float, z: Float): Int {
        val hits = (0 until scene.atomCount).filter {
            Math.abs(scene.x[it] - x) < 1e-4f && Math.abs(scene.y[it] - y) < 1e-4f && Math.abs(scene.z[it] - z) < 1e-4f
        }
        assertEquals("exactly one scene node at the drawn position", 1, hits.size)
        return hits.single()
    }

    private fun drawnSpheres(scene: SceneModel, b: FrameBatcher): List<String> {
        val out = ArrayList<String>()
        for ((arr, n) in listOf(b.opaqueSpheres to b.opaqueSphereCount, b.translucentSpheres to b.translucentSphereCount)) {
            for (k in 0 until n) out.add(names[scene.nodeSite[nodeAt(scene, arr[k * 8], arr[k * 8 + 1], arr[k * 8 + 2])]])
        }
        return out.sorted()
    }

    /** Each drawn stick as "FROM-TO" site names ordered by name. */
    private fun drawnSticks(scene: SceneModel, b: FrameBatcher): List<String> {
        val out = ArrayList<String>()
        for ((arr, n) in listOf(b.opaqueCylinders to b.opaqueCylinderCount, b.translucentCylinders to b.translucentCylinderCount)) {
            for (k in 0 until n) {
                val o = k * 15
                val a = names[scene.nodeSite[nodeAt(scene, arr[o], arr[o + 1], arr[o + 2])]]
                val c = names[scene.nodeSite[nodeAt(scene, arr[o + 4], arr[o + 5], arr[o + 6])]]
                out.add(listOf(a, c).sorted().joinToString("-"))
            }
        }
        return out.sorted()
    }

    private fun drawn(s: Structure, selection: GroupSelection): Pair<List<String>, List<String>> {
        val scene = SceneModel(s)
        val b = FrameBatcher().also { it.rebuild(scene, selection) }
        return drawnSpheres(scene, b) to drawnSticks(scene, b)
    }

    // ---- the fixture and the parser ----------------------------------------------------------------------------

    @Test fun fixtureRowsMatchTheRealLocalCifWhenItIsAvailable() {
        val candidates = listOfNotNull(System.getenv("MATTERVIS_UPSTREAM"), "../../upstream")
            .map { File(it, "MolCrysKit/tests/data/cif/synthetic_two_assemblies.cif") }
        val cif = candidates.firstOrNull { it.isFile }
        assumeTrue("upstream fixture not checked out here", cif != null)
        val lines = cif!!.readLines().map { it.trim() }
        val header = lines.indexOf("_atom_site_label")
        val cols = lines.drop(header).takeWhile { it.startsWith("_") }
        val data = lines.drop(header + cols.size).takeWhile { it.isNotEmpty() }.map { it.split(Regex("\\s+")) }
        assertEquals(rows.size, data.size)
        fun col(name: String) = cols.indexOf(name)
        for ((i, d) in data.withIndex()) {
            val r = rows[i]
            assertEquals(r.symbol, d[col("_atom_site_type_symbol")])
            assertEquals(r.occ, d[col("_atom_site_occupancy")].toDouble(), 1e-9)
            assertEquals(r.assembly, d[col("_atom_site_disorder_assembly")])
            assertEquals(r.group, d[col("_atom_site_disorder_group")])
            assertEquals(r.x, d[col("_atom_site_fract_x")].toDouble() * 12.0, 1e-3)
            assertEquals(r.y, d[col("_atom_site_fract_y")].toDouble() * 12.0, 1e-3)
            assertEquals(r.z, d[col("_atom_site_fract_z")].toDouble() * 12.0, 1e-3)
        }
    }

    @Test fun parserKeepsTheAssemblyOnEverySiteAndListsGroupsPerAssembly() {
        val s = fixture()
        assertEquals(listOf(".", "A", "B", "A", "B"), s.sites.map { it.assembly })
        assertEquals(listOf(Assembly("A", listOf("1", "2")), Assembly("B", listOf("1", "2"))), s.assemblies)
        // The flat name list is not a selection key: "1" exists in both assemblies.
        assertEquals(listOf("1", "2"), s.groups)
    }

    @Test fun missingNullEmptyDotAndQuestionAssembliesAreOneExplicitUnscopedFamily() {
        for (value in listOf<Any?>(null, JSONObject.NULL, "", ".", "?", "  ")) {
            val sites = rows.map { r ->
                siteJson(r, withAssembly = false).also { if (value != null) it.put("disorder_assembly", value) }
            }
            val s = SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).toString())
            assertEquals("value=$value", List(5) { Assembly.UNSCOPED }, s.sites.map { it.assembly })
            // No invented chemistry: the four disordered sites are just groups 1 and 2 of ONE family.
            assertEquals(listOf(Assembly(Assembly.UNSCOPED, listOf("1", "2"))), s.assemblies)
        }
    }

    @Test fun olderSnapshotWithoutAssemblyKeepsTheOldNameOnlyBehaviourInOneFamily() {
        val s = fixture(withAssembly = false)
        val (spheres, sticks) = drawn(s, GroupSelection.unscoped("1"))
        // Without assembly metadata groups are one family: group 1 hides group 2, ordered O stays.
        assertEquals(listOf("A1", "B1", "O"), spheres)
        assertEquals(listOf("A1-O", "B1-O"), sticks)
        val (allSpheres, allSticks) = drawn(s, GroupSelection.ALL)
        assertEquals(names.sorted(), allSpheres)
        assertEquals(4, allSticks.size)
        // And it is a single compact control with no assembly title.
        assertNull(DisorderLabels.assemblyTitle(s.assemblies.single(), onlyAssembly = true))
    }

    @Test fun mixedNamedAndUnassignedSitesKeepSeparateFamilies() {
        // Group-bearing sites with no assembly sit in the unscoped family next to the named ones.
        val sites = listOf(
            TestData.site("C", 0.0, 0.0, 0.0),
            TestData.site("H", 1.0, 0.0, 0.0, 0.5, "1").put("disorder_assembly", "A"),
            TestData.site("H", 2.0, 0.0, 0.0, 0.5, "2").put("disorder_assembly", "A"),
            TestData.site("N", 3.0, 0.0, 0.0, 0.5, "1"),
            TestData.site("N", 4.0, 0.0, 0.0, 0.5, "2"),
        )
        val s = SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).toString())
        assertEquals(listOf("A", Assembly.UNSCOPED), s.assemblies.map { it.key })
        val pick = GroupSelection.ALL.with("A", "1")
        assertEquals(listOf(true, true, false, true, true), s.sites.map { pick.isVisible(it.assembly, it.group) })
        assertEquals("No assembly", DisorderLabels.assemblyTitle(s.assemblies[1], onlyAssembly = false))
        assertEquals("Assembly A", DisorderLabels.assemblyTitle(s.assemblies[0], onlyAssembly = false))
    }

    @Test fun negativeGroupIdsAreSelectableAndSortedNumerically() {
        val sites = listOf("-2", "3", "-1", "1", "10").mapIndexed { i, g ->
            TestData.site("C", i.toDouble(), 0.0, 0.0, 0.5, g).put("disorder_assembly", "A")
        } + TestData.site("O", 9.0, 0.0, 0.0, 1.0, "0")
        val s = SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).toString())
        assertEquals(listOf(Assembly("A", listOf("-2", "-1", "1", "3", "10"))), s.assemblies)
        val pick = GroupSelection.ALL.with("A", "-1")
        assertEquals(listOf(false, false, true, false, false, true), s.sites.map { pick.isVisible(it.assembly, it.group) })
        assertEquals("Group -1", DisorderLabels.groupLabel("-1"))
        assertEquals("Assembly A, group -1", DisorderLabels.groupDescription(s.assemblies.single(), "-1"))
    }

    @Test fun assembliesAreSortedNaturallyWithTheUnscopedFamilyLast() {
        val sites = listOf("B", ".", "A", "10", "2").mapIndexed { i, a ->
            TestData.site("C", i.toDouble(), 0.0, 0.0, 0.5, "1").put("disorder_assembly", a)
        }
        val s = SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).toString())
        assertEquals(listOf("2", "10", "A", "B", "."), s.assemblies.map { it.key })
    }

    // ---- independent selection in what is drawn -------------------------------------------------------------------

    @Test fun defaultShowsEveryAlternativeAndEveryBond() {
        val (spheres, sticks) = drawn(fixture(), GroupSelection.ALL)
        assertEquals(listOf("A1", "A2", "B1", "B2", "O"), spheres)
        assertEquals(listOf("A1-O", "A2-O", "B1-O", "B2-O"), sticks)
    }

    @Test fun selectingA1HidesOnlyA2AndKeepsOrderedAndBothBAlternatives() {
        val (spheres, sticks) = drawn(fixture(), A("1"))
        assertEquals(listOf("A1", "B1", "B2", "O"), spheres)
        assertEquals(listOf("A1-O", "B1-O", "B2-O"), sticks)
    }

    @Test fun thenSelectingB2GivesTheIndependentCombinationA1PlusB2() {
        val (spheres, sticks) = drawn(fixture(), sel("1", "2"))
        assertEquals(listOf("A1", "B2", "O"), spheres)
        assertEquals(listOf("A1-O", "B2-O"), sticks)
    }

    @Test fun everyA1A2B1B2CombinationIsExpressibleAndExact() {
        val s = fixture()
        val expected = mapOf(
            ("1" to "1") to listOf("A1", "B1", "O"),
            ("1" to "2") to listOf("A1", "B2", "O"),
            ("2" to "1") to listOf("A2", "B1", "O"),
            ("2" to "2") to listOf("A2", "B2", "O"),
        )
        for ((pair, want) in expected) {
            val (spheres, sticks) = drawn(s, sel(pair.first, pair.second))
            assertEquals("A${pair.first}+B${pair.second}", want, spheres)
            assertEquals(want.filter { it != "O" }.map { "$it-O" }.sorted(), sticks)
        }
    }

    @Test fun selectingBAloneLeavesBothAlternativesOfA() {
        val (spheres, _) = drawn(fixture(), GroupSelection.ALL.with("B", "2"))
        assertEquals(listOf("A1", "A2", "B2", "O"), spheres)
    }

    @Test fun eachAssemblyResetsIndependently() {
        val s = fixture()
        val both = sel("1", "2")
        val resetA = both.with("A", null)
        assertEquals(listOf("A1", "A2", "B2", "O"), drawn(s, resetA).first)
        assertEquals(GroupSelection.ALL.with("B", "2"), resetA)
        val resetB = both.with("B", null)
        assertEquals(listOf("A1", "B1", "B2", "O"), drawn(s, resetB).first)
        val resetBoth = resetA.with("B", null)
        assertTrue(resetBoth.isShowAll)
        assertEquals(drawn(s, GroupSelection.ALL), drawn(s, resetBoth))
    }

    @Test fun orderedSitesAreNeverHiddenByAnyChoice() {
        val s = fixture()
        for (a in listOf(null, "1", "2")) for (b in listOf(null, "1", "2")) {
            assertTrue("O stays for A=$a B=$b", "O" in drawn(s, sel(a, b)).first)
        }
        // Ordered group spellings in any assembly are always shown, even beside a different pick.
        val pick = GroupSelection.ALL.with("A", "1")
        for (g in listOf("0", ".", "")) assertTrue(pick.isVisible("A", g))
    }

    @Test fun occupancyStillSetsTheAlphaOfEveryVisibleSite() {
        val s = fixture()
        val scene = SceneModel(s)
        val b = FrameBatcher().also { it.rebuild(scene, sel("1", "2")) }
        assertEquals(1, b.opaqueSphereCount) // ordered O, occupancy 1
        assertEquals(2, b.translucentSphereCount)
        val alphaByName = HashMap<String, Float>()
        for (k in 0 until b.translucentSphereCount) {
            val o = k * 8
            alphaByName[names[scene.nodeSite[nodeAt(scene, b.translucentSpheres[o], b.translucentSpheres[o + 1], b.translucentSpheres[o + 2])]]] =
                b.translucentSpheres[o + 7]
        }
        assertEquals(SnapshotRules.calculateAlpha(0.6f) / 255f, alphaByName.getValue("A1"), 1e-6f) // A1 is 0.6
        assertEquals(SnapshotRules.calculateAlpha(0.4f) / 255f, alphaByName.getValue("B2"), 1e-6f) // B2 is 0.4
        // The selection never touches the data the alpha comes from.
        assertEquals(listOf(1f, 0.6f, 0.6f, 0.4f, 0.4f), s.sites.map { it.occupancy })
    }

    @Test fun projectorHonoursTheSameIndependentSelection() {
        val s = fixture()
        val p = SceneProjector().also { it.setStructure(s) }
        p.project(0.2f, 0.3f, 800f, 800f, sel("1", "2"))
        val atoms = (0 until p.drawCount).map { p.itemIndex(it) }.filterNot { p.isBond(it) }
        assertEquals(setOf("O", "A1", "B2"), atoms.map { names[it] }.toSet())
        val bonds = (0 until p.drawCount).map { p.itemIndex(it) }.filter { p.isBond(it) }
        assertEquals(2, bonds.size)
    }

    // ---- periodic images and bonds --------------------------------------------------------------------------------

    /** C ordered at x=0.5; two alternatives of assembly A bonded across the +x/-x cell boundary (images). */
    private fun periodic(): Structure {
        val sites = listOf(
            TestData.site("C", 0.5, 5.0, 5.0),
            TestData.site("H", 9.5, 5.0, 5.0, 0.6, "1").put("disorder_assembly", "A"),
            TestData.site("H", 9.4, 5.2, 5.0, 0.4, "2").put("disorder_assembly", "A"),
            TestData.site("N", 5.0, 9.5, 5.0, 0.5, "1").put("disorder_assembly", "B"),
            TestData.site("N", 5.0, 9.4, 5.0, 0.5, "2").put("disorder_assembly", "B"),
        )
        fun bond(l: Int, r: Int, v: List<Double>, shift: List<Int>) =
            JSONObject().put("left", l).put("right", r).put("role", "covalent")
                .put("vector_A", JSONArray(v)).put("right_image_shift", JSONArray(shift))
        val bonds = listOf(
            bond(0, 1, listOf(-1.0, 0.0, 0.0), listOf(-1, 0, 0)),
            bond(0, 2, listOf(-1.1, 0.2, 0.0), listOf(-1, 0, 0)),
            bond(3, 4, listOf(0.0, -0.1, 0.0), listOf(0, 0, 0)),
        )
        val cell = JSONArray("[[10,0,0],[0,10,0],[0,0,10]]")
        return SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray(bonds)).put("cell", cell).toString())
    }

    @Test fun periodicImageNodesInheritAssemblyAndGroupAndBondsNeedBothEndsVisible() {
        val s = periodic()
        for (mode in DisplayMode.values()) {
            val scene = SceneModel(s, mode)
            assertTrue("image endpoints exist", scene.atomCount > s.sites.size || mode == DisplayMode.AS_LOADED)
            for (i in 0 until scene.atomCount) {
                val site = s.sites[scene.nodeSite[i]]
                assertEquals(site.assembly, scene.assemblies[i])
                assertEquals(site.group, scene.groups[i])
            }
            for (selection in listOf(GroupSelection.ALL, A("1"), A("2"), sel("1", "2"), sel("2", "1"), GroupSelection.ALL.with("B", "1"))) {
                val shown = BooleanArray(scene.atomCount) { selection.isVisible(scene.assemblies[it], scene.groups[it]) }
                val b = FrameBatcher().also { it.rebuild(scene, selection) }
                val spheres = b.opaqueSphereCount + b.translucentSphereCount
                val sticks = b.opaqueCylinderCount + b.translucentCylinderCount
                assertEquals("$mode $selection spheres", shown.count { it }, spheres)
                assertEquals(
                    "$mode $selection sticks", (0 until scene.bondCount).count { shown[scene.bondA[it]] && shown[scene.bondB[it]] }, sticks,
                )
            }
            // Choosing A1 removes every copy/image of A2 and the bond that reaches it, but not C or A1's bond.
            val a1 = FrameBatcher().also { it.rebuild(scene, A("1")) }
            val hiddenA2 = (0 until scene.atomCount).count { scene.assemblies[it] == "A" && scene.groups[it] == "2" }
            assertTrue(hiddenA2 >= 1)
            val all = FrameBatcher().also { it.rebuild(scene, GroupSelection.ALL) }
            assertEquals(hiddenA2, (all.opaqueSphereCount + all.translucentSphereCount) - (a1.opaqueSphereCount + a1.translucentSphereCount))
            assertTrue(a1.opaqueCylinderCount + a1.translucentCylinderCount < all.opaqueCylinderCount + all.translucentCylinderCount)
        }
    }

    @Test fun selectingDoesNotChangeTheStructureItsBondsOrItsPeriodicMetadata() {
        val s = periodic()
        val before = s.sites.map { it.copy() } to s.bonds.map { it.copy() }
        val scene = SceneModel(s, DisplayMode.UNIT_CELL)
        FrameBatcher().rebuild(scene, sel("2", "1"))
        assertEquals(before, s.sites to s.bonds)
        assertTrue(s.bonds.any { it.rightImageShift == listOf(-1, 0, 0) })
        assertEquals(1, s.revision)
    }

    // ---- Analysis facts ------------------------------------------------------------------------------------------

    @Test fun analysisCountsGroupsPerAssemblyAndOrderedSitesSeparately() {
        val f = AnalysisFacts.of(fixture(), "two.cif")
        assertEquals(listOf("A", "B"), f.assemblies.map { it.key })
        assertEquals(listOf(listOf("1" to 1, "2" to 1), listOf("1" to 1, "2" to 1)), f.assemblies.map { a -> a.groups.map { it.name to it.sites } })
        assertEquals(listOf(2, 2), f.assemblies.map { it.sites })
        assertEquals(1, f.orderedSiteCount)
        assertEquals(5, f.siteCount)
        assertEquals(5, f.visibleSiteCount)
        assertEquals(listOf("A", "A", "B", "B"), f.groups.map { it.assembly })
        assertTrue(f.assemblies.all { it.selectedGroup == null } && f.groups.all { it.shown })
        val text = AnalysisText.sections(f).first { it.title == "Disorder" }.lines
        assertEquals(
            listOf(
                "Assembly A · Group 1: 1 site", "Assembly A · Group 2: 1 site",
                "Assembly B · Group 1: 1 site", "Assembly B · Group 2: 1 site",
                "Ordered sites (always shown): 1",
            ),
            text,
        )
    }

    @Test fun analysisReflectsTheIndependentSelectionWithoutChangingCounts() {
        val s = fixture()
        val all = AnalysisFacts.of(s, "two.cif")
        val f = AnalysisFacts.of(s, "two.cif", selection = sel("1", "2"))
        assertEquals("A1", "1", f.assemblies[0].selectedGroup)
        assertEquals("B2", "2", f.assemblies[1].selectedGroup)
        assertEquals(listOf(true, false, false, true), f.groups.map { it.shown })
        assertEquals(3, f.visibleSiteCount) // O + A1 + B2
        assertEquals(all.siteCount, f.siteCount)
        assertEquals(all.bondCount, f.bondCount)
        assertEquals(all.groups.map { it.sites }, f.groups.map { it.sites })
        val lines = AnalysisText.sections(f).first { it.title == "Disorder" }.lines
        assertTrue(lines.contains("Display: Assembly A shows group 1 only"))
        assertTrue(lines.contains("Display: Assembly B shows group 2 only"))
        assertTrue(lines.contains("Display: 3 of 5 sites shown"))
    }

    @Test fun analysisOfAnOlderSnapshotIsOneUnscopedFamilyWithTheClassicLines() {
        val f = AnalysisFacts.of(fixture(withAssembly = false), "old.cif")
        assertEquals(listOf(Assembly.UNSCOPED), f.assemblies.map { it.key })
        assertEquals(listOf("1" to 2, "2" to 2), f.groups.map { it.name to it.sites })
        assertEquals(listOf("Group 1: 2 sites", "Group 2: 2 sites"), AnalysisText.sections(f).first { it.title == "Disorder" }.lines)
    }

    // ---- session: local only ------------------------------------------------------------------------------------------

    private class Fixture(tempDir: File, test: TestScope) {
        val backend = GatedBackend()
        val controller = SessionController(
            scope = CoroutineScope(StandardTestDispatcher(test.testScheduler) + SupervisorJob()),
            io = StandardTestDispatcher(test.testScheduler),
            tempDir = tempDir,
            backend = backend,
        )
        val state get() = controller.state.value
    }

    private fun TestScope.loaded(json: String = snapshotJson().toString()): Fixture {
        val f = Fixture(File(tmp.root, "cif"), this)
        f.controller.load("two.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete(json)
        advanceUntilIdle()
        return f
    }

    @Test fun sessionSelectionIsIndependentPerAssemblyAndDefaultsToShowAll() = runTest {
        val f = loaded()
        assertTrue(f.state.canSelect)
        assertTrue(f.state.selection.isShowAll)
        f.controller.select("A", "1")
        assertEquals("1", f.state.selection.groupOf("A"))
        assertNull(f.state.selection.groupOf("B"))
        f.controller.select("B", "2")
        assertEquals(sel("1", "2"), f.state.selection)
        f.controller.select("A", null)
        assertEquals(GroupSelection.ALL.with("B", "2"), f.state.selection)
        f.controller.select("A", "2")
        f.controller.showAllGroups()
        assertTrue(f.state.selection.isShowAll)
    }

    @Test fun unknownAssembliesAndGroupsAreIgnoredAndNamesDoNotLeakAcrossAssemblies() = runTest {
        val f = loaded()
        f.controller.select("C", "1")
        f.controller.select("A", "99")
        f.controller.select(".", "1") // no unscoped family in this structure
        assertTrue(f.state.selection.isShowAll)
    }

    @Test fun selectionLayerSwitchesAndRotationNeverCallPythonOrChangeTheSnapshot() = runTest {
        val f = loaded()
        val before = f.state
        for (layer in Layer.values()) f.controller.selectLayer(layer)
        f.controller.select("A", "1"); f.controller.select("B", "2"); f.controller.select("A", null)
        f.controller.showAllGroups(); f.controller.select("B", "1")
        f.controller.setDisplayMode(DisplayMode.AS_LOADED); f.controller.setDisplayMode(DisplayMode.UNIT_CELL)
        advanceUntilIdle()
        assertEquals("no analysis rerun", 1, f.backend.analyzeCalls.size)
        assertEquals("no operate call", 0, f.backend.commitCalls.size)
        assertSame(before.structure, f.state.structure)
        assertSame(before.loaded, f.state.loaded)
        assertEquals(before.structure!!.revision, f.state.structure!!.revision)
        assertEquals(before.committed, f.state.committed)
        assertEquals(before.exportCif, f.state.exportCif)
        assertFalse(f.state.canExport)
    }

    @Test fun anOrderedOnlyStructureOffersNoSelection() = runTest {
        val f = loaded(TestData.orderedSnapshot().toString())
        assertFalse(f.state.canSelect)
        f.controller.select(Assembly.UNSCOPED, "1")
        assertTrue(f.state.selection.isShowAll)
    }

    @Test fun selectionSurvivesACommitOnlyWhereTheChosenGroupStillExists() = runTest {
        val f = loaded()
        f.controller.select("A", "1"); f.controller.select("B", "2")
        f.controller.commit(); advanceUntilIdle()
        // The committed snapshot keeps assembly A (groups 1, 2) but only group 1 of B.
        val committed = JSONObject(snapshotJson(revision = 2).toString()).also { j ->
            val keep = JSONArray()
            for (i in 0 until j.getJSONArray("sites").length()) {
                val s = j.getJSONArray("sites").getJSONObject(i)
                if (!(s.optString("disorder_assembly") == "B" && s.optString("disorder_group") == "2")) keep.put(s)
            }
            j.put("sites", keep).put("bonds", JSONArray())
        }
        f.backend.commitCalls.single().result.complete(TestData.commitJson(committed)); advanceUntilIdle()
        assertTrue(f.state.committed)
        assertEquals(GroupSelection.ALL.with("A", "1"), f.state.selection)
        assertNotNull(f.state.exportCif)
    }

    // ---- UI contract ---------------------------------------------------------------------------------------------------

    @Test fun displayLayerHostsTheChipsInsideTheCollapsedStructureAppearanceSubsection() {
        val layout = File("src/main/res/layout/view_controls.xml").readText()
        val toggle = layout.indexOf("android:id=\"@+id/appearanceToggle\"")
        val body = layout.indexOf("android:id=\"@+id/appearanceBody\"")
        val container = layout.indexOf("android:id=\"@+id/groupContainer\"")
        val operate = layout.indexOf("android:id=\"@+id/operatePanel\"")
        assertTrue(toggle in 0 until body && body < container && container < operate)
        assertTrue(layout.substring(body, container).contains("android:visibility=\"gone\""))
        assertFalse(Layer.values().any { it.name.contains("DISORDER", ignoreCase = true) || it.name.contains("ASSEMBLY", ignoreCase = true) })
    }

    @Test fun displayAndAnalysisCodeStillCannotReachPython() {
        for (name in listOf("DisorderSelection.kt", "SceneModel.kt", "AnalysisFacts.kt", "AnalysisText.kt", "AtomView.kt", "SceneProjector.kt")) {
            val src = File("src/main/java/dev/mattervis/android/$name").readText()
            for (forbidden in listOf("CifBackend", "commitMajor", "PythonCifBackend", "chaquopy", "bridge")) {
                assertFalse("$name must not mention $forbidden", src.contains(forbidden))
            }
        }
    }
}
