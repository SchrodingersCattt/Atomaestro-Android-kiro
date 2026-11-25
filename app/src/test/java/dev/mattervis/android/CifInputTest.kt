package dev.mattervis.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPOutputStream

class CifInputTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun materialize(bytes: ByteArray?, limit: Long = CifInput.MAX_PLAIN_BYTES): File =
        CifInput.materialize({ bytes?.let { ByteArrayInputStream(it) } }, File(tmp.root, "cif"), limit)

    private fun failureOf(block: () -> Unit): String {
        try {
            block()
        } catch (e: CifInputException) {
            return e.message ?: ""
        }
        fail("expected CifInputException")
        return ""
    }

    private fun leftovers() = File(tmp.root, "cif").listFiles()?.toList() ?: emptyList()

    @Test fun plainTextIsCopiedVerbatim() {
        val f = materialize(TestData.SIMPLE_CIF.toByteArray())
        assertEquals(TestData.SIMPLE_CIF, f.readText())
    }

    @Test fun gzipIsDetectedFromBytesNotFromName() {
        // The caller never sees a name here: detection must come from the magic bytes alone.
        val f = materialize(gzip(TestData.SIMPLE_CIF.toByteArray()))
        assertEquals(TestData.SIMPLE_CIF, f.readText())
    }

    @Test fun eachMaterializeUsesADistinctFile() {
        val a = materialize(TestData.SIMPLE_CIF.toByteArray())
        val b = materialize(TestData.SIMPLE_CIF.toByteArray())
        assertNotEquals(a.absolutePath, b.absolutePath)
        assertEquals(2, leftovers().size)
    }

    @Test fun emptyAndWhitespaceOnlyInputsAreRejectedWithoutLeavingFiles() {
        assertTrue(failureOf { materialize(ByteArray(0)) }.contains("empty"))
        assertTrue(failureOf { materialize("  \n\t\r\n".toByteArray()) }.contains("empty"))
        assertTrue(failureOf { materialize(gzip(ByteArray(0))) }.contains("empty"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun truncatedGzipIsReportedAndCleanedUp() {
        val full = gzip(TestData.SIMPLE_CIF.repeat(200).toByteArray())
        val msg = failureOf { materialize(full.copyOf(full.size / 2)) }
        assertTrue(msg, msg.contains("gzip"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun corruptGzipBodyIsReported() {
        val bytes = byteArrayOf(0x1f, 0x8b.toByte(), 8, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5)
        assertTrue(failureOf { materialize(bytes) }.contains("gzip"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun binaryContentIsRejected() {
        assertTrue(failureOf { materialize(byteArrayOf(0x50, 0x4b, 0, 3, 4)) }.contains("binary"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun decompressedSizeLimitStopsGzipBombs() {
        val bomb = gzip(ByteArray(100_000) { 'a'.code.toByte() })
        assertTrue(bomb.size < 2_000)
        val msg = failureOf { materialize(bomb, limit = 10_000) }
        assertTrue(msg, msg.contains("too large"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun unreadableSourcesBecomeUserFacingErrors() {
        assertTrue(failureOf { materialize(null) }.contains("could not be opened"))
        val denied = failureOf { CifInput.materialize({ throw SecurityException("no") }, File(tmp.root, "cif")) }
        assertTrue(denied.contains("Permission"))
        val missing = failureOf { CifInput.materialize({ throw FileNotFoundException("x") }, File(tmp.root, "cif")) }
        assertTrue(missing.contains("could not be opened"))
    }

    @Test fun ioFailureMidReadCleansUp() {
        val failing = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 3) 'a'.code else throw IOException("device gone")
        }
        val msg = failureOf { CifInput.materialize({ failing }, File(tmp.root, "cif")) }
        assertTrue(msg, msg.contains("device gone"))
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun cancellationCallbackAbortsAndCleansUp() {
        var calls = 0
        try {
            CifInput.materialize(
                { ByteArrayInputStream(ByteArray(200_000) { 'a'.code.toByte() }) },
                File(tmp.root, "cif"),
                checkCancelled = { if (++calls == 2) throw IllegalStateException("cancelled") },
            )
            fail()
        } catch (e: IllegalStateException) {
            assertArrayEquals(arrayOf<File>(), leftovers().toTypedArray())
        }
    }

    @Test fun purgeRemovesOnlyOurTempFiles() {
        val a = materialize(TestData.SIMPLE_CIF.toByteArray())
        val other = File(a.parentFile, "keep.txt").apply { writeText("x") }
        CifInput.purge(a.parentFile!!)
        assertFalse(a.exists())
        assertTrue(other.exists())
    }
}
