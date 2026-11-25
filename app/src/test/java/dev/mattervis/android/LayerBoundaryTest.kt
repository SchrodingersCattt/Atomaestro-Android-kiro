package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * The Display / Operate / Analysis boundaries on the real [SessionController] with a counting backend:
 * navigation and Display controls are local, Operate alone reaches the commit bridge, Analysis is read-only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LayerBoundaryTest {
    @get:Rule val tmp = TemporaryFolder()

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

    private val cif = { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }

    private fun withCell(json: org.json.JSONObject) =
        json.put("cell", JSONArray("[[10,0,0],[0,10,0],[0,0,10]]"))

    private fun Fixture.loaded(scope: TestScope): Fixture {
        controller.load("a.cif", cif)
        scope.advanceUntilIdle()
        backend.analyzeCalls.last().result.complete(withCell(TestData.disorderedSnapshot()).toString())
        scope.advanceUntilIdle()
        return this
    }

    private fun Fixture.committed(scope: TestScope): Fixture {
        loaded(scope)
        controller.commit(); scope.advanceUntilIdle()
        backend.commitCalls.last().result.complete(TestData.commitJson(withCell(TestData.disorderedSnapshot(2)))); scope.advanceUntilIdle()
        return this
    }

    // ---- navigation -------------------------------------------------------------------------------------------

    @Test fun displayIsTheInitialLayerAndTheThreeLayersAreExactlyDisplayOperateAnalysis() = runTest {
        val f = fixture()
        assertEquals(Layer.DISPLAY, f.state.layer)
        assertEquals(listOf("DISPLAY", "OPERATE", "ANALYSIS"), Layer.values().map { it.name })
        // The navigation labels are the exact words required by the product.
        val strings = File("src/main/res/values/strings.xml").readText()
        for ((name, label) in listOf("layer_display" to "Display", "layer_operate" to "Operate", "layer_analysis" to "Analysis")) {
            assertTrue(name, strings.contains("<string name=\"$name\">$label</string>"))
        }
    }

    @Test fun selectedLayerSurvivesLoadsFailuresAndCommits() = runTest {
        val f = fixture()
        f.controller.selectLayer(Layer.ANALYSIS)
        f.loaded(this)
        assertEquals(Layer.ANALYSIS, f.state.layer)
        f.controller.selectLayer(Layer.OPERATE)
        f.controller.commit(); advanceUntilIdle()
        f.backend.commitCalls.single().result.complete(TestData.commitJson()); advanceUntilIdle()
        assertEquals(Layer.OPERATE, f.state.layer)
        // A failed open keeps the layer, and (transactional replacement) the previous session too.
        f.controller.load("broken.cif", { ByteArrayInputStream(ByteArray(0)) }); advanceUntilIdle()
        assertNotNull(f.state.structure)
        assertTrue(f.state.canExport)
        assertEquals(Layer.OPERATE, f.state.layer)
        // A first-time failure (nothing to keep) shows the clean empty state on the selected layer.
        val g = fixture()
        g.controller.selectLayer(Layer.OPERATE)
        g.controller.load("broken.cif", { ByteArrayInputStream(ByteArray(0)) }); advanceUntilIdle()
        assertNull(g.state.structure)
        assertEquals(Layer.OPERATE, g.state.layer)
    }

    @Test fun layerSwitchesAndDisplayControlsNeverCallAnalysisOrOperateAndNeverChangeTheSnapshot() = runTest {
        val f = fixture().loaded(this)
        val before = f.state
        assertEquals(1, f.backend.analyzeCalls.size)

        for (layer in Layer.values()) f.controller.selectLayer(layer)
        f.controller.setDisplayMode(DisplayMode.AS_LOADED)
        f.controller.setDisplayMode(DisplayMode.UNIT_CELL)
        f.controller.select(".", "1")
        f.controller.select(".", "2")
        f.controller.showAllGroups()
        f.controller.setShowAxes(false)
        f.controller.setShowAxes(true)
        advanceUntilIdle()

        assertEquals("no analysis rerun", 1, f.backend.analyzeCalls.size)
        assertEquals("no operate call", 0, f.backend.commitCalls.size)
        val after = f.state
        assertSame(before.structure, after.structure)
        assertSame(before.loaded, after.loaded)
        assertEquals(before.committed, after.committed)
        assertEquals(before.exportCif, after.exportCif)
        assertEquals(before.phase, after.phase)
        assertEquals(before.structure!!.revision, after.structure!!.revision)
    }

    @Test fun displayControlsDoNotDisturbACommittedResultOrItsExport() = runTest {
        val f = fixture().committed(this)
        val before = f.state
        f.controller.selectLayer(Layer.ANALYSIS)
        f.controller.setDisplayMode(DisplayMode.AS_LOADED)
        f.controller.select(".", "1")
        f.controller.selectLayer(Layer.DISPLAY)
        advanceUntilIdle()
        assertEquals(1, f.backend.analyzeCalls.size)
        assertEquals(1, f.backend.commitCalls.size)
        assertSame(before.structure, f.state.structure)
        assertSame(before.exportCif, f.state.exportCif)
        assertTrue(f.state.canExport)
        assertEquals(2, f.state.structure!!.revision)
    }

    @Test fun groupIsolationIsANestedDisplayControlOnlyPresentWhenGroupsExist() = runTest {
        val f = fixture()
        f.controller.load("ordered.cif", cif); advanceUntilIdle()
        f.backend.analyzeCalls.single().result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        assertFalse(f.state.canSelect)
        f.controller.select(".", "1") // ignored: there is no such group
        assertEquals(GroupSelection.ALL, f.state.selection)

        val g = fixture().loaded(this)
        assertTrue(g.state.canSelect)
        // The Display layer is a nested control: there is no top-level Disorder layer.
        assertFalse(Layer.values().any { it.name.contains("DISORDER", ignoreCase = true) })
    }

    // ---- operate ----------------------------------------------------------------------------------------------

    @Test fun operateCommitsThroughTheBridgeOnceAndUpdatesTheSnapshotRevision() = runTest {
        val f = fixture().loaded(this)
        f.controller.selectLayer(Layer.OPERATE)
        assertEquals(1, f.state.structure!!.revision)
        f.controller.commit()
        assertEquals(SessionController.Phase.COMMITTING, f.state.phase)
        assertTrue("busy while committing", f.state.busy)
        advanceUntilIdle()
        assertEquals(1, f.backend.commitCalls.size)
        assertEquals(f.backend.analyzeCalls[0].path, f.backend.commitCalls[0].path)
        f.backend.commitCalls[0].result.complete(TestData.commitJson(withCell(TestData.disorderedSnapshot(7))))
        advanceUntilIdle()
        assertEquals(7, f.state.structure!!.revision)
        assertEquals(1, f.state.loaded!!.revision) // the first-loaded snapshot is kept for Analysis
        assertTrue(f.state.committed && f.state.canExport && !f.state.commitFailed)
        assertEquals(1, f.backend.analyzeCalls.size)
    }

    @Test fun commitFailureIsRetryableAndTheRetryCallsTheBridgeAgain() = runTest {
        val f = fixture().loaded(this)
        f.controller.commit(); advanceUntilIdle()
        f.backend.commitCalls[0].result.complete("""{"error": "Commit major failed: boom"}"""); advanceUntilIdle()
        assertTrue(f.state.commitFailed)
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.canCommit)
        assertFalse(f.state.canExport)

        f.controller.commit()
        assertFalse("retry clears the failure flag while running", f.state.commitFailed)
        advanceUntilIdle()
        assertEquals(2, f.backend.commitCalls.size)
        f.backend.commitCalls[1].result.complete(TestData.commitJson(withCell(TestData.disorderedSnapshot(2)))); advanceUntilIdle()
        assertTrue(f.state.committed && f.state.canExport && !f.state.commitFailed)
    }

    @Test fun exportSurvivesLayerChangesAndKeepsTheSafeWriteRules() = runTest {
        val f = fixture().committed(this)
        f.controller.selectLayer(Layer.OPERATE)
        assertEquals("a-major.cif", f.controller.beginExport())
        // Navigating while the save dialog is open does not invalidate the export.
        f.controller.selectLayer(Layer.ANALYSIS)
        f.controller.selectLayer(Layer.DISPLAY)
        val sink = ByteArrayOutputStream()
        f.controller.finishExport(open = { sink }); advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
        assertFalse(f.state.exportFailed)
    }

    @Test fun staleExportStillNeverOpensTheDestinationAfterLayerChanges() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        f.controller.selectLayer(Layer.ANALYSIS)
        f.controller.load("new.cif", cif); advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete(withCell(TestData.disorderedSnapshot()).toString()); advanceUntilIdle()
        var opened = false
        f.controller.finishExport(open = { opened = true; ByteArrayOutputStream() }); advanceUntilIdle()
        assertFalse(opened)
        assertTrue(f.state.message!!.isError)
        assertEquals(Layer.ANALYSIS, f.state.layer)
    }

    @Test fun exportWriteFailureIsMarkedForRetryAndSucceedsOnRetry() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        f.controller.finishExport(open = {
            object : OutputStream() { override fun write(b: Int) = throw IOException("disk full") }
        })
        advanceUntilIdle()
        assertTrue(f.state.exportFailed)
        assertTrue(f.state.message!!.text.contains("disk full"))
        assertNotNull(f.state.exportCif)
        assertTrue(f.state.canExport)

        assertNotNull(f.controller.beginExport())
        assertFalse(f.state.exportFailed)
        val sink = ByteArrayOutputStream()
        f.controller.finishExport(open = { sink }); advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
        assertEquals("CIF exported.", f.state.message!!.text)
        assertFalse(f.state.exportFailed)
    }

    @Test fun loadMessageNoLongerAnnouncesDisorderGlobally() = runTest {
        val f = fixture().loaded(this)
        assertEquals("Loaded 5 sites.", f.state.message!!.text)
    }

    // ---- source-level boundaries ----------------------------------------------------------------------------------

    private fun source(name: String) = File("src/main/java/dev/mattervis/android/$name").readText()

    @Test fun displayAndAnalysisCodeCannotReachThePythonBackend() {
        for (name in listOf("AtomView.kt", "AnalysisFacts.kt", "AnalysisText.kt", "SceneModel.kt", "ViewMath.kt", "Lattice.kt")) {
            val src = source(name)
            for (forbidden in listOf("CifBackend", "backend", "commitMajor", "PythonCifBackend", "chaquopy", "bridge")) {
                assertFalse("$name must not mention $forbidden", src.contains(forbidden, ignoreCase = false))
            }
        }
    }

    @Test fun onlyOperateControlsAreWiredToGenerationAndExport() {
        val activity = source("MainActivity.kt")
        // The old fixed Commit Major action is gone from the UI; generation and every export are explicit.
        assertEquals(0, Regex("controller\\.commit\\(\\)").findAll(activity).count())
        assertEquals(1, Regex("controller\\.generateCandidates\\(").findAll(activity).count())
        assertEquals(0, Regex("controller\\.beginExport\\(\\)").findAll(activity).count())
        assertEquals(1, Regex("controller\\.beginExport\\(choice\\)").findAll(activity).count())
        // Generation and export controls live in the Operate panel of the layout, not in Display or Analysis.
        val layout = File("src/main/res/layout/view_controls.xml").readText()
        fun panel(id: String): String {
            val start = layout.indexOf("android:id=\"@+id/$id\"")
            check(start >= 0) { id }
            val next = listOf("displayPanel", "operatePanel", "analysisPanel", "errorTextView")
                .map { layout.indexOf("android:id=\"@+id/$it\"", start + 1) }.filter { it > 0 }.minOrNull() ?: layout.length
            return layout.substring(start, next)
        }
        val controls = listOf("generateButton", "exportSelectedButton", "exportAllButton")
        assertTrue(controls.all { panel("operatePanel").contains(it) })
        for (other in listOf("displayPanel", "analysisPanel")) assertFalse(controls.any { panel(other).contains(it) })
        // Open CIF is global: it is in the header, outside any layer panel.
        assertTrue(File("src/main/res/layout/view_header.xml").readText().contains("openCifButton"))
    }
}
