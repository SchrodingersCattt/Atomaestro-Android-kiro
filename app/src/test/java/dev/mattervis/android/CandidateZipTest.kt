package dev.mattervis.android

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class CandidateZipTest {
    private val D = CandidateTestData

    private fun ensemble(request: CandidateRequest = D.RANDOM_5_SEED_42, json: String = D.randomJson(request)) =
        CandidateEnsembleParser.parse(json, request)

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                assertFalse("duplicate entry ${entry.name}", entry.name in out)
                out[entry.name] = zin.readBytes()
            }
        }
        return out
    }

    private fun zipOf(e: CandidateEnsemble, base: String): ByteArray = ByteArrayOutputStream().also { CandidateZip.write(e, base, it) }.toByteArray()

    private class Spy(val inner: OutputStream = ByteArrayOutputStream(), val failAfter: Int = Int.MAX_VALUE) : OutputStream() {
        var closed = 0
        var written = 0
        override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (written + len > failAfter) throw IOException("disk full")
            written += len
            inner.write(b, off, len)
        }
        override fun close() { closed++ }
    }

    @Test fun everyCandidateIsInTheArchiveByteForByteWithAManifestFirst() {
        val e = ensemble()
        val files = unzip(zipOf(e, "dap4"))
        assertEquals(listOf("provenance.json") + e.candidates.map { "dap4-${it.id}.cif" }, files.keys.toList())
        assertEquals(6, files.size)
        for (c in e.candidates) assertArrayEquals(c.cif.toByteArray(Charsets.UTF_8), files.getValue("dap4-${c.id}.cif"))
        assertEquals(CandidateZip.entryNames(e, "dap4"), files.keys.toList())
    }

    @Test fun manifestRecordsProvenanceDuplicatesWarningsLimitsAndHashesOfTheEntries() {
        val e = ensemble()
        val files = unzip(zipOf(e, "dap4"))
        val m = JSONObject(String(files.getValue("provenance.json"), Charsets.UTF_8))
        assertEquals("mattervis-disorder-candidates", m.getString("format"))
        assertEquals("random", m.getString("method"))
        assertEquals(42L, m.getLong("seed"))
        assertEquals(5, m.getInt("requested_count")); assertEquals(5, m.getInt("actual_count")); assertEquals(3, m.getInt("unique_count"))
        assertFalse(m.getBoolean("coupled")); assertFalse(m.getBoolean("independent_assemblies"))
        assertEquals(16, m.getJSONObject("options").getInt("max_candidates"))
        assertEquals(8L * 1024 * 1024, m.getJSONObject("options").getLong("max_source_bytes"))
        assertEquals(8L * 1024 * 1024, m.getJSONObject("options").getLong("max_payload_bytes"))
        assertEquals(D.sha(D.TWO_ASSEMBLIES_CIF), m.getJSONObject("source").getString("sha256"))
        assertEquals("two.cif", m.getJSONObject("source").getString("name"))
        val warnings = m.getJSONArray("warnings")
        assertEquals(3, warnings.length()) // the repeated MolCrysKit warning is not collapsed
        assertEquals(D.MCK_COUPLING, warnings.getJSONObject(0).getString("message"))
        assertEquals(D.MCK_COUPLING, warnings.getJSONObject(1).getString("message"))
        val cands = m.getJSONArray("candidates")
        assertEquals(5, cands.length())
        for (i in 0 until 5) {
            val c = cands.getJSONObject(i)
            val bytes = files.getValue(c.getString("file"))
            assertEquals(D.sha(bytes), c.getString("cif_sha256"))
            assertEquals(bytes.size, c.getInt("cif_bytes"))
            assertEquals(e.candidates[i].duplicateOf, if (c.isNull("duplicate_of")) null else c.getString("duplicate_of"))
            assertEquals(e.candidates[i].keptIndices.toString().replace(" ", ""), c.getJSONArray("kept_indices").toString())
        }
        assertEquals("candidate-001", cands.getJSONObject(2).getString("duplicate_of"))
        assertEquals(CandidateZip.manifest(e, "dap4"), String(files.getValue("provenance.json"), Charsets.UTF_8))
    }

    @Test fun enumerateManifestHasNullSeed() {
        val m = JSONObject(CandidateZip.manifest(ensemble(D.ENUMERATE_4, D.json(D.ENUMERATE_4)), "x"))
        assertTrue(m.isNull("seed"))
        assertEquals("enumerate", m.getString("method"))
        assertTrue(m.getBoolean("independent_assemblies"))
    }

    @Test fun theSameEnsembleGivesTheSameBytes() {
        val e = ensemble()
        assertArrayEquals(zipOf(e, "dap4"), zipOf(e, "dap4"))
    }

    @Test fun adversarialBasesCannotEscapeTheArchiveOrChangeItsLayout() {
        val e = ensemble()
        val nasty = listOf(
            "../../../etc/passwd", "..\\..\\Windows\\system32\\evil", "/abs/path/x.cif", "C:\\x\\con.cif", "con", "NUL.cif.gz",
            "..", ".", "...", "", "   ", "a\u0000b", "a\nb\r\nc", "na\u202Eme", "名前 ünï.cif", "x".repeat(500), "-rf", ".hidden", "a b;c&d|e\$(f)", "COM1", "lpt9.txt",
        )
        for (base in nasty) {
            val names = CandidateZip.entryNames(e, base)
            assertEquals(base, 6, names.size)
            assertEquals(names, names.distinct())
            for (n in names) {
                assertTrue("$base -> $n", n == "provenance.json" || n.endsWith(".cif"))
                assertTrue("$base -> $n", n.matches(Regex("[A-Za-z0-9._-]{1,120}")))
                assertFalse("$base -> $n", n.contains("..") || n.startsWith(".") || n.startsWith("-"))
                assertTrue("$base -> $n", n.length <= 100)
            }
            val bytesNames = unzip(zipOf(e, base)).keys.toList()
            assertEquals(names, bytesNames) // what is announced is what is written
            val m = JSONObject(CandidateZip.manifest(e, base))
            val listed = (0 until 5).map { m.getJSONArray("candidates").getJSONObject(it).getString("file") }
            assertEquals(names.drop(1), listed)
        }
    }

    @Test fun reservedDeviceNamesAreNeutralised() {
        for (base in listOf("con", "PRN", "aux.cif", "nul", "com1", "LPT9")) {
            val safe = ExportNames.safeBase(base)
            assertTrue(base, safe.startsWith("_"))
        }
        assertEquals("structure", ExportNames.safeBase(null))
        assertEquals("structure", ExportNames.safeBase("../.."))
        assertEquals("dap4", ExportNames.safeBase("/storage/emulated/0/Download/dap4.cif.gz"))
        assertEquals("dap4-candidate-002.cif", ExportNames.candidateFile(ExportNames.safeBase("dap4.cif"), "candidate-002"))
        assertEquals("dap4-candidates.zip", ExportNames.archiveFile(ExportNames.safeBase("dap4.cif")))
    }

    @Test fun aBaseThatCollidesWithTheManifestStillGivesDistinctEntries() {
        val e = ensemble()
        val names = CandidateZip.entryNames(e, "provenance.json")
        assertEquals(names, names.distinct())
        assertEquals("provenance.json", names.first())
        assertEquals(1, names.count { it.equals("provenance.json", ignoreCase = true) })
    }

    @Test fun theCallersStreamIsFlushedButNeverClosedAndTheDeflaterIsReleased() {
        val e = ensemble()
        val spy = Spy()
        var zip: CandidateZip.ReleasableZip? = null
        CandidateZip.write(e, "dap4", spy) { CandidateZip.ReleasableZip(it).also { z -> zip = z } }
        assertEquals("the caller owns its stream", 0, spy.closed)
        assertEquals(6, unzip((spy.inner as ByteArrayOutputStream).toByteArray()).size)
        assertDeflaterReleased(zip!!.deflater)
    }

    @Test fun aWriteFailureReleasesTheDeflaterReportsTheOriginalErrorAndLeavesTheStreamOpen() {
        val e = ensemble()
        val spy = Spy(failAfter = 200) // fails part-way through the first entries
        var zip: CandidateZip.ReleasableZip? = null
        try {
            CandidateZip.write(e, "dap4", spy) { CandidateZip.ReleasableZip(it).also { z -> zip = z } }
            fail("expected the write to fail")
        } catch (ex: IOException) {
            assertEquals("disk full", ex.message)
        }
        assertEquals(0, spy.closed)
        assertDeflaterReleased(zip!!.deflater)
    }

    @Test fun anEntryFailureOutsideTheStreamAlsoReleasesTheDeflater() {
        val e = ensemble()
        var deflater: Deflater? = null
        val spy = Spy()
        try {
            CandidateZip.write(e, "dap4", spy) { out ->
                val z = object : CandidateZip.ReleasableZip(out) {
                    var entries = 0
                    override fun putNextEntry(ze: java.util.zip.ZipEntry) {
                        if (++entries == 3) throw IllegalStateException("boom")
                        super.putNextEntry(ze)
                    }
                }
                deflater = z.deflater
                z
            }
            fail("expected failure")
        } catch (ex: IllegalStateException) {
            assertEquals("boom", ex.message)
        }
        assertEquals(0, spy.closed)
        assertDeflaterReleased(deflater!!)
    }

    private fun assertDeflaterReleased(d: Deflater) {
        try {
            d.getTotalIn() // any use of an ended Deflater throws
            fail("the Deflater was not released (end() not called)")
        } catch (expected: RuntimeException) {
            // NullPointerException / IllegalStateException("Deflater has been closed")
        }
    }

    @Test fun differentNamesForDifferentBasesButTheContentIsIdentical() {
        val e = ensemble()
        val a = unzip(zipOf(e, "aaa")); val b = unzip(zipOf(e, "bbb"))
        assertNotEquals(a.keys, b.keys)
        assertArrayEquals(a.getValue("aaa-candidate-001.cif"), b.getValue("bbb-candidate-001.cif"))
        assertNull(a["bbb-candidate-001.cif"])
    }
}
