package dev.mattervis.android

import java.io.BufferedInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

class CifInputException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Turns whatever the system file picker handed us into a plain-text CIF in a
 * distinct temporary file. Gzip is detected from the magic bytes, not the file name.
 * Pure JVM so it can be unit tested without a device.
 */
object CifInput {
    const val MAX_PLAIN_BYTES: Long = 64L * 1024 * 1024
    private const val TEMP_PREFIX = "cif-"
    private const val TEMP_SUFFIX = ".cif"

    /**
     * Copies (and gunzips if needed) the stream into a new temp file in [dir].
     * On any failure no temp file is left behind.
     */
    fun materialize(
        open: () -> InputStream?,
        dir: File,
        maxPlainBytes: Long = MAX_PLAIN_BYTES,
        checkCancelled: () -> Unit = {},
    ): File {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw CifInputException("Cannot create temporary directory")
        }
        val raw = try {
            open()
        } catch (e: SecurityException) {
            throw CifInputException("Permission denied reading the selected file", e)
        } catch (e: FileNotFoundException) {
            throw CifInputException("The selected file could not be opened", e)
        } catch (e: IOException) {
            throw CifInputException("The selected file could not be opened: ${e.message}", e)
        } ?: throw CifInputException("The selected file could not be opened")

        val temp = try {
            File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, dir)
        } catch (e: IOException) {
            raw.closeQuietly()
            throw CifInputException("Cannot create temporary file: ${e.message}", e)
        }
        var ok = false
        try {
            raw.use { source ->
                val buffered = BufferedInputStream(source)
                val gzip = isGzip(buffered)
                val plain: InputStream = if (gzip) GZIPInputStream(buffered) else buffered
                copyChecked(plain, temp, maxPlainBytes, gzip, checkCancelled)
            }
            ok = true
            return temp
        } catch (e: CifInputException) {
            throw e
        } catch (e: ZipException) {
            throw CifInputException("The gzip data is corrupt or truncated", e)
        } catch (e: java.io.EOFException) {
            throw CifInputException("The gzip data is truncated", e)
        } catch (e: SecurityException) {
            throw CifInputException("Permission denied reading the selected file", e)
        } catch (e: IOException) {
            throw CifInputException("Error reading file: ${e.message}", e)
        } finally {
            if (!ok) temp.delete()
        }
    }

    /** Removes temp files left behind by an earlier process. */
    fun purge(dir: File) {
        dir.listFiles { f -> f.isFile && f.name.startsWith(TEMP_PREFIX) }?.forEach { it.delete() }
    }

    fun isGzip(stream: BufferedInputStream): Boolean {
        stream.mark(2)
        val a = stream.read()
        val b = stream.read()
        stream.reset()
        return a == 0x1f && b == 0x8b
    }

    private fun copyChecked(
        input: InputStream,
        out: File,
        limit: Long,
        gzip: Boolean,
        checkCancelled: () -> Unit,
    ) {
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        var sawContent = false
        out.outputStream().buffered().use { sink ->
            while (true) {
                checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > limit) {
                    throw CifInputException("File is too large (limit ${limit / (1024 * 1024)} MiB${if (gzip) " after decompression" else ""})")
                }
                for (i in 0 until n) {
                    val v = buffer[i].toInt()
                    if (v == 0) throw CifInputException("File is not a text CIF (binary data found)")
                    if (!sawContent && !(v == 0x20 || v == 0x09 || v == 0x0a || v == 0x0d)) sawContent = true
                }
                sink.write(buffer, 0, n)
            }
        }
        if (total == 0L || !sawContent) throw CifInputException("File is empty")
    }

    private fun InputStream.closeQuietly() {
        try { close() } catch (_: IOException) { }
    }
}
