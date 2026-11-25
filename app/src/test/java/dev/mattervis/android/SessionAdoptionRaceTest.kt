package dev.mattervis.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Real-thread regression for the adoption transaction: a "main" thread and a separate "io" thread, with latches
 * that hold the store write open while a newer pick (or release) arrives. No virtual time is used, because the
 * bug lives in the dispatcher hop back from io to main (prompt cancellation on resume).
 */
class SessionAdoptionRaceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val mainExec = Executors.newSingleThreadExecutor { Thread(it, "test-main") }
    private val ioExec = Executors.newSingleThreadExecutor { Thread(it, "test-io") }
    private val storeDir get() = File(tmp.root, "session")
    private val tempDir get() = File(tmp.root, "cif")

    @After fun shutdown() {
        mainExec.shutdownNow(); ioExec.shutdownNow()
    }

    private val snapshot get() = TestData.disorderedSnapshot().toString()

    /** Analyses "A" fine; fails "B" so the final in-memory session must be whatever A's adoption produced. */
    private class Backend(val failPath: (String) -> Boolean) : CifBackend {
        @Volatile var commitPath: String? = null
        override suspend fun analyze(path: String): String {
            if (failPath(path)) error("analysis failed")
            return TestData.disorderedSnapshot().toString()
        }
        override suspend fun commitMajorWithCif(path: String): String {
            commitPath = path
            return TestData.commitJson()
        }
    }

    private class Rig(val controller: SessionController, val main: java.util.concurrent.ExecutorService) {
        val state get() = controller.state.value
        fun onMain(block: () -> Unit) = main.submit(block).get(5, TimeUnit.SECONDS)
    }

    private fun rig(store: SessionStore, backend: CifBackend): Rig {
        val scope = CoroutineScope(mainExec.asCoroutineDispatcher() + SupervisorJob())
        val controller = SessionController(scope, ioExec.asCoroutineDispatcher(), tempDir, backend, store)
        return Rig(controller, mainExec)
    }

    private fun await(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!cond()) {
            check(System.nanoTime() < end) { "timeout waiting for: $what" }
            Thread.sleep(5)
        }
    }

    private fun cif(text: String) = { ByteArrayInputStream(text.toByteArray()) }

    /** A store whose first source copy-in rename blocks on the io thread until released. */
    private class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        @Volatile var armed = true
        val rename: (File, File) -> Boolean = { from, to ->
            if (armed && from.name.endsWith(".src.part")) {
                armed = false
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "gate never released" }
            }
            from.renameTo(to)
        }
    }

    @Test fun newerPickCancellingDuringTheStoreWriteStillAdoptsTheWrittenRecord() {
        val gate = Gate()
        val store = SessionStore(storeDir, rename = gate.rename)
        val r = rig(store, Backend { File(it).readText().contains("B-FILE") })
        r.onMain { r.controller.load("a.cif", cif(TestData.SIMPLE_CIF)) }
        assertTrue("store write started", gate.entered.await(10, TimeUnit.SECONDS))

        // Cancel the A job while it is suspended inside the NonCancellable store write.
        r.onMain { r.controller.load("b.cif", cif("data_b\n_cell_length_a 5.0\nB-FILE\n")) }
        gate.release.countDown()

        await("B finished (failed, so A must be what remains)") { !r.state.loadingCandidate }
        val s = r.state
        val onDisk = SessionStore(storeDir).read()
        assertNotNull("A's record was committed on disk", onDisk)
        assertEquals("a.cif", onDisk!!.record.sourceName)
        // The invariant: memory and disk agree, i.e. A was adopted.
        assertEquals("a.cif", s.sourceName)
        assertNotNull(s.structure)
        assertEquals(SessionController.Phase.READY, s.phase)
        assertTrue("still committable from the file the store now owns", s.canCommit)
        r.onMain { r.controller.commit() }
        await("commit done") { r.state.committed || r.state.commitFailed }
        assertTrue("commit works on the adopted record: ${r.state.message?.text}", r.state.committed)
        assertTrue("the adopted source file still exists", onDisk.record.sourceFile.isFile)
        assertTrue("no recovery warning", !r.state.recoveryUnsaved)
    }

    @Test fun releaseDuringTheStoreWriteLeavesNothingBehind() {
        val gate = Gate()
        val store = SessionStore(storeDir, rename = gate.rename)
        val r = rig(store, Backend { false })
        // Let the initial (empty) restore finish so a deliberate exit may clear the record.
        await("initial restore done") { !r.state.busy }
        r.onMain { r.controller.load("a.cif", cif(TestData.SIMPLE_CIF)) }
        assertTrue(gate.entered.await(10, TimeUnit.SECONDS))
        r.onMain { r.controller.release() }
        gate.release.countDown()
        Thread.sleep(300)
        await("settled") { true }
        assertNull2(SessionStore(storeDir).read())
        assertEquals("no state was adopted after release", null, r.state.structure)
    }

    private fun assertNull2(x: Any?) = org.junit.Assert.assertNull("record must be gone: $x", x)

    @Test fun failedCandidateKeepsThePreviousSessionAndItsPendingExport() {
        val store = SessionStore(storeDir)
        val r = rig(store, Backend { File(it).readText().contains("B-FILE") })
        r.onMain { r.controller.load("a.cif", cif(TestData.SIMPLE_CIF)) }
        await("A ready") { r.state.phase == SessionController.Phase.READY && !r.state.loadingCandidate }
        r.onMain { r.controller.commit() }
        await("committed") { r.state.committed }
        r.onMain { r.controller.beginExport() }
        r.onMain { r.controller.load("b.cif", cif("data_b\nB-FILE\n")) }
        await("B failed") { !r.state.loadingCandidate }
        assertEquals("a.cif", r.state.sourceName)
        assertTrue(r.state.canExport)
        assertEquals("a.cif", SessionStore(storeDir).read()!!.record.sourceName)
    }
}
