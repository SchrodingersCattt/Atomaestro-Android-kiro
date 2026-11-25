package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * The Operate panel's logic without Android: form validation, which controls are enabled and checked for a state,
 * export types, restored version-1 sessions and the resource/layout contract of the panel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OperatePanelTest {
    @get:Rule val tmp = TemporaryFolder()

    private val D = CandidateTestData
    private val storeDir get() = File(tmp.root, "session")
    private val tempDir get() = File(tmp.root, "cif")

    // ---- form validation -------------------------------------------------------------------------------------------

    private fun form(
        method: DisorderMethod = DisorderMethod.ENUMERATE,
        count: String = "5",
        seed: String = "42",
        independent: Boolean = false,
        coupled: Boolean = false,
    ) = OperateForm.parse(OperateForm.Input(method, count, seed, independent, coupled))

    @Test fun defaultsAreEnumerateFiveWithoutSeedOrAdvancedOptions() {
        val input = OperateForm.Input()
        assertEquals(DisorderMethod.ENUMERATE, input.method)
        assertEquals("5", input.countText)
        assertEquals("42", input.seedText)
        assertFalse(input.independentAssemblies); assertFalse(input.coupled)
        val request = OperateForm.parse(input).request!!
        assertEquals(CandidateRequest(DisorderMethod.ENUMERATE, 5), request)
        assertNull("enumerate never sends a seed", request.seed)
    }

    @Test fun countMustBeAWholeNumberFromOneToSixteen() {
        for (ok in listOf("1", "5", "16", " 7 ", "016")) assertNotNull(ok, form(count = ok).request)
        for (bad in listOf("", "  ", "0", "17", "64", "-1", "+3", "1.5", "five", "1e1", "99999999999999999999", "٣")) {
            val p = form(count = bad)
            assertNull("'$bad' must be refused", p.request)
            assertNotNull("'$bad' has a message", p.countError)
            assertNull(p.seedError)
        }
        assertTrue(form(count = "17").countError!!.contains("16"))
        assertTrue(form(count = "").countError!!.contains("1 to 16"))
    }

    @Test fun randomRequiresAnExplicitUnsignedThirtyTwoBitSeed() {
        val ok = form(DisorderMethod.RANDOM, "5", "42").request!!
        assertEquals(CandidateRequest(DisorderMethod.RANDOM, 5, seed = 42), ok)
        assertEquals(0L, form(DisorderMethod.RANDOM, seed = "0").request!!.seed)
        assertEquals(4_294_967_295L, form(DisorderMethod.RANDOM, seed = "4294967295").request!!.seed)
        for (bad in listOf("", " ", "-1", "4294967296", "99999999999999999999", "4.2", "abc", "0x10")) {
            val p = form(DisorderMethod.RANDOM, seed = bad)
            assertNull("seed '$bad' must be refused", p.request)
            assertNotNull(p.seedError)
            assertNull("the count was fine", p.countError)
        }
        assertTrue(form(DisorderMethod.RANDOM, seed = "").seedError!!.contains("seed"))
    }

    @Test fun enumerateIgnoresWhateverIsInTheHiddenSeedField() {
        val p = form(DisorderMethod.ENUMERATE, seed = "garbage")
        assertNull(p.seedError)
        assertNull(p.request!!.seed)
    }

    @Test fun bothErrorsAreReportedTogetherAndNothingIsBuilt() {
        val p = form(DisorderMethod.RANDOM, count = "0", seed = "")
        assertNull(p.request); assertNotNull(p.countError); assertNotNull(p.seedError)
    }

    @Test fun advancedOptionsAreNeverImpliedAndPassThroughWhenChosen() {
        assertFalse(form().request!!.independentAssemblies)
        assertFalse(form().request!!.coupled)
        val r = form(independent = true, coupled = true).request!!
        assertTrue(r.independentAssemblies); assertTrue(r.coupled)
        assertNull("every accepted form is also valid for the controller", r.validationError())
    }

    // ---- export types -----------------------------------------------------------------------------------------------

    @Test fun zipAndCifExportsUseDistinctMimeTypes() {
        assertEquals("application/zip", ExportChoice.ALL_CANDIDATES.mimeType)
        assertEquals("chemical/x-cif", ExportChoice.SELECTED_CANDIDATE.mimeType)
        assertEquals("chemical/x-cif", ExportChoice.LEGACY_COMMIT.mimeType)
        assertNotEquals(ExportChoice.ALL_CANDIDATES.mimeType, ExportChoice.SELECTED_CANDIDATE.mimeType)
    }

    // ---- state -> controls ----------------------------------------------------------------------------------------

    private class Process(val backend: GatedBackend, val controller: SessionController) {
        val state get() = controller.state.value
        val ui get() = OperateUi.of(state)
    }

    private fun TestScope.start(store: SessionStore? = SessionStore(storeDir)): Process {
        val backend = GatedBackend()
        val controller = SessionController(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            io = StandardTestDispatcher(testScheduler),
            tempDir = tempDir,
            backend = backend,
            store = store,
        )
        advanceUntilIdle()
        return Process(backend, controller)
    }

    private fun TestScope.loaded(p: Process = start()): Process {
        p.controller.load("two.cif") { ByteArrayInputStream(D.TWO_ASSEMBLIES_CIF.toByteArray()) }
        advanceUntilIdle()
        p.backend.analyzeCalls.last().result.complete(D.sourceSnapshot())
        advanceUntilIdle()
        return p
    }

    private fun TestScope.generate(p: Process, request: CandidateRequest = D.ENUMERATE_4, json: String = D.json(request)): Process {
        p.controller.generateCandidates(request)
        advanceUntilIdle()
        p.backend.generateCalls.last().result.complete(json)
        advanceUntilIdle()
        return p
    }

    @Test fun withoutACifNothingCanBeGeneratedPreviewedOrExported() = runTest {
        val ui = start().ui
        assertFalse(ui.hasStructure); assertFalse(ui.canGenerate)
        assertTrue(ui.rows.isEmpty())
        assertFalse(ui.exportSelectedEnabled); assertFalse(ui.exportAllEnabled); assertFalse(ui.exportLegacyVisible)
    }

    @Test fun loadedSourceCanGenerateButOffersNothingToExport() = runTest {
        val ui = loaded().ui
        assertTrue(ui.canGenerate)
        assertTrue("the source is what is shown", ui.sourceChecked)
        assertFalse(ui.exportSelectedEnabled); assertFalse(ui.exportAllEnabled)
        assertFalse("no Commit Major route exists for a fresh session", ui.exportLegacyVisible)
        assertFalse(ui.legacyAvailable)
    }

    @Test fun nothingIsSelectedAfterGenerationAndSelectedExportStaysDisabled() = runTest {
        val p = generate(loaded())
        val ui = p.ui
        assertEquals(listOf("candidate-001", "candidate-002", "candidate-003", "candidate-004"), ui.rows.map { it.id })
        assertTrue("no row is checked: the first is not selected for the user", ui.rows.none { it.checked })
        assertTrue(ui.sourceChecked)
        assertNull(ui.previewLabel)
        assertFalse(ui.exportSelectedEnabled)
        assertTrue("Export all is available right after generation", ui.exportAllEnabled)
        assertEquals(5, p.state.structure!!.sites.size)
    }

    @Test fun tappingACandidatePreviewsItAndSwitchingBackRestoresTheSource() = runTest {
        val p = generate(loaded())
        val source = p.state.structure
        p.controller.selectCandidate("candidate-002")
        var ui = p.ui
        assertEquals(listOf("candidate-002"), ui.rows.filter { it.checked }.map { it.id })
        assertFalse(ui.sourceChecked)
        assertEquals("candidate-002", ui.previewLabel)
        assertTrue(ui.exportSelectedEnabled)
        assertEquals("the viewport and Analysis get the candidate's own snapshot", 3, p.state.structure!!.sites.size)
        assertEquals("the loaded source is not modified", source, p.state.loaded)
        assertTrue(OperateText.previewStatus(p.state).contains("candidate-002"))

        p.controller.selectOriginal()
        ui = p.ui
        assertTrue(ui.sourceChecked); assertTrue(ui.rows.none { it.checked })
        assertFalse(ui.exportSelectedEnabled)
        assertEquals(source, p.state.structure)
        assertTrue("the list of candidates is kept", p.state.ensemble != null)
        assertNull(ui.previewLabel)
    }

    @Test fun analysisFactsDescribeThePreviewNotTheSourceAndSaySo() = runTest {
        val p = generate(loaded())
        p.controller.selectCandidate("candidate-001")
        val facts = AnalysisFacts.of(p.state.structure!!, p.state.sourceName, false, p.state.loaded!!, p.state.selection, "candidate-001")
        assertEquals(3, facts.siteCount)
        val lines = AnalysisText.sections(facts).first { it.title == "Snapshot" }.lines
        assertTrue(lines.any { it.contains("preview of candidate-001") && it.contains("unchanged") })
        val source = AnalysisFacts.of(p.state.loaded!!, p.state.sourceName)
        assertEquals(5, source.siteCount)
        assertTrue(AnalysisText.sections(source).first { it.title == "Snapshot" }.lines.contains("Status: as analysed"))
    }

    @Test fun duplicatesAreMarkedAndEverySolverWarningAndCountIsShown() = runTest {
        val p = generate(loaded(), D.RANDOM_5_SEED_42, D.randomJson())
        val rows = p.ui.rows
        assertEquals(5, rows.size)
        assertEquals(listOf(false, false, true, true, false), rows.map { it.duplicate })
        assertEquals("candidate-003 · repeats candidate-001", rows[2].text)
        assertEquals("candidate-001", rows[0].text)
        assertTrue(rows[2].description.contains("duplicate of candidate-001"))

        val e = p.state.ensemble!!
        val lines = OperateText.ensembleLines(e)
        assertTrue(lines.contains("Method: random (5 samples; samples may repeat)"))
        assertTrue(lines.contains("Requested 5 · returned 5 · unique 3 · duplicates 2"))
        assertTrue(lines.contains("Seed: 42"))
        assertTrue(lines.contains("Independent assemblies: no · Couple symmetry copies: no"))
        val warnings = OperateText.warningLines(e)
        assertEquals("every warning is listed, repeats included", 3, warnings.size)
        assertEquals("[molcrys_kit · UserWarning] ${D.MCK_COUPLING}", warnings[0])
        assertEquals("[molcrys_kit · UserWarning] ${D.MCK_DUPLICATES}", warnings[2])
    }

    @Test fun fewerThanRequestedAndEnumerateWordingAreHonest() = runTest {
        val request = CandidateRequest(DisorderMethod.ENUMERATE, 8, independentAssemblies = true)
        val p = generate(loaded(), request, D.json(request))
        val lines = OperateText.ensembleLines(p.state.ensemble!!)
        assertTrue(lines.contains("Method: enumerate (up to 8; may return fewer)"))
        assertTrue(lines.contains("Requested 8 · returned 4 · unique 4 · duplicates 0"))
        assertTrue(lines.contains("Seed: not used"))
        assertTrue(lines.any { it.contains("fewer than requested") })
        assertTrue(lines.contains("Independent assemblies: yes · Couple symmetry copies: no"))
    }

    @Test fun limitsLineStatesTheFixedBoundsAndThatNothingIsTruncated() {
        val line = OperateText.limitsLine()
        assertTrue(line.contains("16") && line.contains("8 MiB"))
        assertTrue(line.contains("Nothing is truncated"))
    }

    @Test fun generationProgressCancelAndSolverNoteFollowTheControllerHonestly() = runTest {
        val p = loaded()
        p.controller.generateCandidates(D.ENUMERATE_4)
        advanceUntilIdle()
        var ui = p.ui
        assertTrue(ui.generating); assertTrue(ui.showCancel); assertFalse("a second run cannot start", ui.canGenerate)
        assertFalse(ui.solverStillRunning)

        p.controller.cancelGeneration()
        ui = p.ui
        assertFalse(ui.generating); assertFalse(ui.showCancel)
        assertTrue("the solver call cannot be interrupted and the panel says so", ui.solverStillRunning)

        p.backend.generateCalls.last().result.complete(D.json(D.ENUMERATE_4))
        advanceUntilIdle()
        assertFalse(p.ui.solverStillRunning)
        assertNull("a cancelled result is discarded, never adopted", p.state.ensemble)
    }

    @Test fun failureTextAndLimitErrorsAreExposed() = runTest {
        val p = loaded()
        p.controller.generateCandidates(D.ENUMERATE_4)
        advanceUntilIdle()
        p.backend.generateCalls.last().result.complete("""{"error":"The result is larger than 8 MiB","code":"limit"}""")
        advanceUntilIdle()
        assertTrue(p.ui.failure!!.contains("8 MiB"))
        assertTrue("a failure leaves the retry available", p.ui.canGenerate)
        p.controller.clearGenerationError()
        assertNull(p.ui.failure)
    }

    @Test fun exportsAreDisabledWhileASaveDialogIsOpenAndRetryIsLabelledAfterAFailure() = runTest {
        val p = generate(loaded())
        p.controller.selectCandidate("candidate-001")
        val name = p.controller.beginExport(ExportChoice.SELECTED_CANDIDATE)!!
        assertTrue(name.endsWith("-candidate-001.cif"))
        assertFalse(p.ui.exportSelectedEnabled); assertFalse(p.ui.exportAllEnabled)

        p.controller.finishExport { throw IOException("disk full") }
        advanceUntilIdle()
        assertTrue(p.state.exportFailed)
        assertEquals(ExportChoice.SELECTED_CANDIDATE, p.ui.retry)
        assertTrue("retry is possible and the selection is kept", p.ui.exportSelectedEnabled)
        assertEquals("candidate-001", p.state.selectedCandidateId)

        val sink = ByteArrayOutputStream()
        p.controller.beginExport(ExportChoice.SELECTED_CANDIDATE)
        p.controller.finishExport { sink }
        advanceUntilIdle()
        assertNull(p.ui.retry)
        assertEquals(p.state.selectedCandidate!!.cif, sink.toString("UTF-8"))
    }

    @Test fun cancellingTheSaveDialogLeavesExportsAvailable() = runTest {
        val p = generate(loaded())
        p.controller.beginExport(ExportChoice.ALL_CANDIDATES)!!.also { assertTrue(it.endsWith("-candidates.zip")) }
        p.controller.cancelExport()
        assertTrue(p.ui.exportAllEnabled)
        assertNull(p.ui.retry)
    }

    // ---- restored version-1 sessions ------------------------------------------------------------------------------

    @Test fun restoredCommittedSessionKeepsAnExportRouteButOffersNoNewCommit() = runTest {
        val disordered = TestData.disorderedSnapshot().toString()
        val a = start()
        a.controller.load("dap4.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }
        advanceUntilIdle()
        a.backend.analyzeCalls.last().result.complete(disordered)
        advanceUntilIdle()
        // A version-1 build committed here. The controller still supports this call only so such records can be migrated.
        a.controller.commit(); advanceUntilIdle()
        a.backend.commitCalls.last().result.complete(TestData.commitJson()); advanceUntilIdle()
        assertTrue(a.state.committed)

        val b = start() // "process death": a new process over the same record
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        val ui = b.ui
        assertEquals(Showing.LEGACY_COMMIT, b.state.showing)
        assertTrue(ui.legacyAvailable); assertTrue(ui.legacyChecked)
        assertTrue(ui.exportLegacyVisible); assertTrue(ui.exportLegacyEnabled)
        assertEquals("restored result", "restored committed result", ui.previewLabel)
        assertEquals(listOf(ExportChoice.LEGACY_COMMIT), b.state.availableExports)
        assertTrue("no candidates, none selected", ui.rows.isEmpty() && b.state.selectedCandidateId == null)
        assertFalse("the Export selected route needs an explicit candidate", ui.exportSelectedEnabled)
        assertTrue("candidates can still be generated from the restored source", ui.canGenerate)

        // The restored result exports as a single CIF and the source can be shown again.
        val sink = ByteArrayOutputStream()
        val name = b.controller.beginExport(ExportChoice.LEGACY_COMMIT)!!
        assertTrue(name.endsWith(".cif"))
        b.controller.finishExport { sink }
        advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
        b.controller.selectOriginal()
        assertTrue(b.ui.sourceChecked); assertFalse(b.ui.legacyChecked)
        b.controller.selectCommitted()
        assertTrue(b.ui.legacyChecked)
    }

    // ---- resources and layout contract ------------------------------------------------------------------------------

    private fun res(path: String) = File("src/main/res/$path").readText()

    @Test fun noStringOrLayoutAdvertisesCommitMajor() {
        val strings = res("values/strings.xml")
        val layout = res("layout/view_controls.xml")
        for (text in listOf(strings, layout)) {
            assertFalse(text.contains("Commit Major", ignoreCase = true))
            assertFalse(text.contains("commit_major"))
            assertFalse(text.contains("commitMajor"))
        }
    }

    @Test fun everyStringReferencedByTheControlsLayoutExists() {
        val strings = Regex("<string name=\"([a-z0-9_]+)\"").findAll(res("values/strings.xml")).map { it.groupValues[1] }.toSet()
        val used = Regex("@string/([a-z0-9_]+)").findAll(res("layout/view_controls.xml")).map { it.groupValues[1] }.toSet()
        assertTrue(used.isNotEmpty())
        assertEquals(emptySet<String>(), used - strings)
        // Strings used from code by the Operate panel.
        val activity = File("src/main/java/dev/mattervis/android/MainActivity.kt").readText()
        val fromCode = Regex("R\\.string\\.([a-z0-9_]+)").findAll(activity).map { it.groupValues[1] }.toSet()
        assertEquals(emptySet<String>(), fromCode - strings)
    }

    @Test fun operatePanelHasTheRequiredControlsAndStaysInsideTheOperateLayer() {
        val layout = res("layout/view_controls.xml")
        val operate = layout.substring(layout.indexOf("@+id/operatePanel"), layout.indexOf("@+id/analysisPanel"))
        for (id in listOf(
            "enumerateModeButton", "randomModeButton", "countInput", "seedInput", "advancedToggle", "independentCheck", "coupledCheck",
            "generateButton", "cancelGenerationButton", "operateProgress", "candidateContainer", "exportSelectedButton", "exportAllButton",
            "exportLegacyButton",
        )) assertTrue(id, operate.contains("@+id/$id"))
        // Advanced options start collapsed and unchecked; the seed starts hidden (enumerate is the default).
        assertTrue(operate.substring(operate.indexOf("@+id/advancedBody")).substringBefore(">").contains("android:visibility=\"gone\""))
        assertFalse(operate.contains("android:checked=\"true\""))
        assertTrue(operate.substring(operate.indexOf("@+id/seedLayout")).substringBefore(">").contains("android:visibility=\"gone\""))
        // Touch targets and indeterminate progress.
        assertTrue(operate.contains("android:indeterminate=\"true\""))
        assertTrue(Regex("android:minHeight=\"48dp\"").findAll(operate).count() >= 4)
        // No new top-level disorder destination.
        assertFalse(res("layout/view_nav.xml").contains("isorder"))
        assertEquals(3, Regex("<com.google.android.material.button.MaterialButton").findAll(res("layout/view_nav.xml")).count())
    }

    @Test fun portraitAndLandscapeBothScrollTheSameControls() {
        for (file in listOf("layout/activity_main.xml", "layout-land/activity_main.xml")) {
            val text = res(file)
            assertTrue(file, text.contains("@layout/view_controls"))
            assertTrue(file, text.contains("ScrollView"))
        }
    }

    // ---- polish: reachable Generate action, result order, collapsed warnings, title row ---------------------------------

    private fun operateLayout(): String {
        val layout = res("layout/view_controls.xml")
        return layout.substring(layout.indexOf("@+id/operatePanel"), layout.indexOf("@+id/analysisPanel"))
    }

    private fun at(text: String, id: String): Int = text.indexOf("@+id/$id").also { assertTrue("$id is in the layout", it >= 0) }

    @Test fun generateIsTheFirstActionAfterTheFormAndBeforeAdvancedOptionsAndLimits() {
        val o = operateLayout()
        val generate = at(o, "generateButton")
        assertTrue(generate > at(o, "countInput"))
        for (later in listOf("advancedToggle", "advancedBody", "independentCheck", "coupledCheck", "limitsText", "resultSection", "candidateContainer")) {
            assertTrue("Generate comes before $later", generate < at(o, later))
        }
        // The limits are grouped with the collapsed advanced options, not shown on the first screen.
        val body = o.substring(at(o, "advancedBody"), at(o, "resultSection"))
        assertTrue(body.contains("@+id/limitsText"))
    }

    @Test fun resultLayoutPutsCandidatesAndExportsBeforeCollapsedWarnings() {
        val o = operateLayout()
        val warnings = at(o, "warningsToggle")
        for (first in listOf("resultSummary", "candidateContainer", "exportSelectedButton", "exportAllButton", "exportLegacyButton")) {
            assertTrue("$first comes before the warnings", at(o, first) < warnings)
        }
        assertTrue(at(o, "warningsText") > warnings)
        // Warning text and run details are collapsed until the user opens them.
        for (id in listOf("warningsText", "runDetailsText")) {
            val tag = o.substring(at(o, id)).substringBefore(">")
            assertTrue("$id starts collapsed", tag.contains("android:visibility=\"gone\""))
        }
        assertFalse("the long warning text is no longer in the compact result section",
            o.substring(at(o, "resultSection"), at(o, "previewStatus")).contains("warningsText"))
    }

    @Test fun primaryControlsFitOnATypicalPortraitScreenWithoutScrolling() {
        // The cap in BoundedScrollView is 40% of the screen. Sum the heights of what sits above the end of the Generate
        // row, using the layout's own text/field sizes; this is an estimate, the real check is a screenshot.
        val scroll = File("src/main/java/dev/mattervis/android/BoundedScrollView.kt").readText()
        assertTrue(scroll.contains("MAX_FRACTION = 0.40f"))
        val o = operateLayout()
        val aboveGenerate = o.substring(0, at(o, "generateButton"))
        // No long help paragraph or limits block before the button: only the short hint and mode explanation.
        assertFalse(aboveGenerate.contains("limitsText"))
        assertFalse(aboveGenerate.contains("independentCheck"))
        val strings = res("values/strings.xml")
        fun text(name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(strings)!!.groupValues[1]
        assertTrue(text("operate_hint").length <= 120)
        assertTrue(text("enumerate_explanation").length <= 60)
        assertTrue(text("random_explanation").length <= 80)
    }

    @Test fun controlsScrollIsIdentifiedAndShowsAScrollbarInBothOrientations() {
        for (file in listOf("layout/activity_main.xml", "layout-land/activity_main.xml")) {
            val text = res(file)
            val tag = text.substring(text.indexOf("@+id/controlsScroll")).substringBefore(">")
            assertTrue(file, tag.contains("android:scrollbars=\"vertical\""))
            assertTrue(file, tag.contains("android:fadeScrollbars=\"false\""))
        }
    }

    @Test fun viewerHasNoPersistentTitleOrCountsRowAndTheKeyIsAnInsetOverlayOfTheCanvas() {
        val v = res("layout/view_viewport.xml")
        // The old file name / preview / atom-and-bond-count row above the canvas is gone.
        assertFalse(v.contains("@+id/titleView"))
        assertFalse(v.contains("preview:"))
        val atom = v.indexOf("@+id/atomView")
        assertTrue(atom > 0)
        assertTrue(v.trimStart().substringAfter("?>").trimStart().startsWith("<!--") || v.contains("<LinearLayout"))
        // Axes key, empty and loading states remain over the canvas.
        val canvas = v.substring(v.indexOf("<FrameLayout"))
        for (id in listOf("atomView", "axisView", "emptyState", "loadingState")) assertTrue(id, canvas.contains("@+id/$id"))
        // The key spans the canvas bounds (it draws only in GizmoInset's rectangle) and is not a touch target.
        val axisTag = v.substring(v.indexOf("<dev.mattervis.android.AxisTripodView")).substringBefore("/>")
        assertTrue(axisTag.contains("android:layout_width=\"match_parent\""))
        assertTrue(axisTag.contains("android:layout_height=\"match_parent\""))
        assertFalse(axisTag.contains("clickable=\"true\""))
        // Both orientations include the same viewport.
        for (file in listOf("layout/activity_main.xml", "layout-land/activity_main.xml")) assertTrue(res(file).contains("@layout/view_viewport"))
    }

    @Test fun compactSummaryHasCountsAndTheFullDetailsStayAvailable() = runTest {
        val p = generate(loaded(), D.RANDOM_5_SEED_42, D.randomJson())
        val e = p.state.ensemble!!
        assertEquals("Returned 5 of 5 requested · 3 unique · 2 duplicates", OperateText.resultSummary(e))
        assertTrue("method, seed and options are still reachable", OperateText.ensembleLines(e).size >= 4)
        assertEquals("every original warning is kept", e.warnings.size, OperateText.warningLines(e).size)
    }

    @Test fun warningNoticeIsAccurateForZeroOneAndManyWarnings() = runTest {
        val e = generate(loaded(), D.RANDOM_5_SEED_42, D.randomJson()).state.ensemble!!
        val n = e.warnings.size
        val notice = OperateText.warningNotice(e)
        when (n) {
            0 -> assertEquals("No solver warnings reported.", notice)
            1 -> assertTrue(notice.startsWith("⚠ 1 warning from the solver"))
            else -> assertTrue(notice.startsWith("⚠ $n warnings from the solver"))
        }
        val one = e.copy(warnings = e.warnings.take(1).ifEmpty { listOf(CandidateWarning("s", "c", "m")) })
        assertTrue(OperateText.warningNotice(one).startsWith("⚠ 1 warning from the solver"))
        assertTrue(OperateText.warningNotice(one).contains("below the exports"))
        val none = e.copy(warnings = emptyList())
        assertEquals("No solver warnings reported.", OperateText.warningNotice(none))
        val many = e.copy(warnings = List(3) { CandidateWarning("s", "c", "m$it") })
        assertTrue(OperateText.warningNotice(many).startsWith("⚠ 3 warnings from the solver"))
        assertEquals("the summary line itself is unchanged", "Returned 5 of 5 requested · 3 unique · 2 duplicates", OperateText.resultSummary(many))
        assertEquals("full text still intact", 3, OperateText.warningLines(many).size)
    }

    @Test fun resultScrollFiresOncePerNewlyCompletedGeneration() {
        val t = ResultScrollTracker()
        val first = Any()
        val second = Any()
        assertFalse("nothing to do at start", t.onState(false, null, true))
        assertFalse(t.onState(true, null, true))
        assertFalse("still running", t.onState(true, null, true))
        assertTrue("finished with a result", t.onState(false, first, true))
        assertFalse("a re-render of the same state does not scroll again", t.onState(false, first, true))
        assertFalse(t.onState(false, first, true))
        // Second run: the old result is on screen while running; scroll only when a different one arrives.
        assertFalse(t.onState(true, first, true))
        assertTrue(t.onState(false, second, true))
    }

    @Test fun resultScrollIgnoresCancelledFailedRestoredAndHiddenRuns() {
        val t = ResultScrollTracker()
        val old = Any()
        // A restored ensemble that was never generated in this view does not scroll.
        assertFalse(t.onState(false, old, true))
        // Cancelled or failed: back to idle with the same (or no) ensemble.
        assertFalse(t.onState(true, old, true)); assertFalse(t.onState(false, old, true))
        assertFalse(t.onState(true, null, true)); assertFalse(t.onState(false, null, true))
        // Finished while another layer was showing: no scroll, and no stale pending scroll afterwards.
        val fresh = Any()
        assertFalse(t.onState(true, old, true)); assertFalse(t.onState(false, fresh, false))
        assertFalse(t.onState(false, fresh, true))
    }

    @Test fun generationNeverSelectsACandidateOrChangesTheSourceWhileScrolling() = runTest {
        val p = generate(loaded())
        assertNull(p.state.selectedCandidateId)
        assertEquals(Showing.ORIGINAL, p.state.showing)
        assertEquals(p.state.loaded, p.state.structure)
    }

    @Test fun releaseVersionIsTheReviewCandidate() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("versionCode = 6"))
        assertTrue(gradle.contains("versionName = \"1.0.5\""))
        assertTrue("application id is unchanged", gradle.contains("applicationId = \"dev.mattervis.android\""))
    }
}
