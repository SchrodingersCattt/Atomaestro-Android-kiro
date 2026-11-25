package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dir get() = File(tmp.root, "session")
    private fun temp(text: String = TestData.SIMPLE_CIF) = File(tmp.root, "t-${System.nanoTime()}.cif").also { it.writeText(text) }
    private fun names() = dir.list()?.sorted() ?: emptyList()

    @Test fun sourceRoundTripsAndTheTempFileIsConsumed() {
        val store = SessionStore(dir)
        val t = temp()
        val rec = store.saveSource(t, "a.cif.gz")!!
        assertFalse("temp is removed once the record is complete", t.exists())
        val back = SessionStore(dir).read()!! // a fresh instance, as after a process restart
        assertEquals("a.cif.gz", back.record.sourceName)
        assertEquals(TestData.SIMPLE_CIF, back.record.sourceFile.readText())
        assertEquals(rec.id, back.record.id)
        assertNull(back.commitJson)
        assertFalse(back.record.committed)
    }

    @Test fun commitRoundTripsAndIsBoundToItsRecord() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        val json = TestData.commitJson()
        assertFalse("a commit for another record id is refused", store.saveCommit("0".repeat(32), json))
        assertTrue(store.saveCommit(rec.id, json))
        val back = SessionStore(dir).read()!!
        assertEquals(json, back.commitJson)
        assertTrue(back.record.committed)
    }

    @Test fun newRecordReplacesTheOldOneAndLeavesNoStrayFiles() {
        val store = SessionStore(dir)
        val first = store.saveSource(temp("data_one\n_cell_length_a 1\n"), "one.cif")!!
        store.saveCommit(first.id, TestData.commitJson())
        val second = store.saveSource(temp("data_two\n_cell_length_a 2\n"), "two.cif")!!
        assertEquals(setOf("meta.json", "src-${second.id}.cif"), names().toSet())
        val back = store.read()!!
        assertEquals("two.cif", back.record.sourceName)
        assertNull("the old commit must not follow the new source", back.commitJson)
        assertFalse(store.saveCommit(first.id, TestData.commitJson()))
    }

    @Test fun truncatedOrMissingFilesAreRemovedNotRestored() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        rec.sourceFile.writeText("data_x") // size no longer matches meta
        assertNull(store.read())
        assertEquals("a damaged record is deleted", emptyList<String>(), names())

        val rec2 = store.saveSource(temp(), "b.cif")!!
        rec2.sourceFile.delete()
        assertNull(store.read())
        assertEquals(emptyList<String>(), names())
    }

    @Test fun damagedCommitFileFallsBackToTheSourceOnly() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        store.saveCommit(rec.id, TestData.commitJson())
        File(dir, "commit-${rec.id}.json").writeText("{") // truncated
        val back = store.read()!!
        assertNull(back.commitJson)
        assertTrue("the loss is reported, not silent", back.commitLost)
        assertFalse(back.record.committed)
        assertEquals(TestData.SIMPLE_CIF, back.record.sourceFile.readText())
    }

    @Test fun intactRecordsReportNoCommitLoss() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        assertFalse(store.read()!!.commitLost)
        store.saveCommit(rec.id, TestData.commitJson())
        assertFalse(store.read()!!.commitLost)
    }

    @Test fun commitForAVanishedRecordIsRefusedAndNothingIsLeftBehind() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        dir.listFiles()!!.forEach { it.delete() }
        assertFalse(store.saveCommit(rec.id, TestData.commitJson()))
        assertEquals(emptyList<String>(), names())
    }

    @Test fun commitPayloadThatIsNotAFileIsReportedLostAndKeepsTheSource() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        store.saveCommit(rec.id, TestData.commitJson())
        val before = names()
        val commit = File(dir, "commit-${rec.id}.json")
        commit.delete(); commit.mkdir()
        val back = store.read()!!
        assertTrue(back.commitLost)
        assertEquals(TestData.SIMPLE_CIF, back.record.sourceFile.readText())
        assertTrue("nothing else was removed", names().containsAll(before.filter { !it.startsWith("commit-") }))
    }

    @Test fun tamperedOrCorruptMetaNeverEscapesTheDirectory() {
        val store = SessionStore(dir)
        store.saveSource(temp(), "a.cif")
        File(dir, "meta.json").writeText("""{"v":1,"id":"../../evil","sourceBytes":5,"committed":false,"commitBytes":0}""")
        assertNull(store.read())
        assertEquals(emptyList<String>(), names())

        store.saveSource(temp(), "a.cif")
        File(dir, "meta.json").writeText("not json")
        assertNull(store.read())
        assertEquals(emptyList<String>(), names())
    }

    @Test fun oversizedPayloadsAreNotPersistedAndLeaveTheTempUsable() {
        val small = SessionStore(dir, maxSourceBytes = 8, maxCommitBytes = 16)
        val t = temp()
        assertNull(small.saveSource(t, "big.cif"))
        assertTrue("the caller keeps its temp file", t.exists())
        assertNull(small.read())

        val store = SessionStore(dir, maxCommitBytes = 16)
        val rec = store.saveSource(temp(), "a.cif")!!
        assertFalse(store.saveCommit(rec.id, TestData.commitJson()))
        assertFalse(store.read()!!.record.committed)
    }

    @Test fun unwritableLocationFailsQuietlyAndKeepsTheTemp() {
        val blocker = File(tmp.root, "blocker").also { it.writeText("x") }
        val t = temp()
        assertNull(SessionStore(File(blocker, "session")).saveSource(t, "a.cif"))
        assertTrue(t.exists())
    }

    @Test fun sweepRemovesPartialWritesAndSupersededFilesOnly() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        File(dir, "meta.part").writeText("x")
        File(dir, "abc.src.part").writeText("x")
        File(dir, "src-${"f".repeat(32)}.cif").writeText("old")
        File(dir, "unrelated.txt").writeText("not ours")
        store.sweep()
        assertEquals(setOf("meta.json", "src-${rec.id}.cif", "unrelated.txt"), names().toSet())
        assertNotNull(store.read())
    }

    @Test fun nonOverwritingRenameFallbackStillReplacesTheRecord() {
        val noOverwrite: (File, File) -> Boolean = { f, t -> if (t.exists()) false else f.renameTo(t) }
        val store = SessionStore(dir, rename = noOverwrite)
        val first = store.saveSource(temp("data_one\n"), "a.cif")!!
        val second = store.saveSource(temp("data_two\n"), "b.cif")!!
        val back = SessionStore(dir).read()!!
        assertEquals(second.id, back.record.id)
        assertEquals("data_two\n", back.record.sourceFile.readText())
        assertFalse(File(dir, "src-${first.id}.cif").exists())
        assertTrue("no .old.part left behind", names().none { it.endsWith(".part") })
    }

    @Test fun failedFallbackRenameRestoresThePreviousMetaAndKeepsTheOldRecord() {
        var failMetaSwap = false
        // Host refuses to overwrite; once armed, the second step (part -> meta.json after the old one was moved aside) fails.
        val rename: (File, File) -> Boolean = { f, t ->
            when {
                t.exists() -> false
                failMetaSwap && f.name == "meta.part" && t.name == "meta.json" -> false
                else -> f.renameTo(t)
            }
        }
        val store = SessionStore(dir, rename = rename)
        val old = store.saveSource(temp("data_old\n"), "old.cif")!!
        failMetaSwap = true
        assertNull("replacement fails", store.saveSource(temp("data_new\n"), "new.cif"))
        val back = SessionStore(dir).read()!!
        assertEquals("old record still the committed one", old.id, back.record.id)
        assertEquals("data_old\n", back.record.sourceFile.readText())
        assertEquals("old.cif", back.record.sourceName)
        // A failed commit-meta swap must not drop the existing record either.
        assertFalse(store.saveCommit(old.id, TestData.commitJson()))
        assertEquals(old.id, SessionStore(dir).read()!!.record.id)
        assertFalse(SessionStore(dir).read()!!.record.committed)
    }

    @Test fun clearRemovesEverythingTheStoreOwns() {
        val store = SessionStore(dir)
        val rec = store.saveSource(temp(), "a.cif")!!
        store.saveCommit(rec.id, TestData.commitJson())
        store.clear()
        assertEquals(emptyList<String>(), names())
        assertNull(store.read())
    }
}
