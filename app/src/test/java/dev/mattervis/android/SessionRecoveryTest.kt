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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * "Process death" is simulated by abandoning one controller (its in-memory state is simply gone) and building
 * a new one over the same directories with a fresh backend, exactly what a restarted process does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val storeDir get() = File(tmp.root, "session")
    private val tempDir get() = File(tmp.root, "cif")

    private class Process(val backend: GatedBackend, val controller: SessionController) {
        val state get() = controller.state.value
    }

    private fun TestScope.start(storeDirOverride: File? = null, store: SessionStore = SessionStore(storeDirOverride ?: storeDir)): Process {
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

    private fun TestScope.startWithoutRecovery(): Process {
        val backend = GatedBackend()
        val controller = SessionController(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            io = StandardTestDispatcher(testScheduler),
            tempDir = tempDir,
            backend = backend,
            store = null,
        )
        advanceUntilIdle()
        return Process(backend, controller)
    }

    private fun TestScope.export(p: Process): String {
        assertNotNull(p.controller.beginExport())
        val sink = ByteArrayOutputStream()
        p.controller.finishExport { sink }
        advanceUntilIdle()
        return sink.toString("UTF-8")
    }

    private fun TestScope.failRestore(p: Process, cause: Throwable) {
        p.backend.analyzeCalls.last().result.completeExceptionally(cause)
        advanceUntilIdle()
    }

    private fun storeFiles() = storeDir.list()?.sorted() ?: emptyList()

    private fun cif(text: String) = { ByteArrayInputStream(text.toByteArray()) }

    private fun TestScope.load(p: Process, name: String, text: String, snapshot: String): Process {
        p.controller.load(name, cif(text))
        advanceUntilIdle()
        p.backend.analyzeCalls.last().result.complete(snapshot)
        advanceUntilIdle()
        return p
    }

    private fun TestScope.commit(p: Process, json: String = TestData.commitJson()) {
        p.controller.commit(); advanceUntilIdle()
        p.backend.commitCalls.last().result.complete(json); advanceUntilIdle()
    }

    private val disordered get() = TestData.disorderedSnapshot().toString()

    @Test fun loadedDocumentIsRebuiltAfterProcessDeath() = runTest {
        val a = load(start(), "dap4.cif", TestData.SIMPLE_CIF, disordered)
        assertTrue(a.state.canCommit)

        val b = start() // new process; nothing in memory
        assertEquals(SessionController.Phase.LOADING, b.state.phase)
        val path = b.backend.analyzeCalls.single().path
        assertEquals("analysis reads the private copy, not a cache temp file", storeDir, File(path).parentFile)
        assertEquals(TestData.SIMPLE_CIF, File(path).readText())
        b.backend.analyzeCalls[0].result.complete(disordered)
        advanceUntilIdle()

        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertEquals("dap4.cif", b.state.sourceName)
        assertEquals(listOf("1", "2", "10"), b.state.structure!!.groups)
        assertEquals(b.state.structure, b.state.loaded)
        assertTrue(b.state.canCommit)
        assertFalse(b.state.committed)
        assertTrue(b.state.message!!.text.contains("Restored"))
        assertFalse(b.state.message!!.isError)
    }

    @Test fun committedResultAndExportSurviveProcessDeath() = runTest {
        val a = load(start(), "dap4.cif.gz", TestData.SIMPLE_CIF, disordered)
        val committedSnapshot = TestData.snapshot(listOf(TestData.site("C", 0.0, 0.0, 0.0)), revision = 2)
        commit(a, TestData.commitJson(committedSnapshot))
        assertTrue(a.state.canExport)

        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        assertTrue(b.state.committed)
        assertEquals(2, b.state.structure!!.revision)
        assertEquals("analysis facts still compare against the file as loaded", 5, b.state.loaded!!.sites.size)
        assertEquals(TestData.CIF_TEXT, b.state.exportCif)
        assertEquals("dap4-major.cif", b.controller.beginExport())
        val sink = ByteArrayOutputStream()
        b.controller.finishExport { sink }
        advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
        assertEquals("no second analysis or commit was needed", 0, b.backend.commitCalls.size)
    }

    @Test fun restoredSessionCanStillCommitFromThePrivateCopy() = runTest {
        load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        commit(b)
        assertEquals(b.backend.analyzeCalls[0].path, b.backend.commitCalls.single().path)
        assertTrue(b.state.canExport)
        assertEquals("the new commit is persisted too", 2, start().let { c ->
            c.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle(); c.state.structure!!.revision
        })
    }

    @Test fun newDocumentReplacesTheRecordSoTheOldOneCannotComeBack() = runTest {
        val a = load(start(), "first.cif", "data_first\n_cell_length_a 1\n", disordered)
        commit(a)
        load(a, "second.cif", "data_second\n_cell_length_a 2\n", TestData.orderedSnapshot().toString())

        val b = start()
        assertEquals("data_second\n_cell_length_a 2\n", File(b.backend.analyzeCalls.single().path).readText())
        b.backend.analyzeCalls[0].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals("second.cif", b.state.sourceName)
        assertFalse("the first file's commit must not follow the second", b.state.committed)
        assertNull(b.state.exportCif)
        assertEquals(1, storeDir.listFiles()!!.count { it.name.startsWith("src-") })
    }

    @Test fun failedReplacementKeepsTheOldRecordAndItsCommitAcrossProcessDeath() = runTest {
        val a = load(start(), "good.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        val before = storeFiles()
        a.controller.load("empty.cif", cif("")); advanceUntilIdle() // rejected before Python
        assertNotNull(a.state.structure)
        assertTrue(a.state.canExport)
        assertEquals("nothing was deleted or rewritten", before, storeFiles())

        val b = start() // process death after the failed pick
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals("good.cif", b.state.sourceName)
        assertTrue(b.state.committed)
        assertEquals(TestData.CIF_TEXT, export(b))
    }

    @Test fun processDeathWhileTheCandidateIsStillLoadingRestoresTheOldSession() = runTest {
        val a = load(start(), "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        commit(a)
        a.controller.load("new.cif", cif("data_new\n_cell_length_a 2\n")); advanceUntilIdle()
        // the candidate's analysis never finishes; the process dies here
        val b = start()
        assertEquals("data_old\n_cell_length_a 1\n", File(b.backend.analyzeCalls.single().path).readText())
        b.backend.analyzeCalls[0].result.complete(disordered); advanceUntilIdle()
        assertEquals("old.cif", b.state.sourceName)
        assertTrue(b.state.committed)
        assertEquals("the abandoned candidate's temp copy was purged on launch", emptyList<File>(), tempDir.listFiles()?.toList() ?: emptyList<File>())
    }

    @Test fun processDeathAfterASuccessfulReplacementRestoresTheNewSessionOnly() = runTest {
        val a = load(start(), "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        commit(a)
        load(a, "new.cif", "data_new\n_cell_length_a 2\n", TestData.orderedSnapshot().toString())
        assertEquals("exactly one record", 1, storeDir.listFiles()!!.count { it.name.startsWith("src-") })
        assertEquals(0, storeDir.listFiles()!!.count { it.name.startsWith("commit-") })

        val b = start()
        assertEquals("data_new\n_cell_length_a 2\n", File(b.backend.analyzeCalls.single().path).readText())
        b.backend.analyzeCalls[0].result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        assertEquals("new.cif", b.state.sourceName)
        assertFalse(b.state.committed)
    }

    @Test fun replacementThatCannotBeSavedKeepsTheOldRecordAndWarns() = runTest {
        // Source cap admits the old (short) CIF but not the new one.
        val old = "data_old\n_cell_length_a 1\n"
        val a = start(store = SessionStore(storeDir, maxSourceBytes = old.length.toLong()))
        load(a, "old.cif", old, disordered)
        commit(a)
        val before = storeFiles()
        load(a, "big.cif", "data_big\n_cell_length_a 1234567890\n", TestData.orderedSnapshot().toString())
        assertEquals("big.cif", a.state.sourceName)
        assertTrue(a.state.recoveryUnsaved)
        assertTrue(a.state.message!!.text.contains(warning))
        assertEquals("the previous recovery record is not destroyed by a failed save", before, storeFiles())
        a.controller.commit(); advanceUntilIdle()
        a.backend.commitCalls.last().result.complete(TestData.commitJson()); advanceUntilIdle()
        assertTrue(a.state.message!!.text.contains("Export the CIF now"))
        assertEquals("a commit of the new session is never written onto the old record", before, storeFiles())

        val b = start() // the old document, honestly, with its own commit
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals("old.cif", b.state.sourceName)
        assertTrue(b.state.committed)
    }

    @Test fun renameFailureWhileSavingTheCandidateKeepsTheOldRecordIntact() = runTest {
        var failRenames = false
        val store = SessionStore(storeDir, rename = { from, to -> if (failRenames) false else from.renameTo(to) })
        val a = start(store = store)
        load(a, "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        commit(a)
        val before = storeFiles()
        failRenames = true
        load(a, "new.cif", "data_new\n_cell_length_a 2\n", TestData.orderedSnapshot().toString())
        failRenames = false
        assertEquals("new.cif", a.state.sourceName)
        assertTrue(a.state.recoveryUnsaved)
        assertEquals("no staged leftovers and the old record untouched", before, storeFiles())

        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals("old.cif", b.state.sourceName)
        assertTrue(b.state.committed)
    }

    @Test fun metaRenameFailureMidSwapLeavesTheOldRecordRestorable() = runTest {
        // Only the meta.json swap fails: the new source was staged but must be rolled back.
        var failMeta = false
        val store = SessionStore(storeDir, rename = { from, to -> if (failMeta && from.name == "meta.part") false else from.renameTo(to) })
        val a = start(store = store)
        load(a, "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        val before = storeFiles()
        failMeta = true
        load(a, "new.cif", "data_new\n_cell_length_a 2\n", TestData.orderedSnapshot().toString())
        assertTrue(a.state.recoveryUnsaved)
        assertEquals(before, storeFiles())
        val b = start()
        assertEquals("data_old\n_cell_length_a 1\n", File(b.backend.analyzeCalls.single().path).readText())
    }
    @Test fun staleLoadNeverBecomesTheRecord() = runTest {
        val a = start()
        a.controller.load("first.cif", cif("data_first\n_cell_length_a 1\n")); advanceUntilIdle()
        a.controller.load("second.cif", cif("data_second\n_cell_length_a 2\n")); advanceUntilIdle()
        a.backend.analyzeCalls[0].result.complete(TestData.orderedSnapshot().toString()) // late, stale
        advanceUntilIdle()
        a.backend.analyzeCalls[1].result.complete(disordered)
        advanceUntilIdle()

        val b = start()
        assertEquals("data_second\n_cell_length_a 2\n", File(b.backend.analyzeCalls.single().path).readText())
        assertEquals(1, storeDir.listFiles()!!.count { it.name.startsWith("src-") })
    }

    @Test fun staleCommitIsNotPersistedAgainstTheNewDocument() = runTest {
        val a = load(start(), "first.cif", "data_first\n_cell_length_a 1\n", disordered)
        a.controller.commit(); advanceUntilIdle()
        a.controller.load("second.cif", cif("data_second\n_cell_length_a 2\n")); advanceUntilIdle()
        a.backend.commitCalls[0].result.complete(TestData.commitJson()); advanceUntilIdle()
        a.backend.analyzeCalls[1].result.complete(disordered); advanceUntilIdle()

        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        assertEquals("second.cif", b.state.sourceName)
        assertFalse(b.state.committed)
        assertNull(b.state.exportCif)
    }

    @Test fun deliberateExitClearsTheRecord() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        a.controller.release() // ViewModel.onCleared: the user left; unlike process death
        advanceUntilIdle()
        val b = start()
        assertEquals(SessionController.Phase.IDLE, b.state.phase)
        assertEquals(0, b.backend.analyzeCalls.size)
        assertEquals(emptyList<File>(), storeDir.listFiles()?.toList() ?: emptyList<File>())
    }

    @Test fun releaseDuringLoadDoesNotLeaveALateRecord() = runTest {
        val a = start()
        a.controller.load("a.cif", cif(TestData.SIMPLE_CIF)); advanceUntilIdle()
        a.controller.release()
        a.backend.analyzeCalls[0].result.complete(disordered)
        advanceUntilIdle()
        assertEquals(emptyList<File>(), storeDir.listFiles()?.toList() ?: emptyList<File>())
    }

    @Test fun damagedCommitPayloadRestoresTheLoadedFileAndAllowsRecommit() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        storeDir.listFiles()!!.single { it.name.startsWith("commit-") }.writeText("{")

        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertFalse(b.state.committed)
        assertNull("no export is offered from a payload that cannot be verified", b.state.exportCif)
        assertTrue(b.state.canCommit)
    }

    @Test fun truncatedSourceIsNotRestoredAndNotShown() = runTest {
        load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        storeDir.listFiles()!!.single { it.name.startsWith("src-") }.writeText("data_cut")
        val b = start()
        assertEquals(SessionController.Phase.IDLE, b.state.phase)
        assertEquals(0, b.backend.analyzeCalls.size)
        assertNull(b.state.structure)
    }

    @Test fun analysisFailureOnRestoreShowsAnErrorAndDropsTheRecord() = runTest {
        load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        val b = start()
        b.backend.analyzeCalls.single().result.complete("""{"error": "Invalid CIF: boom"}""")
        advanceUntilIdle()
        assertEquals(SessionController.Phase.IDLE, b.state.phase)
        assertNull(b.state.structure)
        assertTrue(b.state.message!!.isError)
        assertTrue(b.state.message!!.text.contains("boom"))

        val c = start()
        assertEquals("a failed restore does not loop on every start", 0, c.backend.analyzeCalls.size)
    }

    @Test fun userLoadDuringRestoreWaitsForItAndThenReplacesItOnSuccess() = runTest {
        load(start(), "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        val b = start() // restore of old.cif is in flight (analysis gated)
        b.controller.load("new.cif", cif("data_new\n_cell_length_a 2\n")); advanceUntilIdle()
        assertEquals("the candidate does not touch the record while the restore runs", 1, b.backend.analyzeCalls.size)
        b.backend.analyzeCalls[0].result.complete(disordered) // restore finishes first
        advanceUntilIdle()
        assertEquals("old.cif", b.state.sourceName)
        assertTrue(b.state.loadingCandidate)
        b.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals("new.cif", b.state.sourceName)
        assertEquals(0, b.state.structure!!.groups.size)

        val c = start()
        assertEquals("data_new\n_cell_length_a 2\n", File(c.backend.analyzeCalls.single().path).readText())
    }

    @Test fun userLoadDuringRestoreThatFailsKeepsTheRestoredSession() = runTest {
        load(start(), "old.cif", "data_old\n_cell_length_a 1\n", disordered)
        val b = start()
        b.controller.load("empty.cif", cif("")); advanceUntilIdle()
        b.backend.analyzeCalls[0].result.complete(disordered); advanceUntilIdle()
        assertEquals("old.cif", b.state.sourceName)
        assertNotNull(b.state.structure)
        assertFalse(b.state.loadingCandidate)
        assertTrue(b.state.message!!.isError)
        assertEquals(1, storeDir.listFiles()!!.count { it.name.startsWith("src-") })
    }
    @Test fun layerSelectionAndRotationStayInMemoryAndPersistenceDoesNotChangeBehaviour() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        a.controller.selectLayer(Layer.OPERATE)
        a.controller.select(".", "2")
        advanceUntilIdle()
        assertEquals(Layer.OPERATE, a.state.layer)
        assertEquals("2", a.state.selection.groupOf("."))
        assertEquals("no extra Python work for view-only changes", 1, a.backend.analyzeCalls.size)
        assertEquals(0, a.backend.commitCalls.size)
    }

    @Test fun storeFailureNeverBreaksNormalLoadAndCommit() = runTest {
        val blocker = File(tmp.root, "blocker").also { it.writeText("x") }
        val a = start(File(blocker, "session"))
        load(a, "a.cif", TestData.SIMPLE_CIF, disordered)
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertEquals("falls back to the cache temp file", tempDir, File(a.backend.analyzeCalls.single().path).parentFile)
        commit(a)
        assertTrue(a.state.canExport)
        assertNotNull(a.state.exportCif)
    }

    @Test fun cacheTempPurgeNeverTouchesThePrivateRecord() = runTest {
        load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        tempDir.mkdirs()
        File(tempDir, "cif-leftover.cif").writeText("x")
        val b = start()
        assertFalse(File(tempDir, "cif-leftover.cif").exists())
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
    }

    // ---- persistence write / cap failures must be visible, never silent ----

    private val warning = "could not be saved for recovery"

    @Test fun successfulPersistenceShowsNoRecoveryWarning() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        a.controller.select(".", "2")
        assertFalse(a.state.recoveryUnsaved)
        assertFalse(a.state.message?.text.orEmpty().contains(warning))
        assertNull(a.state.message)
    }

    @Test fun recoveryDisabledNeverWarns() = runTest {
        val a = startWithoutRecovery()
        load(a, "a.cif", TestData.SIMPLE_CIF, disordered)
        assertFalse(a.state.recoveryUnsaved)
        assertFalse(a.state.message!!.isError)
        commit(a)
        assertFalse(a.state.recoveryUnsaved)
        assertFalse(a.state.message!!.text.contains("recovery"))
        a.controller.select(".", "2")
        assertNull(a.state.message)
        assertEquals(TestData.CIF_TEXT, export(a))
        assertFalse(a.state.message!!.isError)
    }

    @Test fun sourceThatCannotBeSavedKeepsTheSessionUsableAndWarnsUntilExported() = runTest {
        val a = start(store = SessionStore(storeDir, maxSourceBytes = 4)) // source size cap exceeded
        load(a, "big.cif", TestData.SIMPLE_CIF, disordered)
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertTrue(a.state.canCommit)
        assertTrue(a.state.recoveryUnsaved)
        assertTrue(a.state.message!!.isError)
        assertTrue(a.state.message!!.text.contains(warning))
        assertEquals(emptyList<String>(), storeFiles())

        a.controller.select(".", "2") // ordinary activity must not hide the warning
        assertTrue(a.state.message!!.text.contains(warning))

        commit(a)
        assertTrue(a.state.canExport)
        assertTrue(a.state.message!!.text.contains(warning))
        assertTrue("prompts to export the committed CIF", a.state.message!!.text.contains("Export the CIF now"))

        assertEquals(TestData.CIF_TEXT, export(a))
        assertFalse("the committed CIF is safe once exported", a.state.recoveryUnsaved)
        assertEquals("CIF exported.", a.state.message!!.text)
    }

    @Test fun commitThatCannotBeSavedWarnsAndPromptsExportButSourceStillRecovers() = runTest {
        val a = start(store = SessionStore(storeDir, maxCommitBytes = 16)) // commit payload cap exceeded
        load(a, "a.cif", TestData.SIMPLE_CIF, disordered)
        assertFalse("the source itself was saved", a.state.recoveryUnsaved)
        commit(a)
        assertTrue(a.state.canExport)
        assertTrue(a.state.recoveryUnsaved)
        assertTrue(a.state.message!!.text.contains("Committed major component"))
        assertTrue(a.state.message!!.text.contains(warning))
        assertTrue(a.state.message!!.text.contains("Export the CIF now"))
        assertEquals("the in-memory commit is exactly what upstream returned", TestData.CIF_TEXT, a.state.exportCif)

        val b = start() // process death: only the source can come back, and the commit is honestly gone
        b.backend.analyzeCalls.single().result.complete(disordered)
        advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertFalse(b.state.committed)
        assertFalse(b.state.recoveryUnsaved)
    }

    @Test fun commitWriteFailureBecauseTheRecordVanishedIsReported() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        assertFalse(a.state.recoveryUnsaved)
        storeDir.listFiles()!!.forEach { it.delete() } // e.g. storage cleared under the app
        commit(a)
        assertTrue(a.state.canExport)
        assertTrue(a.state.recoveryUnsaved)
        assertTrue(a.state.message!!.text.contains("Export the CIF now"))
    }

    @Test fun unwritableStoreWarnsOnLoad() = runTest {
        val blocker = File(tmp.root, "blocker").also { it.writeText("x") }
        val a = start(File(blocker, "session"))
        load(a, "a.cif", TestData.SIMPLE_CIF, disordered)
        assertEquals(SessionController.Phase.READY, a.state.phase)
        assertTrue(a.state.message!!.text.contains(warning))
        a.controller.load("b.cif", cif(TestData.SIMPLE_CIF)); advanceUntilIdle()
        a.backend.analyzeCalls[1].result.complete(disordered); advanceUntilIdle()
        assertEquals("b.cif", a.state.sourceName)
        assertTrue("b.cif could not be saved either", a.state.recoveryUnsaved)
    }

    // ---- transient restore failures must not destroy a valid record ----

    private fun TestScope.committedThenKilled(): Pair<String, List<String>> {
        val a = load(start(), "dap4.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        return TestData.CIF_TEXT to storeFiles()
    }

    @Test fun transientRestoreFailureKeepsTheRecordAndRetryRecoversTheExactCommit() = runTest {
        val (cifText, filesBefore) = committedThenKilled()
        val b = start()
        failRestore(b, IllegalStateException("Python start failed: out of memory"))
        assertEquals(SessionController.Phase.IDLE, b.state.phase)
        assertTrue(b.state.message!!.isError)
        assertTrue(b.state.message!!.text.contains("still saved"))
        assertTrue(b.state.canRetryRestore)
        assertEquals("nothing was deleted", filesBefore, storeFiles())

        b.controller.retryRestore(); advanceUntilIdle()
        assertEquals(SessionController.Phase.LOADING, b.state.phase)
        assertFalse(b.state.canRetryRestore)
        b.backend.analyzeCalls[1].result.complete(disordered); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertTrue(b.state.committed)
        assertFalse(b.state.canRetryRestore)
        assertEquals(cifText, b.state.exportCif)
        assertEquals("dap4-major.cif", b.controller.beginExport())
        b.controller.cancelExport()
        assertEquals(cifText, export(b))
        assertEquals("no recommit was needed", 0, b.backend.commitCalls.size)
    }

    @Test fun retryRecoveryActionIsShownOnlyWhenRetryableAndDisabledWhileBusy() = runTest {
        committedThenKilled()
        val b = start()
        assertFalse("hidden while the first restore runs", b.state.showRetryRecovery)
        b.backend.analyzeCalls.single().result.complete("""{"error": "Analysis failed: MemoryError"}""")
        advanceUntilIdle()
        assertTrue(b.state.showRetryRecovery)
        assertTrue(b.state.enableRetryRecovery)

        b.controller.retryRestore(); advanceUntilIdle()
        assertTrue("busy: hidden or disabled", !b.state.showRetryRecovery && !b.state.enableRetryRecovery)
        b.backend.analyzeCalls[1].result.complete(disordered); advanceUntilIdle()
        assertFalse("hidden after a successful restore", b.state.showRetryRecovery)
    }

    @Test fun transientRestoreFailureSurvivesRestartAndLeavingTheScreen() = runTest {
        val (cifText, filesBefore) = committedThenKilled()
        val b = start()
        failRestore(b, RuntimeException("resource pressure"))
        b.controller.release() // user leaves after the error: ViewModel.onCleared
        advanceUntilIdle()
        assertEquals("teardown keeps an unrecovered record", filesBefore, storeFiles())

        val c = start() // next launch retries on its own
        c.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertTrue(c.state.committed)
        assertEquals(cifText, export(c))
    }

    @Test fun leavingWhileRestoreIsStillRunningKeepsTheRecord() = runTest {
        val (_, filesBefore) = committedThenKilled()
        val b = start() // analysis gated, restore in flight
        b.controller.release(); advanceUntilIdle()
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals(filesBefore, storeFiles())
        val c = start()
        c.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertTrue(c.state.committed)
    }

    @Test fun recoveredSessionIsClearedByDeliberateExitAsBefore() = runTest {
        committedThenKilled()
        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        b.controller.release(); advanceUntilIdle()
        assertEquals(emptyList<String>(), storeFiles())
    }

    @Test fun unclassifiedAnalysisErrorOnRestoreIsKeptNotDiscarded() = runTest {
        committedThenKilled()
        val before = storeFiles()
        val b = start()
        b.backend.analyzeCalls.single().result.complete("""{"error": "Analysis failed: MemoryError"}""")
        advanceUntilIdle()
        assertTrue(b.state.canRetryRestore)
        assertTrue(b.state.message!!.text.contains("MemoryError"))
        assertEquals(before, storeFiles())
    }

    @Test fun invalidCifOnRestoreIsDiscardedAndDoesNotOfferRetry() = runTest {
        committedThenKilled()
        val b = start()
        b.backend.analyzeCalls.single().result.complete("""{"error": "Invalid CIF: _cell_length_a missing"}""")
        advanceUntilIdle()
        assertFalse(b.state.canRetryRestore)
        assertTrue(b.state.message!!.text.contains("discarded"))
        assertEquals(emptyList<String>(), storeFiles())
    }

    @Test fun retryIsIgnoredWhenNothingIsPending() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        a.controller.retryRestore(); advanceUntilIdle()
        assertEquals(1, a.backend.analyzeCalls.size)
        assertEquals(SessionController.Phase.READY, a.state.phase)
    }

    @Test fun failedPickKeepsAKeptRecordAndRetryStillWorks() = runTest {
        committedThenKilled()
        val b = start()
        failRestore(b, RuntimeException("transient"))
        val files = storeFiles()
        b.controller.load("empty.cif", cif("")); advanceUntilIdle() // user's choice fails before Python
        assertTrue("the kept record is still retryable after a failed pick", b.state.canRetryRestore)
        assertTrue(b.state.message!!.isError)
        assertEquals("a failed replacement does not destroy the kept record", files, storeFiles())
        b.controller.retryRestore(); advanceUntilIdle()
        b.backend.analyzeCalls[1].result.complete(disordered); advanceUntilIdle()
        assertTrue(b.state.committed)

        val c = start()
        assertEquals(1, c.backend.analyzeCalls.size)
    }

    @Test fun userLoadWhileAKeptRecordAwaitsRetryThenLeavingClearsIt() = runTest {
        committedThenKilled()
        val b = start()
        failRestore(b, RuntimeException("transient"))
        load(b, "new.cif", "data_new\n_cell_length_a 2\n", TestData.orderedSnapshot().toString())
        b.controller.release(); advanceUntilIdle()
        assertEquals("the user's own session is cleared on exit", emptyList<String>(), storeFiles())
    }

    @Test fun damagedCommitPayloadIsReportedNotSilentlyDropped() = runTest {
        val a = load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        commit(a)
        storeDir.listFiles()!!.single { it.name.startsWith("commit-") }.writeText("{")
        val b = start()
        b.backend.analyzeCalls.single().result.complete(disordered); advanceUntilIdle()
        assertEquals(SessionController.Phase.READY, b.state.phase)
        assertFalse(b.state.committed)
        assertTrue(b.state.message!!.isError)
        assertTrue(b.state.message!!.text.contains("damaged"))
    }

    @Test fun corruptMetaRecordIsDiscardedAndNothingIsShown() = runTest {
        load(start(), "a.cif", TestData.SIMPLE_CIF, disordered)
        File(storeDir, "meta.json").writeText("not json")
        val b = start()
        assertEquals(0, b.backend.analyzeCalls.size)
        assertEquals(SessionController.Phase.IDLE, b.state.phase)
        assertFalse(b.state.canRetryRestore)
        assertEquals(emptyList<String>(), storeFiles())
    }
}
