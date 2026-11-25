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
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Fixture(val tempDir: File, test: TestScope) {
        val backend = GatedBackend()
        val controller = SessionController(
            // Not backgroundScope: advanceUntilIdle() deliberately skips background work.
            scope = CoroutineScope(StandardTestDispatcher(test.testScheduler) + SupervisorJob()),
            io = StandardTestDispatcher(test.testScheduler),
            tempDir = tempDir,
            backend = backend,
        )
        val state get() = controller.state.value
        fun tempFiles() = tempDir.listFiles()?.toList() ?: emptyList()
    }

    private fun TestScope.fixture() = Fixture(File(tmp.root, "cif"), this)

    private fun cif(text: String = TestData.SIMPLE_CIF) = { ByteArrayInputStream(text.toByteArray()) }

    private fun Fixture.loaded(snapshot: String = TestData.disorderedSnapshot().toString(), scope: TestScope): Fixture {
        controller.load("a.cif", cif())
        scope.advanceUntilIdle()
        backend.analyzeCalls.last().result.complete(snapshot)
        scope.advanceUntilIdle()
        return this
    }

    @Test fun loadShowsStructureAndDiscoversAllGroupsInOrder() = runTest {
        val f = fixture().loaded(scope = this)
        assertEquals(SessionController.Phase.READY, f.state.phase)
        // 0 and "." are ordered and never offered as selectable groups; numeric order, not lexicographic.
        assertEquals(listOf("1", "2", "10"), f.state.structure!!.groups)
        assertEquals(GroupSelection.ALL, f.state.selection)
        assertTrue(f.state.canCommit)
        assertFalse(f.state.canExport)
    }

    @Test fun gzipPickedFileIsDecompressedBeforePythonSeesIt() = runTest {
        val f = fixture()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(TestData.SIMPLE_CIF.toByteArray()) } }.toByteArray()
        f.controller.load("x.cif.gz") { ByteArrayInputStream(gz) }
        advanceUntilIdle()
        val path = f.backend.analyzeCalls.single().path
        assertEquals(TestData.SIMPLE_CIF, File(path).readText())
    }

    @Test fun selectingGroupsIsLocalAndRejectsUnknownGroups() = runTest {
        val f = fixture().loaded(scope = this)
        f.controller.select(".", "2")
        assertEquals("2", f.state.selection.groupOf("."))
        f.controller.select(".", "99")
        assertEquals("2", f.state.selection.groupOf("."))
        f.controller.showAllGroups()
        assertEquals(GroupSelection.ALL, f.state.selection)
        // Selection never goes back to Python.
        assertEquals(1, f.backend.analyzeCalls.size)
        assertEquals(0, f.backend.commitCalls.size)
    }

    @Test fun brokenFileKeepsTheOldSessionAndNeverPairsItWithTheNewFile() = runTest {
        val f = fixture().loaded(scope = this)
        val before = f.state.structure
        f.controller.load("empty.cif", cif(""))
        assertTrue("candidate in flight", f.state.loadingCandidate)
        assertEquals("the old structure stays visible while the candidate loads", before, f.state.structure)
        advanceUntilIdle()
        assertEquals(before, f.state.structure)
        assertEquals("a.cif", f.state.sourceName)
        assertEquals(SessionController.Phase.READY, f.state.phase)
        assertFalse(f.state.loadingCandidate)
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains("empty"))
        assertTrue("explains what is still open", f.state.message!!.text.contains("a.cif"))
        assertTrue(f.state.canCommit)
        // Only the old session's file remains; the rejected candidate left nothing behind.
        assertEquals(f.backend.analyzeCalls.single().path, f.tempFiles().single().absolutePath)
        assertEquals(1, f.backend.analyzeCalls.size) // Python never called for the bad file
    }

    @Test fun firstLoadFailureStillShowsACleanError() = runTest {
        val f = fixture()
        f.controller.load("empty.cif", cif(""))
        assertEquals(SessionController.Phase.LOADING, f.state.phase)
        advanceUntilIdle()
        assertNull(f.state.structure)
        assertEquals(SessionController.Phase.IDLE, f.state.phase)
        assertFalse(f.state.loadingCandidate)
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains("empty"))
        assertEquals(emptyList<File>(), f.tempFiles())
    }

    @Test fun unreadableFileReportsErrorAndKeepsTheOldSession() = runTest {
        val f = fixture().loaded(scope = this)
        f.controller.load("locked.cif") { throw SecurityException("revoked") }
        advanceUntilIdle()
        assertNotNull(f.state.structure)
        assertTrue(f.state.message!!.text.contains("Permission"))
        assertEquals(1, f.tempFiles().size)

        val g = fixture()
        g.controller.load("locked.cif") { throw SecurityException("revoked") }
        advanceUntilIdle()
        assertNull(g.state.structure)
        assertTrue(g.state.message!!.text.contains("Permission"))
        assertEquals(emptyList<File>(), g.tempFiles())
    }

    @Test fun pythonErrorAndMalformedJsonBothSurfaceAsErrors() = runTest {
        val f = fixture()
        f.controller.load("bad.cif", cif())
        advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete("""{"error": "Analysis failed: not a CIF"}""")
        advanceUntilIdle()
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains("not a CIF"))
        assertNull(f.state.structure)
        assertEquals(emptyList<File>(), f.tempFiles())

        f.controller.load("bad2.cif", cif())
        advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete("not json")
        advanceUntilIdle()
        assertTrue(f.state.message!!.isError)
        assertNull(f.state.structure)
    }

    @Test fun staleLoadResultIsIgnoredAndItsTempFileRemoved() = runTest {
        val f = fixture()
        f.controller.load("first.cif", cif())
        advanceUntilIdle()
        f.controller.load("second.cif", cif()) // supersedes first while Python still runs it
        advanceUntilIdle()

        // The first (stale) call finishes late with a different structure.
        f.backend.analyzeCalls[0].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertNull("stale result must not be shown", f.state.structure)
        assertEquals("second.cif", f.state.sourceName)

        f.backend.analyzeCalls[1].result.complete(TestData.disorderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals(3, f.state.structure!!.groups.size)
        assertEquals("second.cif", f.state.sourceName)
        assertEquals("only the live file remains", 1, f.tempFiles().size)
        assertEquals(f.backend.analyzeCalls[1].path, f.tempFiles().single().absolutePath)
    }

    @Test fun commitStoresUpstreamCifAndEnablesExport() = runTest {
        val f = fixture().loaded(scope = this)
        f.controller.commit()
        assertEquals(SessionController.Phase.COMMITTING, f.state.phase)
        assertFalse(f.state.canCommit)
        advanceUntilIdle()
        assertEquals(f.backend.analyzeCalls[0].path, f.backend.commitCalls.single().path)
        f.backend.commitCalls[0].result.complete(
            TestData.commitJson(TestData.snapshot(listOf(TestData.site("C", 0.0, 0.0, 0.0)), revision = 2))
        )
        advanceUntilIdle()
        assertTrue(f.state.committed)
        assertEquals(TestData.CIF_TEXT, f.state.exportCif)
        assertEquals(2, f.state.structure!!.revision)
        assertTrue(f.state.canExport)
        assertFalse("commit is final for this load", f.state.canCommit)
    }

    @Test fun failedOrInvalidCommitKeepsStructureAndOffersNoExport() = runTest {
        val bad = listOf(
            """{"error": "The installed MatterVis does not provide operate_commit_major_with_cif yet"}""",
            """{"snapshot": ${TestData.disorderedSnapshot()}}""",                       // no cif
            TestData.commitJson(cif = "   "),                                           // blank cif
            TestData.commitJson(cif = "_cell_length_a 5.0"),                            // no data_ block
            """{"cif": "data_x"}""",                                                    // no snapshot
            "garbage",
        )
        for (response in bad) {
            val f = fixture().loaded(scope = this)
            val before = f.state.structure
            f.controller.commit()
            advanceUntilIdle()
            f.backend.commitCalls.last().result.complete(response)
            advanceUntilIdle()
            assertTrue(response, f.state.message!!.isError)
            assertFalse(response, f.state.committed)
            assertNull(response, f.state.exportCif)
            assertFalse(response, f.state.canExport)
            assertEquals(response, before, f.state.structure)
            assertTrue("retry allowed: $response", f.state.canCommit)
        }
    }

    @Test fun commitFinishingWhileACandidateLoadsBelongsToTheOldSessionUntilTheCandidateIsAdopted() = runTest {
        val f = fixture().loaded(scope = this)
        f.controller.commit()
        advanceUntilIdle()
        f.controller.load("next.cif", cif())
        advanceUntilIdle()
        // Python is serialised: the commit result arrives before the candidate's analysis can even start.
        f.backend.commitCalls[0].result.complete(TestData.commitJson())
        advanceUntilIdle()
        assertTrue("the old session is still the live one", f.state.canExport)
        assertEquals("a.cif", f.state.sourceName)
        assertFalse("no second commit while a candidate loads", f.state.canCommit)

        f.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals("next.cif", f.state.sourceName)
        assertEquals(0, f.state.structure!!.groups.size)
        assertNull("commit from the old file must not leak export state", f.state.exportCif)
        assertFalse(f.state.committed)
    }

    @Test fun committedButUnexportedSessionSurvivesAFailedReplacementAndCanStillBeExported() = runTest {
        val f = fixture().committed(this)
        val structure = f.state.structure
        f.controller.load("next.cif", cif())
        advanceUntilIdle()
        f.backend.analyzeCalls[1].result.complete("""{"error": "Invalid CIF: no cell"}""")
        advanceUntilIdle()
        assertEquals(structure, f.state.structure)
        assertTrue(f.state.committed)
        assertTrue(f.state.canExport)
        assertTrue(f.state.message!!.isError)
        assertEquals("a-major.cif", f.controller.beginExport())
        val sink = ByteArrayOutputStream()
        f.controller.finishExport { sink }
        advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
    }

    @Test fun successfulReplacementSwitchesSessionAndDropsTheObsoleteTempFile() = runTest {
        val f = fixture().committed(this)
        f.controller.selectLayer(Layer.OPERATE)
        f.controller.setShowAxes(false)
        f.controller.select(".", "2")
        f.controller.load("next.cif", cif())
        advanceUntilIdle()
        assertEquals("the old session still has its choices while loading", "2", f.state.selection.groupOf("."))
        f.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals("next.cif", f.state.sourceName)
        assertNull(f.state.exportCif)
        assertFalse(f.state.committed)
        assertEquals(GroupSelection.ALL, f.state.selection)
        assertEquals(Layer.OPERATE, f.state.layer)
        assertFalse(f.state.showAxes)
        assertNull(f.controller.beginExport())
        assertEquals(f.backend.analyzeCalls[1].path, f.tempFiles().single().absolutePath)
    }

    @Test fun cancelledCandidateLeavesTheOldSessionUntouched() = runTest {
        val f = fixture().committed(this)
        f.controller.load("next.cif", cif())
        advanceUntilIdle()
        f.controller.cancelLoad()
        f.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertEquals("a.cif", f.state.sourceName)
        assertTrue(f.state.canExport)
        assertFalse(f.state.loadingCandidate)
        assertEquals("only the old session's file is left", 1, f.tempFiles().size)
        assertEquals(f.backend.analyzeCalls[0].path, f.tempFiles().single().absolutePath)
    }

    @Test fun cancellingTheOnlyLoadReturnsToTheEmptyState() = runTest {
        val f = fixture()
        f.controller.load("next.cif", cif())
        advanceUntilIdle()
        f.controller.cancelLoad()
        f.backend.analyzeCalls[0].result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        assertNull(f.state.structure)
        assertEquals(SessionController.Phase.IDLE, f.state.phase)
        assertEquals(emptyList<File>(), f.tempFiles())
    }

    @Test fun rapidSelectionsOnlyTheNewestCanReplaceTheOldSession() = runTest {
        val f = fixture().committed(this)
        f.controller.load("b.cif", cif()); advanceUntilIdle()
        f.controller.load("c.cif", cif()); advanceUntilIdle()
        f.controller.load("d.cif", cif()); advanceUntilIdle()
        assertEquals("the old session stays while candidates race", "a.cif", f.state.sourceName)
        assertTrue(f.state.canExport)
        f.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        assertEquals("a superseded candidate is never adopted", "a.cif", f.state.sourceName)
        f.backend.analyzeCalls.last().result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        assertEquals("d.cif", f.state.sourceName)
        assertEquals(1, f.tempFiles().size)
    }

    @Test fun newestCandidateFailingKeepsTheOldSessionEvenIfAnEarlierOneFinished() = runTest {
        val f = fixture().committed(this)
        f.controller.load("b.cif", cif()); advanceUntilIdle()
        f.controller.load("c.cif", cif()); advanceUntilIdle()
        f.backend.analyzeCalls[1].result.complete(TestData.orderedSnapshot().toString()); advanceUntilIdle()
        f.backend.analyzeCalls[2].result.complete("not json"); advanceUntilIdle()
        assertEquals("a.cif", f.state.sourceName)
        assertTrue(f.state.canExport)
        assertTrue(f.state.message!!.isError)
        assertEquals(1, f.tempFiles().size)
    }

    private fun Fixture.committed(scope: TestScope): Fixture {
        loaded(scope = scope)
        controller.commit(); scope.advanceUntilIdle()
        backend.commitCalls.last().result.complete(TestData.commitJson()); scope.advanceUntilIdle()
        return this
    }

    @Test fun exportWritesTheStoredUpstreamCifWithDerivedName() = runTest {
        val f = fixture().committed(this)
        assertEquals("a-major.cif", f.controller.beginExport())
        val sink = ByteArrayOutputStream()
        f.controller.finishExport(open = { sink })
        advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
        assertEquals("CIF exported.", f.state.message!!.text)
    }

    @Test fun staleExportNeverOpensTheDestination() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        f.controller.load("new.cif", cif())
        advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete(TestData.orderedSnapshot().toString())
        advanceUntilIdle()
        var opened = false
        f.controller.finishExport(open = { opened = true; ByteArrayOutputStream() })
        advanceUntilIdle()
        assertFalse("a stale save must not open (or truncate) the chosen document", opened)
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains("untouched"))
        assertNull(f.controller.beginExport())
    }

    @Test fun saveDialogOpenedBeforeAFailedReplacementStillExportsTheSameRevision() = runTest {
        val f = fixture().committed(this)
        assertEquals("a-major.cif", f.controller.beginExport())
        f.controller.load("new.cif", cif())
        advanceUntilIdle()
        f.backend.analyzeCalls.last().result.complete("""{"error": "Invalid CIF: boom"}""")
        advanceUntilIdle()
        val sink = ByteArrayOutputStream()
        f.controller.finishExport { sink }
        advanceUntilIdle()
        assertEquals(TestData.CIF_TEXT, sink.toString("UTF-8"))
    }
    @Test fun exportWithoutBeginExportIsRejected() = runTest {
        val f = fixture().committed(this)
        var opened = false
        f.controller.finishExport(open = { opened = true; ByteArrayOutputStream() })
        advanceUntilIdle()
        assertFalse(opened)
    }

    @Test fun exportWriteFailureIsReportedAndNothingIsDeleted() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        // finishExport has no delete/discard hook at all: failure can only be reported.
        f.controller.finishExport(open = { failing })
        advanceUntilIdle()
        assertTrue(f.state.message!!.isError)
        assertTrue(f.state.message!!.text.contains("disk full"))
        assertNotNull("export text is kept so the user can retry", f.state.exportCif)
    }

    @Test fun failureToOpenDestinationIsReported() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        f.controller.finishExport(open = { null })
        advanceUntilIdle()
        assertTrue(f.state.message!!.isError)
        assertNotNull(f.state.exportCif)
    }

    @Test fun mainActivityNeverDeletesDocuments() {
        val src = listOf("MainActivity.kt", "SessionController.kt").joinToString("\n") {
            File("src/main/java/dev/mattervis/android/$it").readText()
        }
        assertFalse(src.contains("deleteDocument"))
        assertFalse(src.contains("DocumentsContract"))
    }

    @Test fun cancellingSaveDialogLeavesExportAvailable() = runTest {
        val f = fixture().committed(this)
        f.controller.beginExport()
        f.controller.cancelExport()
        assertTrue(f.state.canExport)
    }
}
