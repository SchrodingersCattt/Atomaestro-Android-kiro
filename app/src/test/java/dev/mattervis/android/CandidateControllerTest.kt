package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.zip.ZipInputStream

/**
 * The multi-candidate session backend through the REAL [SessionController] and [SessionStore], with a gated fake
 * Python backend that returns the bridge's JSON for the two-assembly sample (see [CandidateTestData]).
 * "Process death" is a second controller over the same directories, as in [SessionRecoveryTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CandidateControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val D = CandidateTestData
    private val storeDir get() = File(tmp.root, "session")
    private val tempDir get() = File(tmp.root, "cif")

    private class Process(val backend: GatedBackend, val controller: SessionController) {
        val state get() = controller.state.value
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

    private fun TestScope.load(p: Process, name: String = "two.cif", text: String = D.TWO_ASSEMBLIES_CIF, snapshot: String = D.sourceSnapshot()): Process {
        p.controller.load(name) { ByteArrayInputStream(text.toByteArray()) }
        advanceUntilIdle()
        p.backend.analyzeCalls.last().result.complete(snapshot)
        advanceUntilIdle()
        return p
    }

    /** Starts a generation and leaves its solver call pending; returns the call. */
    private fun TestScope.begin(p: Process, request: CandidateRequest): GatedBackend.GenerateCall {
        val before = p.backend.generateCalls.size
        p.controller.generateCandidates(request)
        advanceUntilIdle()
        return if (p.backend.generateCalls.size > before) p.backend.generateCalls.last() else error("no solver call was made")
    }

    private fun TestScope.finish(p: Process, call: GatedBackend.GenerateCall, json: String) {
        call.result.complete(json)
        advanceUntilIdle()
    }

    private fun TestScope.generate(p: Process, request: CandidateRequest = D.ENUMERATE_4, json: String = D.json(request)): Process {
        finish(p, begin(p, request), json)
        return p
    }

    private fun TestScope.export(p: Process, choice: ExportChoice?): Pair<String?, ByteArray> {
        val name = p.controller.beginExport(choice)
        val sink = ByteArrayOutputStream()
        if (name != null) {
            p.controller.finishExport { sink }
            advanceUntilIdle()
        }
        return name to sink.toByteArray()
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) { val e = z.nextEntry ?: break; out[e.name] = z.readBytes() }
        }
        return out
    }

    private fun storeFiles() = storeDir.list()?.sorted() ?: emptyList()

    // ---- generation: options, retention, no implicit action ------------------------------------------------------

    @Test fun enumerateKeepsEveryCandidateSelectsNothingAndNeverCommits() = runTest {
        val p = load(start())
        val before = p.state
        generate(p)
        val s = p.state
        assertEquals(4, s.ensemble!!.actualCount)
        assertEquals(D.INDEPENDENT, s.ensemble!!.candidates.map { it.keptIndices })
        assertNull(s.selectedCandidateId); assertNull(s.selectedCandidate)
        assertEquals(Showing.ORIGINAL, s.showing)
        assertEquals("the viewport still shows the source", before.structure, s.structure)
        assertEquals(before.loaded, s.loaded)
        assertTrue(p.backend.commitCalls.isEmpty())
        assertFalse(s.committed); assertNull(s.exportCif)
        assertEquals(GenerationStatus.Idle, s.generation)
        assertEquals(listOf(ExportChoice.ALL_CANDIDATES), s.availableExports)
        assertFalse(s.canExportSelected); assertTrue(s.canExportAll); assertFalse(s.canExportLegacy)
        assertTrue(s.message!!.text.contains("4 of 4") && !s.message!!.isError)
        // The default export does not guess: with nothing selected and no commit it refuses.
        assertNull(p.controller.beginExport())
        assertTrue(p.state.message!!.isError)
    }

    @Test fun theRequestIsPassedToPythonExactlyAndTheSourceNameIsTheDisplayName() = runTest {
        val p = load(start(), name = "DAP-4.cif")
        val call = begin(p, D.ENUMERATE_4)
        assertEquals(D.ENUMERATE_4, call.request)
        assertEquals("DAP-4.cif", call.sourceName)
        assertEquals(storeDir, File(call.path).parentFile) // the private copy, not a cache temp file
        assertTrue(p.state.generating)
        assertEquals(GenerationStatus.Running(D.ENUMERATE_4), p.state.generation)
        assertFalse("nothing can start while a run is in progress", p.state.canGenerate)
        finish(p, call, D.json(D.ENUMERATE_4, sourceName = "DAP-4.cif"))
        assertEquals("DAP-4.cif", p.state.ensemble!!.source.name)

        val random = begin(p, D.RANDOM_5_SEED_42)
        assertEquals(DisorderMethod.RANDOM, random.request.method)
        assertEquals(42L, random.request.seed)
        finish(p, random, D.randomJson())
        assertEquals(5, p.state.ensemble!!.actualCount)
        assertEquals(2, p.state.ensemble!!.duplicateCount)
        assertEquals(3, p.state.ensemble!!.warnings.size)
    }

    @Test fun invalidRequestsAreRefusedBeforeAnyPythonCall() = runTest {
        val p = load(start())
        val bad = listOf(
            CandidateRequest(DisorderMethod.ENUMERATE, 0),
            CandidateRequest(DisorderMethod.ENUMERATE, 17),
            CandidateRequest(DisorderMethod.RANDOM, 3),
            CandidateRequest(DisorderMethod.RANDOM, 3, seed = -5),
            CandidateRequest(DisorderMethod.ENUMERATE, 3, seed = 7),
        )
        for (r in bad) {
            p.controller.generateCandidates(r); advanceUntilIdle()
            val g = p.state.generation as GenerationStatus.Failed
            assertEquals(CandidateErrorCode.INVALID_REQUEST, g.code)
            assertEquals(r, g.request)
            assertTrue(p.state.message!!.isError)
        }
        assertTrue(p.backend.generateCalls.isEmpty())
        p.controller.clearGenerationError()
        assertEquals(GenerationStatus.Idle, p.state.generation)
        // Without a CIF there is nothing to generate from either.
        val empty = start(store = null)
        empty.controller.generateCandidates(D.ENUMERATE_4); advanceUntilIdle()
        assertTrue(empty.backend.generateCalls.isEmpty())
        assertTrue(empty.state.message!!.isError)
    }

    @Test fun theSourceLimitIsReportedAndNothingIsTruncated() = runTest {
        val over = "data_big\n" + "#".repeat((CandidateLimits.MAX_SOURCE_BYTES - 9).toInt() + 1)
        assertEquals(CandidateLimits.MAX_SOURCE_BYTES + 1, over.toByteArray().size.toLong())
        val p = load(start(), name = "big.cif", text = over)
        assertEquals(SessionController.Phase.READY, p.state.phase)
        p.controller.generateCandidates(D.ENUMERATE_4); advanceUntilIdle()
        val g = p.state.generation as GenerationStatus.Failed
        assertEquals(CandidateErrorCode.LIMIT, g.code)
        assertTrue(g.message, g.message.contains("8 MiB") && g.message.contains("Nothing was generated"))
        assertTrue(p.backend.generateCalls.isEmpty())
        assertNull(p.state.ensemble)

        // Exactly at the limit is allowed.
        val exact = "data_big\n" + "#".repeat((CandidateLimits.MAX_SOURCE_BYTES - 9).toInt())
        val q = load(start(store = null), name = "exact.cif", text = exact)
        q.controller.generateCandidates(D.ENUMERATE_4); advanceUntilIdle()
        assertEquals(1, q.backend.generateCalls.size)
    }

    @Test fun pythonErrorsAndInconsistentResultsLeaveTheEarlierEnsembleInPlace() = runTest {
        val p = generate(load(start()))
        val kept = p.state.ensemble
        fun fail(json: String?, code: CandidateErrorCode, request: CandidateRequest = D.RANDOM_5_SEED_42) {
            val call = begin(p, request)
            if (json == null) call.result.completeExceptionally(IllegalStateException("python exploded")) else call.result.complete(json)
            advanceUntilIdle()
            val g = p.state.generation as GenerationStatus.Failed
            assertEquals(g.message, code, g.code)
            assertTrue(p.state.message!!.isError)
            assertTrue("the earlier ensemble must survive", p.state.ensemble === kept)
            p.controller.clearGenerationError()
        }
        fail(JSONObject().put("error", "above the 8 MiB payload limit").put("code", "limit").toString(), CandidateErrorCode.LIMIT)
        fail(JSONObject().put("error", "bad cif").put("code", "invalid_cif").toString(), CandidateErrorCode.INVALID_CIF)
        fail(JSONObject().put("error", "old MatterVis").put("code", "unavailable").toString(), CandidateErrorCode.UNAVAILABLE)
        fail("{garbage", CandidateErrorCode.MALFORMED)
        fail(null, CandidateErrorCode.FAILED)
        // A well-formed result for a different request than the one sent is not accepted.
        fail(D.randomJson(D.RANDOM_5_SEED_42.copy(seed = 99)), CandidateErrorCode.FAILED)
        assertEquals(SessionController.Phase.READY, p.state.phase)
        assertTrue(p.state.canGenerate)
    }

    @Test fun aRepeatedGenerationReplacesTheEnsembleAndWithdrawsThePreviewOfTheOldOne() = runTest {
        val p = generate(load(start()))
        p.controller.selectCandidate("candidate-002")
        assertEquals(Showing.CANDIDATE, p.state.showing)
        val old = p.state.ensemble
        generate(p, D.RANDOM_5_SEED_42, D.randomJson())
        assertTrue(p.state.ensemble !== old)
        assertEquals(DisorderMethod.RANDOM, p.state.ensemble!!.method)
        assertNull(p.state.selectedCandidateId)
        assertEquals(Showing.ORIGINAL, p.state.showing)
        assertEquals(p.state.loaded, p.state.structure)
        assertTrue(p.state.message!!.text.contains("replace the previous"))
        assertEquals("only one ensemble file is kept on disk", 1, storeFiles().count { it.startsWith("ens-") })
    }

    // ---- selection ---------------------------------------------------------------------------------------------

    @Test fun onlyAnExplicitSelectionChangesTheViewAndItIsReversible() = runTest {
        val p = generate(load(start()))
        val loaded = p.state.loaded
        p.controller.selectCandidate("candidate-003")
        assertEquals("candidate-003", p.state.selectedCandidateId)
        assertEquals(Showing.CANDIDATE, p.state.showing)
        assertEquals(listOf("O", "H", "H"), p.state.structure!!.sites.map { it.symbol })
        assertTrue(p.state.structure!!.groups.isEmpty()) // an ordered structure has no disorder to choose from
        assertEquals(loaded, p.state.loaded)
        assertTrue(p.state.canExportSelected)
        assertEquals(listOf(ExportChoice.SELECTED_CANDIDATE, ExportChoice.ALL_CANDIDATES), p.state.availableExports)

        p.controller.selectCandidate("candidate-001")
        assertEquals("candidate-001", p.state.selectedCandidateId)

        p.controller.selectOriginal()
        assertEquals(Showing.ORIGINAL, p.state.showing)
        assertEquals(loaded, p.state.structure)
        assertNull(p.state.selectedCandidateId)
        assertEquals(4, p.state.ensemble!!.actualCount)

        p.controller.selectCandidate("candidate-099")
        assertTrue(p.state.message!!.isError)
        assertEquals(Showing.ORIGINAL, p.state.showing)
        assertTrue(p.backend.commitCalls.isEmpty())
    }

    @Test fun anUnreadableSnapshotIsRefusedAndKeepsTheCurrentView() = runTest {
        val p = generate(load(start()), D.ENUMERATE_4, D.json(D.ENUMERATE_4) {
            // Parses as an ensemble (it has sites) but is not a snapshot SnapshotParser accepts.
            it.getJSONArray("candidates").getJSONObject(1).getJSONObject("snapshot").getJSONArray("sites").put(JSONObject().put("symbol", "H"))
        })
        p.controller.selectCandidate("candidate-001")
        p.controller.selectCandidate("candidate-002")
        assertTrue(p.state.message!!.isError)
        assertEquals("candidate-001", p.state.selectedCandidateId)
        assertEquals(Showing.CANDIDATE, p.state.showing)
    }

    // ---- exports -----------------------------------------------------------------------------------------------

    @Test fun selectedCifAndTheZipOfAllAreExportedOnlyWhenAskedFor() = runTest {
        val p = generate(load(start(), name = "my structure (1).cif.gz"), D.RANDOM_5_SEED_42, D.randomJson())
        p.controller.selectCandidate("candidate-005")
        val e = p.state.ensemble!!

        val (name, bytes) = export(p, ExportChoice.SELECTED_CANDIDATE)
        assertEquals("my_structure__1_-candidate-005.cif", name)
        assertArrayEquals(e.candidate("candidate-005")!!.cif.toByteArray(), bytes)
        assertNull(p.state.exportChoice)

        val (zipName, zipBytes) = export(p, ExportChoice.ALL_CANDIDATES)
        assertEquals("my_structure__1_-candidates.zip", zipName)
        val files = unzip(zipBytes)
        assertEquals(listOf("provenance.json") + e.candidates.map { "my_structure__1_-${it.id}.cif" }, files.keys.toList())
        for (c in e.candidates) assertArrayEquals(c.cif.toByteArray(), files.getValue("my_structure__1_-${c.id}.cif"))
        val manifest = JSONObject(String(files.getValue("provenance.json")))
        assertEquals(42L, manifest.getLong("seed")); assertEquals("random", manifest.getString("method"))
        assertEquals(5, manifest.getJSONArray("candidates").length())
        assertEquals(3, manifest.getJSONArray("warnings").length())
        assertTrue(p.state.message!!.text.contains("5 candidates"))
        assertTrue("exporting never selects, commits or regenerates", p.backend.commitCalls.isEmpty() && p.backend.generateCalls.size == 1)
        assertEquals("candidate-005", p.state.selectedCandidateId)
    }

    @Test fun anExportNeedsTheMatchingStateAndNeverFallsBackToAnotherChoice() = runTest {
        val p = generate(load(start()))
        assertNull(p.controller.beginExport(ExportChoice.SELECTED_CANDIDATE)) // nothing selected
        assertNull(p.controller.beginExport(ExportChoice.LEGACY_COMMIT)) // nothing committed
        assertTrue(p.state.message!!.isError)
        assertNotNull(p.controller.beginExport(ExportChoice.ALL_CANDIDATES))
        p.controller.cancelExport()
        assertNull(p.state.exportChoice)
        val none = load(start(store = null))
        assertNull(none.controller.beginExport(ExportChoice.ALL_CANDIDATES))
    }

    @Test fun whatIsWrittenIsFixedWhenSaveIsRequestedNotWhenTheDialogCloses() = runTest {
        val p = generate(load(start()))
        p.controller.selectCandidate("candidate-001")
        val first = p.state.selectedCandidate!!
        assertEquals("two-candidate-001.cif", p.controller.beginExport(ExportChoice.SELECTED_CANDIDATE))
        p.controller.selectCandidate("candidate-004") // the user changes the preview while the dialog is open
        val sink = ByteArrayOutputStream()
        p.controller.finishExport { sink }; advanceUntilIdle()
        assertArrayEquals(first.cif.toByteArray(), sink.toByteArray())
        assertEquals("candidate-004", p.state.selectedCandidateId)
    }

    @Test fun regeneratingOrLoadingMakesAPendingSaveStaleAndTheDestinationIsNeverOpened() = runTest {
        val p = generate(load(start()))
        p.controller.beginExport(ExportChoice.ALL_CANDIDATES)
        generate(p, D.RANDOM_5_SEED_42, D.randomJson())
        var opened = 0
        p.controller.finishExport { opened++; ByteArrayOutputStream() }; advanceUntilIdle()
        assertEquals(0, opened)
        assertTrue(p.state.message!!.isError && p.state.message!!.text.contains("destination was left untouched"))
        assertNull(p.state.exportChoice)

        p.controller.selectCandidate("candidate-001")
        p.controller.beginExport(ExportChoice.SELECTED_CANDIDATE)
        load(p, name = "other.cif")
        p.controller.finishExport { opened++; ByteArrayOutputStream() }; advanceUntilIdle()
        assertEquals(0, opened)
        assertNull(p.state.ensemble)

        // finishExport without beginExport is also refused.
        p.controller.finishExport { opened++; ByteArrayOutputStream() }; advanceUntilIdle()
        assertEquals(0, opened)
    }

    @Test fun aFailedWriteIsReportedAndCanBeRetriedWithTheSameData() = runTest {
        val p = generate(load(start()))
        p.controller.beginExport(ExportChoice.ALL_CANDIDATES)
        p.controller.finishExport { throw IOException("no space") }; advanceUntilIdle()
        assertTrue(p.state.exportFailed); assertEquals(ExportChoice.ALL_CANDIDATES, p.state.exportChoice)
        assertTrue(p.state.message!!.text.contains("no space"))
        p.controller.beginExport(ExportChoice.ALL_CANDIDATES)
        p.controller.finishExport { null }; advanceUntilIdle() // the picker returned no stream
        assertTrue(p.state.exportFailed)
        val (_, bytes) = export(p, ExportChoice.ALL_CANDIDATES)
        assertFalse(p.state.exportFailed)
        assertEquals(5, unzip(bytes).size)
    }

    @Test fun aZipWriteFailureMidwayIsReportedAndTheDestinationStreamIsNotClosedByUs() = runTest {
        val p = generate(load(start()))
        p.controller.beginExport(ExportChoice.ALL_CANDIDATES)
        var closed = 0
        val sink = object : java.io.OutputStream() {
            var n = 0
            override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
            override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > 300) throw IOException("disk full") }
            override fun close() { closed++ }
        }
        p.controller.finishExport { sink }; advanceUntilIdle()
        assertTrue(p.state.exportFailed && p.state.message!!.text.contains("disk full"))
        assertEquals("the controller's own use() closes the destination exactly once; the ZIP layer adds none", 1, closed)
    }

    // ---- stale solver results, cancellation, replaced sessions -------------------------------------------------

    @Test fun aCancelledGenerationIsNeverAdoptedOrSavedAndSaysTheSolverStillRuns() = runTest {
        val p = load(start())
        val call = begin(p, D.ENUMERATE_4)
        p.controller.cancelGeneration()
        assertEquals(GenerationStatus.Idle, p.state.generation)
        assertTrue(p.state.solverStillRunning)
        assertTrue(p.state.message!!.text.contains("cannot be interrupted"))
        finish(p, call, D.json(D.ENUMERATE_4))
        assertNull(p.state.ensemble)
        assertFalse(p.state.solverStillRunning)
        assertTrue(storeFiles().none { it.startsWith("ens-") })
        assertEquals(SessionController.Phase.READY, p.state.phase)
    }

    @Test fun aNewRunWaitsBehindACancelledOneAndOnlyTheNewResultIsAdopted() = runTest {
        val p = load(start())
        val first = begin(p, D.ENUMERATE_4)
        p.controller.cancelGeneration()
        p.controller.generateCandidates(D.RANDOM_5_SEED_42); advanceUntilIdle()
        assertEquals("the second solver call cannot start yet", 1, p.backend.generateCalls.size)
        assertTrue(p.state.generating); assertTrue(p.state.solverStillRunning)
        finish(p, first, D.json(D.ENUMERATE_4)) // late result of the cancelled run
        assertNull(p.state.ensemble)
        assertFalse(p.state.solverStillRunning)
        assertEquals(2, p.backend.generateCalls.size)
        assertTrue(p.state.generating)
        finish(p, p.backend.generateCalls[1], D.randomJson())
        assertEquals(DisorderMethod.RANDOM, p.state.ensemble!!.method)
        assertFalse(p.state.generating)
    }

    @Test fun cancelWithNothingRunningChangesNothing() = runTest {
        val p = load(start())
        val before = p.state
        p.controller.cancelGeneration()
        assertEquals(before, p.state)
    }

    @Test fun aGenerationOfTheReplacedSessionIsDroppedAndTheNewSessionStartsClean() = runTest {
        val p = load(start())
        val call = begin(p, D.ENUMERATE_4)
        // The user picks another document while the solver runs; its analysis waits for the solver.
        p.controller.load("other.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }; advanceUntilIdle()
        assertTrue(p.state.loadingCandidate)
        finish(p, call, D.json(D.ENUMERATE_4)) // the old session's result arrives first and is adopted for the old session...
        assertEquals(4, p.state.ensemble!!.actualCount)
        p.backend.analyzeCalls.last().result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        // ...and is withdrawn, from memory and from disk, when the new session replaces it.
        assertEquals("other.cif", p.state.sourceName)
        assertNull(p.state.ensemble); assertNull(p.state.selectedCandidateId)
        assertEquals(Showing.ORIGINAL, p.state.showing)
        assertEquals(GenerationStatus.Idle, p.state.generation)
        assertEquals(1, storeFiles().count { it.startsWith("src-") })
        assertTrue(storeFiles().none { it.startsWith("ens-") })
    }

    @Test fun cancellingTheGenerationOfAnAboutToBeReplacedSessionDiscardsItsResult() = runTest {
        val p = load(start())
        val call = begin(p, D.ENUMERATE_4)
        p.controller.load("other.cif") { ByteArrayInputStream(TestData.SIMPLE_CIF.toByteArray()) }; advanceUntilIdle()
        p.controller.cancelGeneration()
        finish(p, call, D.json(D.ENUMERATE_4))
        p.backend.analyzeCalls.last().result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        assertEquals("other.cif", p.state.sourceName)
        assertNull(p.state.ensemble)
        assertFalse(p.state.solverStillRunning)
    }

    @Test fun aFailedOrRepeatedLoadKeepsTheEnsembleItsSelectionAndItsExports() = runTest {
        val p = generate(load(start()))
        p.controller.selectCandidate("candidate-002")
        val ensemble = p.state.ensemble
        p.controller.load("broken.cif") { ByteArrayInputStream("not a cif".toByteArray()) }; advanceUntilIdle()
        p.backend.analyzeCalls.last().result.complete("""{"error":"Invalid CIF: no atoms"}"""); advanceUntilIdle()
        assertTrue(p.state.message!!.isError)
        assertTrue(p.state.ensemble === ensemble)
        assertEquals("candidate-002", p.state.selectedCandidateId)
        assertEquals("two.cif", p.state.sourceName)
        assertEquals(2, p.state.availableExports.size)
        // A pending save for the kept session still exports the same ensemble.
        val (_, zip) = export(p, ExportChoice.ALL_CANDIDATES)
        assertEquals(5, unzip(zip).size)
        assertEquals("the record on disk is still the old session's, with its ensemble", 1, storeFiles().count { it.startsWith("ens-") })
        // An unreadable stream is also just an error.
        p.controller.load("gone.cif") { null }; advanceUntilIdle()
        assertTrue(p.state.ensemble === ensemble)
    }

    @Test fun commitStaysExplicitAndLeavesTheEnsemble() = runTest {
        val p = generate(load(start()))
        p.controller.selectCandidate("candidate-001")
        assertTrue(p.backend.commitCalls.isEmpty())
        p.controller.commit(); advanceUntilIdle()
        assertEquals(1, p.backend.commitCalls.size)
        p.backend.commitCalls.single().result.complete(TestData.commitJson()); advanceUntilIdle()
        assertTrue(p.state.committed)
        assertEquals(Showing.LEGACY_COMMIT, p.state.showing)
        assertNull(p.state.selectedCandidateId)
        assertEquals(4, p.state.ensemble!!.actualCount)
        assertEquals(
            listOf(ExportChoice.ALL_CANDIDATES, ExportChoice.LEGACY_COMMIT), p.state.availableExports,
        )
        p.controller.selectCandidate("candidate-003")
        assertEquals(Showing.CANDIDATE, p.state.showing)
        p.controller.selectOriginal()
        assertEquals(p.state.loaded, p.state.structure)
        p.controller.selectCommitted()
        assertEquals(Showing.LEGACY_COMMIT, p.state.showing)
    }

    // ---- provenance privacy ------------------------------------------------------------------------------------

    @Test fun thePrivateCachePathNeverReachesTheEnsembleOrTheZip() = runTest {
        val p = load(start())
        val call = begin(p, D.ENUMERATE_4)
        val path = call.path
        val json = D.json(
            D.ENUMERATE_4,
            warnings = listOf(D.warning("cannot reopen $path"), D.warning("folder ${File(path).parent}"), D.warning(D.MCK_COUPLING)),
            sourceName = path, // a leaky bridge: even the name field carries the full path
        )
        finish(p, call, json)
        val e = p.state.ensemble!!
        assertEquals(File(path).name, e.source.name)
        assertTrue(e.warnings.none { it.message.contains(File(path).parent!!) })
        val (_, zip) = export(p, ExportChoice.ALL_CANDIDATES)
        val manifest = String(unzip(zip).getValue("provenance.json"))
        assertFalse(manifest.contains(File(path).parent!!.replace('\\', '/')) || manifest.contains(File(path).parent!!.replace("\\", "\\\\")))
        assertFalse(manifest.contains(tmp.root.name + "/"))
        assertTrue(manifest.contains(D.MCK_COUPLING))
    }

    // ---- recovery (process death) ------------------------------------------------------------------------------

    @Test fun theEnsembleIsRebuiltAfterProcessDeathButNothingIsSelectedOrPreviewed() = runTest {
        val a = generate(load(start()), D.RANDOM_5_SEED_42, D.randomJson())
        a.controller.selectCandidate("candidate-004")
        val original = a.state.ensemble!!
        assertEquals(1, storeFiles().count { it.startsWith("ens-") })

        val b = start()
        b.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        val s = b.state
        assertEquals(SessionController.Phase.READY, s.phase)
        assertEquals("two.cif", s.sourceName)
        val e = s.ensemble!!
        assertEquals(original.candidates, e.candidates)
        assertEquals(original.warnings, e.warnings)
        assertEquals(42L, e.seed); assertEquals(original.options, e.options); assertEquals(2, e.duplicateCount)
        assertNull(s.selectedCandidateId); assertEquals(Showing.ORIGINAL, s.showing)
        assertEquals(s.loaded, s.structure)
        assertEquals(GenerationStatus.Idle, s.generation)
        assertFalse(s.ensembleUnsaved)
        assertTrue(s.message!!.text.contains("Restored 5 generated candidates") && !s.message!!.isError)
        // The restored candidates export identically and can be previewed again on request.
        val (_, zipA) = export(a, ExportChoice.ALL_CANDIDATES)
        val (_, zipB) = export(b, ExportChoice.ALL_CANDIDATES)
        assertArrayEquals(zipA, zipB)
        b.controller.selectCandidate("candidate-004")
        assertEquals(Showing.CANDIDATE, b.state.showing)
    }

    @Test fun anEnsembleOfAnotherSourceIsDroppedWithAMessageAndTheSourceIsStillRestored() = runTest {
        // The bridge reported a hash that is not the saved file's: "belongs to another CIF".
        generate(load(start()), D.ENUMERATE_4, D.json(D.ENUMERATE_4, sourceText = "data_other\n"))
        val b = start()
        b.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertNull(b.state.ensemble)
        assertTrue(b.state.message!!.isError && b.state.message!!.text.contains("generate them again"))
        assertTrue(storeFiles().none { it.startsWith("ens-") })
        assertTrue(b.state.canGenerate)
        // A second restart is clean.
        val c = start()
        c.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        assertFalse(c.state.message!!.isError)
    }

    @Test fun aDamagedOrTruncatedEnsembleFileIsDroppedNotShownPartially() = runTest {
        generate(load(start()))
        val ens = storeDir.listFiles()!!.single { it.name.startsWith("ens-") }
        // Same size, garbage content: parsed, refused.
        ens.writeBytes(ByteArray(ens.length().toInt()) { 'x'.code.toByte() })
        val b = start()
        b.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        assertNull(b.state.ensemble)
        assertTrue(b.state.message!!.text.contains("generate them again"))
        assertEquals(SessionController.Phase.READY, b.state.phase)

        // Truncated: size no longer matches the record.
        generate(b)
        val ens2 = storeDir.listFiles()!!.single { it.name.startsWith("ens-") }
        ens2.writeBytes(ens2.readBytes().copyOf(100))
        val c = start()
        c.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        assertNull(c.state.ensemble)
        assertTrue(c.state.message!!.isError)
        assertNotNull(c.state.structure)
    }

    @Test fun anUnsavedEnsembleWorksInMemoryWarnsPersistentlyAndTheZipClearsTheWarning() = runTest {
        val store = SessionStore(storeDir, rename = { from, to -> if (from.name.endsWith(".ens.part")) false else from.renameTo(to) })
        val p = generate(load(start(store)))
        assertEquals(4, p.state.ensemble!!.actualCount)
        assertTrue(p.state.ensembleUnsaved)
        assertTrue(p.state.message!!.isError && p.state.message!!.text.contains("Export all candidates (ZIP)"))
        p.controller.selectCandidate("candidate-001")
        assertTrue("the warning survives later messages", p.state.message!!.text.contains("could not be saved"))
        assertTrue(storeFiles().none { it.startsWith("ens-") })
        // Exporting one candidate does not make the others safe.
        export(p, ExportChoice.SELECTED_CANDIDATE)
        assertTrue(p.state.ensembleUnsaved)
        export(p, ExportChoice.ALL_CANDIDATES)
        assertFalse(p.state.ensembleUnsaved)
        assertFalse(p.state.message!!.isError)
        // The source itself was saved, so a restart brings back the source but honestly no candidates.
        val b = start()
        b.backend.analyzeCalls.single().result.complete(D.sourceSnapshot()); advanceUntilIdle()
        assertNull(b.state.ensemble)
        assertNotNull(b.state.structure)
    }

    @Test fun withoutRecoveryTheEnsembleIsSimplyInMemory() = runTest {
        val p = generate(load(start(store = null)))
        assertFalse(p.state.ensembleUnsaved)
        assertFalse(p.state.message!!.isError)
        assertEquals(4, p.state.ensemble!!.actualCount)
    }

    @Test fun anEnsembleAboveTheStoreLimitStaysInMemoryWithAWarning() = runTest {
        val store = SessionStore(storeDir, maxEnsembleBytes = 1000)
        val p = generate(load(start(store)))
        assertEquals(4, p.state.ensemble!!.actualCount)
        assertTrue(p.state.ensembleUnsaved)
        assertTrue(storeFiles().none { it.startsWith("ens-") })
    }

    // ---- version-1 (legacy committed) sessions -----------------------------------------------------------------

    private fun writeV1(commit: Boolean): String {
        val id = "0123456789abcdef0123456789abcdef"
        storeDir.mkdirs()
        val src = TestData.SIMPLE_CIF.toByteArray()
        File(storeDir, "src-$id.cif").writeBytes(src)
        val meta = JSONObject().put("v", 1).put("id", id).put("sourceName", "dap4.cif.gz").put("sourceBytes", src.size).put("committed", commit)
        if (commit) {
            val c = TestData.commitJson().toByteArray()
            File(storeDir, "commit-$id.json").writeBytes(c)
            meta.put("commitBytes", c.size)
        } else meta.put("commitBytes", 0)
        File(storeDir, "meta.json").writeText(meta.toString())
        return id
    }

    @Test fun aVersion1CommittedSessionIsRestoredAsALegacyCommitAndUpgradedWhenCandidatesAreAdded() = runTest {
        val id = writeV1(commit = true)
        val a = start()
        a.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString()); advanceUntilIdle()
        val s = a.state
        assertTrue(s.committed); assertEquals(Showing.LEGACY_COMMIT, s.showing)
        assertEquals(TestData.CIF_TEXT, s.exportCif)
        assertEquals(2, s.structure!!.revision); assertEquals(1, s.loaded!!.revision)
        assertNull(s.ensemble); assertNull(s.selectedCandidateId)
        assertEquals(listOf(ExportChoice.LEGACY_COMMIT), s.availableExports)
        assertFalse(s.message!!.isError && !s.message!!.text.contains("Restored"))
        val (name, bytes) = export(a, null) // the legacy default
        assertEquals("dap4-major.cif", name)
        assertEquals(TestData.CIF_TEXT, String(bytes))

        a.controller.selectOriginal()
        assertEquals(s.loaded, a.state.structure)
        a.controller.selectCommitted()
        assertEquals(Showing.LEGACY_COMMIT, a.state.showing)

        // Generating from the restored source keeps the commit and rewrites the record as version 2.
        val src = TestData.SIMPLE_CIF
        generate(a, D.ENUMERATE_4, D.json(D.ENUMERATE_4, sourceText = src))
        assertEquals("generation does not change the view", Showing.LEGACY_COMMIT, a.state.showing)
        assertEquals(2, JSONObject(File(storeDir, "meta.json").readText()).getInt("v"))
        assertTrue(File(storeDir, "commit-$id.json").isFile)

        val b = start()
        b.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString()); advanceUntilIdle()
        assertTrue(b.state.committed); assertEquals(4, b.state.ensemble!!.actualCount)
        assertEquals(listOf(ExportChoice.ALL_CANDIDATES, ExportChoice.LEGACY_COMMIT), b.state.availableExports)
        assertNull(b.state.selectedCandidateId)
    }

    @Test fun aVersion1SessionWithoutACommitIsJustTheSource() = runTest {
        writeV1(commit = false)
        val a = start()
        a.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString()); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertFalse(a.state.committed); assertEquals(Showing.ORIGINAL, a.state.showing)
        assertTrue(a.state.availableExports.isEmpty())
        assertTrue(a.state.canGenerate)
    }

    @Test fun aVersion1RecordWithADamagedCommitStillRestoresTheSourceAndSaysSo() = runTest {
        val id = writeV1(commit = true)
        File(storeDir, "commit-$id.json").writeText("{")
        val a = start()
        a.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString()); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertFalse(a.state.committed)
        assertTrue(a.state.message!!.isError && a.state.message!!.text.contains("Commit again"))
    }

    @Test fun aTamperedEnsembleNameInTheRecordIsIgnoredAndNeverFollowedOutOfTheFolder() = runTest {
        val id = writeV1(commit = false)
        val meta = JSONObject(File(storeDir, "meta.json").readText()).put("v", 2).put("ensemble", "../../escape.json").put("ensembleBytes", 10)
        File(storeDir, "meta.json").writeText(meta.toString())
        File(tmp.root, "escape.json").writeText("{}")
        val a = start()
        a.backend.analyzeCalls.single().result.complete(TestData.disorderedSnapshot().toString()); advanceUntilIdle()
        assertNull(a.state.ensemble)
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertTrue(File(tmp.root, "escape.json").isFile)
        assertTrue(File(storeDir, "src-$id.cif").isFile)
    }
}
