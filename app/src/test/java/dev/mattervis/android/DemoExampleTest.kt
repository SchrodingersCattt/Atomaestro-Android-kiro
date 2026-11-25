package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import kotlin.math.sqrt

/**
 * The bundled "Try example" structure: the asset itself, the empty-state entry, and the controller path it uses.
 * Unit tests run with the module directory (`app/`) as working directory.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DemoExampleTest {
    @get:Rule val tmp = TemporaryFolder()

    private val assetFile = File("src/main/assets/${DemoExample.ASSET_PATH}")
    private fun assetBytes() = assetFile.readBytes()
    private fun assetText() = String(assetBytes(), Charsets.UTF_8)
    private fun res(path: String) = File("src/main/res/$path").readText()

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

    private fun TestScope.fixture() = Fixture(File(tmp.root, "cif"), this)

    private val realAsset: (String) -> InputStream? = { path ->
        // Same lookup key as assets.open(path); the asset directory stands in for AssetManager.
        File("src/main/assets/$path").inputStream()
    }

    private class AtomRow(
        val label: String, val symbol: String, val frac: DoubleArray,
        val occupancy: Double, val assembly: String, val group: String,
    )

    /** Reads the `_atom_site_*` loop of the asset (the tags are fixed, one atom per line). */
    private fun atoms(): List<AtomRow> {
        val lines = assetText().lines()
        val tags = listOf(
            "_atom_site_label", "_atom_site_type_symbol", "_atom_site_fract_x", "_atom_site_fract_y",
            "_atom_site_fract_z", "_atom_site_occupancy", "_atom_site_disorder_assembly", "_atom_site_disorder_group",
        )
        val start = lines.indexOf(tags.first())
        assertTrue("atom loop present", start > 0)
        assertEquals("columns in the expected order", tags, lines.subList(start, start + tags.size))
        return lines.drop(start + tags.size).takeWhile { it.isNotBlank() }.map { line ->
            val c = line.trim().split(Regex("\\s+"))
            assertEquals(line, tags.size, c.size)
            AtomRow(c[0], c[1], doubleArrayOf(c[2].toDouble(), c[3].toDouble(), c[4].toDouble()), c[5].toDouble(), c[6], c[7])
        }
    }

    private fun cell(): DoubleArray = listOf("a", "b", "c").map { axis ->
        Regex("(?m)^_cell_length_$axis\\s+(\\S+)\\s*$").find(assetText())!!.groupValues[1].toDouble()
    }.toDoubleArray()

    /** Cartesian position in Angstrom (the cell is orthogonal, checked separately). */
    private fun cart(a: AtomRow): DoubleArray = DoubleArray(3) { a.frac[it] * cell()[it] }

    private fun dist(a: AtomRow, b: AtomRow): Double {
        val p = cart(a); val q = cart(b)
        return sqrt((0..2).sumOf { (p[it] - q[it]) * (p[it] - q[it]) })
    }

    private fun byLabel(label: String) = atoms().single { it.label == label }

    // ---- the asset --------------------------------------------------------------------------------------------------

    @Test fun assetIsPlainAsciiTextWithoutBomOrCarriageReturns() {
        val bytes = assetBytes()
        assertTrue("not empty", bytes.isNotEmpty())
        assertTrue("small", bytes.size < 4096)
        assertTrue("ASCII only", bytes.all { it.toInt() in 0..127 })
        val text = assetText()
        assertFalse("no BOM", text.startsWith("\uFEFF"))
        assertFalse("LF line endings (.gitattributes keeps them)", text.contains('\r'))
        assertTrue(text.startsWith("data_synthetic_split_chlorine\n"))
        assertEquals("exactly one data block", 1, Regex("(?m)^data_").findAll(text).count())
    }

    @Test fun assetKeepsTheTagsTheValidatorAndMolCrysKitNeed() {
        val lines = assetText().lines()
        for (line in listOf(
            "_cell_length_a 11.000", "_cell_length_b 9.000", "_cell_length_c 8.000",
            "_cell_angle_alpha 90", "_cell_angle_beta 90", "_cell_angle_gamma 90",
            "_cell_formula_units_Z 1", "_space_group_IT_number 1", "_space_group_name_H-M_alt 'P 1'",
            "_space_group_symop_operation_xyz", "1 x,y,z",
        )) assertTrue(line, lines.contains(line))
        // Fractional coordinates only, no Cartesian-only input (the app rejects that).
        assertFalse(assetText().contains("_atom_site_Cartn"))
        val rows = atoms()
        assertEquals(18, rows.size)
        assertEquals("unique labels", rows.size, rows.map { it.label }.toSet().size)
        for (r in rows) {
            assertTrue(r.label, r.frac.all { it in 0.0..0.999999 })
            assertTrue(r.label, r.occupancy > 0.0 && r.occupancy <= 1.0)
        }
    }

    @Test fun assetIsAnOriginalSyntheticOrganicWithoutWaterOrDatabaseContent() {
        val text = assetText()
        assertTrue(text.contains("ORIGINAL SYNTHETIC DEMONSTRATION STRUCTURE"))
        assertTrue(text.contains("NOT experimental data"))
        assertTrue(text.contains("_chemical_name_common 'synthetic chloromethyl-ring demonstration (not a real compound)'"))
        // No publication, deposition, refinement or database tags (no CCDC / CSD / COD content).
        for (prefix in listOf(
            "_database_code", "_cod_", "_journal", "_publ_", "_citation", "_audit_", "_diffrn", "_refine", "_reflns",
            "_exptl", "_symmetry_cell_setting", "_chemical_name_systematic", "_chemical_compound_source",
        )) assertFalse(prefix, Regex("(?m)^$prefix").containsMatchIn(text))
        // No water and no oxygen at all: only carbon scaffold, hydrogens and the split chlorine.
        assertEquals(setOf("C", "H", "Cl"), atoms().map { it.symbol }.toSet())
        assertFalse(text.contains("H2O", ignoreCase = true))
        assertFalse(text.contains("water", ignoreCase = true))
        assertFalse(text.contains("'H2 O'"))
        assertTrue(text.contains("_chemical_formula_sum 'C7 H7 Cl'"))
    }

    @Test fun assetHasAnAnchoredRingAndOneSideChainWithTwoAlternateChlorineConformations() {
        val rows = atoms()
        assertEquals(7, rows.count { it.symbol == "C" })
        assertEquals(9, rows.count { it.symbol == "H" })
        assertEquals(2, rows.count { it.symbol == "Cl" })
        val ordered = rows.filter { it.assembly == "." }
        assertEquals("ring, CH2 carbon and ring hydrogens are ordered", 12, ordered.size)
        assertTrue(ordered.all { it.group == "." && it.occupancy == 1.0 })

        val disordered = rows.filter { it.assembly != "." }
        assertEquals(6, disordered.size)
        assertTrue("one assembly", disordered.all { it.assembly == "A" })
        val one = disordered.filter { it.group == "1" }
        val two = disordered.filter { it.group == "2" }
        assertEquals(3, one.size); assertEquals(3, two.size)
        for (g in listOf(one, two)) {
            assertEquals("one Cl and two H per group", listOf("Cl", "H", "H"), g.map { it.symbol }.sorted())
        }
        assertTrue(one.all { it.occupancy == 0.65 })
        assertTrue(two.all { it.occupancy == 0.35 })
        assertEquals("alternatives complete each other", 1.0, one.first().occupancy + two.first().occupancy, 1e-9)
        // Heavy atoms are distinct positions on opposite sides of the ring plane (z = 0.5), > 3 A apart.
        val cl1 = one.single { it.symbol == "Cl" }; val cl2 = two.single { it.symbol == "Cl" }
        assertTrue(cl1.frac[2] > 0.5 && cl2.frac[2] < 0.5)
        assertTrue(dist(cl1, cl2) > 3.0)
    }

    @Test fun assetGeometryIsASensibleHexagonalRingWithOneChloromethylSideChain() {
        assertEquals("cell is orthogonal", listOf("90", "90", "90"), listOf("alpha", "beta", "gamma").map { a ->
            Regex("(?m)^_cell_angle_$a\\s+(\\S+)\\s*$").find(assetText())!!.groupValues[1]
        })
        val ringOrder = listOf("C1", "C2", "C3", "C4", "C5", "C6", "C1")
        for ((a, b) in ringOrder.zipWithNext()) assertEquals("$a-$b", 1.39, dist(byLabel(a), byLabel(b)), 0.02)
        assertEquals("ring-CH2 bond", 1.51, dist(byLabel("C1"), byLabel("C7")), 0.02)
        for (n in 2..6) assertEquals("C$n-H$n", 1.08, dist(byLabel("C$n"), byLabel("H$n")), 0.02)
        for (h in listOf("A", "B", "C", "D")) assertEquals("C7-H7$h", 1.09, dist(byLabel("C7"), byLabel("H7$h")), 0.02)
        for (cl in listOf("Cl1A", "Cl1B")) assertEquals("C7-$cl", 1.78, dist(byLabel("C7"), byLabel(cl)), 0.02)
        // The ring is flat: every ring carbon lies in the z = 0.5 plane.
        for (n in 1..6) assertEquals(0.5, byLabel("C$n").frac[2], 1e-9)
        // The two conformations are mirror images through the ring plane.
        assertTrue(byLabel("Cl1A").frac[2] > 0.5 && byLabel("Cl1B").frac[2] < 0.5)
        assertTrue(byLabel("H7A").frac[2] < 0.5 && byLabel("H7C").frac[2] > 0.5)

        // No two atoms closer than a bond could be, and each hydrogen is bonded to exactly one carbon.
        val rows = atoms()
        for (i in rows.indices) for (j in i + 1 until rows.size) assertTrue("${rows[i].label} ${rows[j].label}", dist(rows[i], rows[j]) > 0.95)
        for (h in rows.filter { it.symbol == "H" }) {
            assertEquals(h.label, 1, rows.count { it.symbol == "C" && dist(it, h) < 1.25 })
            assertEquals(h.label, 0, rows.count { it.symbol == "H" && it !== h && dist(it, h) < 0.8 })
        }

        // One molecule alone in the cell: it is farther than 4 A from its own periodic images on every axis.
        val cell = cell()
        for (axis in 0..2) {
            val coords = rows.map { cart(it)[axis] }
            assertTrue("axis $axis", coords.max() - coords.min() < cell[axis] - 4.0)
            assertTrue(coords.min() > 0.0 && coords.max() < cell[axis])
        }
    }

    @Test fun retiredWaterExampleDoesNotShipItsContent() {
        // The old asset path may only exist as an empty leftover until the file is removed from version control.
        val retired = File("src/main/assets/${DemoExample.RETIRED_ASSET_PATH}")
        assertTrue("retired example has no content", !retired.exists() || retired.length() == 0L)
        assertNotEquals(DemoExample.RETIRED_ASSET_PATH, DemoExample.ASSET_PATH)
        assertEquals("demo/${DemoExample.DISPLAY_NAME}", DemoExample.ASSET_PATH)
    }

    private fun assertNotEquals(a: Any?, b: Any?) = assertFalse(a == b)

    // ---- loading through the existing controller path -------------------------------------------------------------

    @Test fun exampleLoadsThroughTheNormalControllerPathAndHandsPythonTheExactBytes() = runTest {
        val f = fixture()
        assertTrue(DemoExample.isOffered(f.state))
        DemoExample.load(f.controller, realAsset)
        assertTrue("shown as loading, like any pick", f.state.busy)
        advanceUntilIdle()
        val call = f.backend.analyzeCalls.single()
        assertArrayEquals("analysis reads the asset bytes unchanged", assetBytes(), File(call.path).readBytes())
        call.result.complete(TestData.disorderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, f.state.phase)
        assertEquals(DemoExample.DISPLAY_NAME, f.state.sourceName)
        assertNotNull(f.state.structure)
        assertFalse(f.state.message!!.isError)
        assertEquals("loading never generates or commits", 0, f.backend.generateCalls.size + f.backend.commitCalls.size)
        assertEquals("layer stays Display", Layer.DISPLAY, f.state.layer)
    }

    @Test fun exampleIsNotOfferedAndDoesNothingWhileLoading() = runTest {
        val f = fixture()
        DemoExample.load(f.controller, realAsset)
        assertFalse(DemoExample.isOffered(f.state))
        DemoExample.load(f.controller, realAsset) // a second tap is ignored
        advanceUntilIdle()
        assertEquals(1, f.backend.analyzeCalls.size)
    }

    @Test fun missingOrUnreadableAssetUsesTheExistingErrorPathAndCanBeRetried() = runTest {
        val f = fixture()
        DemoExample.load(f.controller) { throw FileNotFoundException(it) }
        advanceUntilIdle()
        assertNull(f.state.structure)
        assertEquals(SessionController.Phase.IDLE, f.state.phase)
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains(DemoExample.DISPLAY_NAME))
        assertEquals("Python never saw a file", 0, f.backend.analyzeCalls.size)
        assertTrue("offered again", DemoExample.isOffered(f.state))

        DemoExample.load(f.controller) { null } // an asset stream that is absent
        advanceUntilIdle()
        assertNull(f.state.structure)
        assertTrue(f.state.message!!.isError)
        assertEquals(0, f.backend.analyzeCalls.size)
    }

    @Test fun existingSessionIsNeverOverwrittenByTheExample() = runTest {
        val f = fixture()
        f.controller.load("mine.cif") { TestData.SIMPLE_CIF.byteInputStream() }
        advanceUntilIdle()
        f.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString())
        advanceUntilIdle()
        val before = f.state
        assertFalse(DemoExample.isOffered(before))
        DemoExample.load(f.controller, realAsset)
        advanceUntilIdle()
        assertEquals(before, f.state)
        assertEquals(1, f.backend.analyzeCalls.size)
    }

    @Test fun aFailingExampleLoadWouldStillKeepAnOpenSession() = runTest {
        // The button is hidden once a structure is open; this checks the controller guarantee it relies on.
        val f = fixture()
        f.controller.load("mine.cif") { TestData.SIMPLE_CIF.byteInputStream() }
        advanceUntilIdle()
        f.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString())
        advanceUntilIdle()
        val before = f.state.structure
        f.controller.load(DemoExample.DISPLAY_NAME) { throw FileNotFoundException(DemoExample.ASSET_PATH) }
        advanceUntilIdle()
        assertEquals(before, f.state.structure)
        assertEquals("mine.cif", f.state.sourceName)
        assertTrue(f.state.message!!.isError)
        assertEquals(1, f.backend.analyzeCalls.size)
    }

    @Test fun exampleIsNotOfferedWhileAKeptRecordWaitsToBeRecovered() {
        val waiting = SessionController.State(canRetryRestore = true)
        assertFalse(DemoExample.isOffered(waiting))
        assertTrue(DemoExample.isOffered(SessionController.State()))
        assertFalse(DemoExample.isOffered(SessionController.State(candidateName = "x.cif")))
    }

    // ---- empty-state entry and layout contract ----------------------------------------------------------------------

    @Test fun tryExampleLivesInTheEmptyStateOnlyAndAddsNoNavigationLayer() {
        val viewport = res("layout/view_viewport.xml")
        val empty = viewport.substring(viewport.indexOf("@+id/emptyState"), viewport.indexOf("@+id/loadingState"))
        assertTrue(empty.contains("@+id/emptyOpenButton"))
        assertTrue(empty.contains("@+id/tryExampleButton"))
        assertTrue("under the open action", empty.indexOf("@+id/emptyOpenButton") < empty.indexOf("@+id/tryExampleButton"))
        assertTrue("accessible", empty.substringAfter("@+id/tryExampleButton").substringBefore("/>").contains("android:contentDescription=\"@string/try_example_description\""))
        assertFalse("not in the structure view", viewport.substring(0, viewport.indexOf("@+id/emptyState")).contains("tryExample"))

        // Still exactly Display / Operate / Analysis, and the example adds nothing to them.
        val nav = res("layout/view_nav.xml")
        assertEquals(3, Regex("<com.google.android.material.button.MaterialButton").findAll(nav).count())
        assertFalse(nav.contains("xample"))
        assertFalse(nav.contains("isorder"))
        assertEquals(listOf("DISPLAY", "OPERATE", "ANALYSIS"), Layer.values().map { it.name })
        assertFalse(res("layout/view_controls.xml").contains("tryExample"))

        // One viewport file serves portrait and landscape.
        for (file in listOf("layout/activity_main.xml", "layout-land/activity_main.xml")) {
            assertTrue(file, res(file).contains("@layout/view_viewport"))
        }
        assertFalse(File("src/main/res/layout-land/view_viewport.xml").exists())
    }

    @Test fun emptyStateScrollsSoBothButtonsStayReachableInShortLandscapeViewports() {
        val viewport = res("layout/view_viewport.xml")
        val root = viewport.substring(viewport.lastIndexOf('<', viewport.indexOf("@+id/emptyState")), viewport.indexOf("@+id/emptyState"))
        assertTrue(root.startsWith("<ScrollView"))
    }

    @Test fun exampleIsLabelledSyntheticAndWiredToTheControllerThroughAssets() {
        val strings = res("values/strings.xml")
        assertTrue(strings.contains("<string name=\"try_example\">Try example</string>"))
        assertTrue(Regex("<string name=\"example_note\">[^<]*[Ss]ynthetic[^<]*not experimental data[^<]*</string>").containsMatchIn(strings))
        assertTrue(res("layout/view_viewport.xml").contains("@string/example_note"))
        val activity = File("src/main/java/dev/mattervis/android/MainActivity.kt").readText()
        assertTrue(activity.contains("DemoExample.load(controller) { assets.open(it) }"))
        assertTrue("shown only through the state", activity.contains("DemoExample.isOffered(s)"))
        assertEquals("only the click handler loads it", 1, Regex("DemoExample\\.load\\(").findAll(activity).count())
        assertTrue(activity.contains("tryExampleButton.setOnClickListener { DemoExample.load("))
    }
}
