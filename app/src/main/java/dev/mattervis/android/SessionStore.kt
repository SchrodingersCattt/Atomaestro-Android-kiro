package dev.mattervis.android

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * A bounded, private, single-record copy of the current session so that it can be rebuilt after the OS
 * kills the process (which no app can prevent). Pure JVM; not thread-safe: the caller serialises access.
 *
 * What is kept, in [dir] (the app's no-backup storage, never the Binder saved-state bundle):
 *  - `src-<id>.cif`     the plain-text CIF that was loaded (already bounded by [CifInput.MAX_PLAIN_BYTES]);
 *  - `commit-<id>.json` the raw `{"snapshot", "cif"}` result of a successful commit (bounded by [maxCommitBytes]);
 *  - `ens-<id>-<n>.json` the raw bridge result of the last candidate generation (the ensemble of ordered structures),
 *                       bounded by [maxEnsembleBytes]; replaced under a new name so a failed swap keeps the old one;
 *  - `meta.json`        the commit point: it names the record id, the source name, the ensemble file and the exact
 *                       byte sizes. Version 2; version-1 records (no ensemble) are still read, and are rewritten as
 *                       version 2 the next time the record changes.
 *
 * Only one record exists at a time. Files are written as `*.part`, synced, then renamed; `meta.json` is
 * renamed last, so a reader sees either the previous complete record or the new complete one. Anything
 * not referenced by `meta.json` (partial writes, superseded records) is removed by [sweep]. The source
 * document's SAF URI is never stored, so no permission is retained and the user's original is untouched.
 */
class SessionStore(
    private val dir: File,
    private val maxSourceBytes: Long = CifInput.MAX_PLAIN_BYTES,
    private val maxCommitBytes: Long = MAX_COMMIT_BYTES,
    private val maxEnsembleBytes: Long = MAX_ENSEMBLE_BYTES,
    /** File rename; replaceable so tests can inject rename failures. */
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    class Record(val id: String, val sourceName: String?, val sourceFile: File, val committed: Boolean, val hasEnsemble: Boolean = false)

    /** [commitLost]: the record said a commit had been saved, but its payload was missing or damaged. */
    class Restored(
        val record: Record,
        val commitJson: String?,
        val commitLost: Boolean = false,
        /** The saved candidate ensemble payload, or null if none was saved or it was lost. */
        val ensembleJson: String? = null,
        /** The record said an ensemble had been saved, but its payload was missing or damaged. */
        val ensembleLost: Boolean = false,
    )

    /** Persists [temp] as the new record, replacing any previous one. Returns null (temp untouched) on any failure. */
    fun saveSource(temp: File, sourceName: String?): Record? {
        return try {
            val size = temp.length()
            if (size <= 0 || size > maxSourceBytes || !ensureDir()) return null
            val id = UUID.randomUUID().toString().replace("-", "")
            val target = File(dir, srcName(id))
            // Always copy: the temp file is removed only once the record is fully committed, so a failure
            // anywhere leaves the caller's temp file intact and usable.
            val part = File(dir, "$id.src.part")
            try {
                copySynced(temp, part)
                if (part.length() != size || !rename(part, target)) throw IOException("copy failed")
            } catch (e: IOException) {
                part.delete()
                return null
            }
            val record = Record(id, sourceName, target, committed = false)
            if (!writeMeta(Meta(id, sourceName, size, false, 0, null, 0))) {
                target.delete()
                return null
            }
            temp.delete()
            removeAllExcept(keep = setOf(META, srcName(id)))
            record
        } catch (e: Exception) {
            null
        }
    }

    /** Adds the commit result to the record [id]. False if the record is gone/changed or the payload is too large. */
    fun saveCommit(id: String, commitJson: String): Boolean {
        return try {
            val meta = readMeta() ?: return false
            if (meta.id != id) return false
            val bytes = commitJson.toByteArray(Charsets.UTF_8)
            if (bytes.size > maxCommitBytes) return false
            val part = File(dir, "$id.commit.part")
            val target = File(dir, commitName(id))
            try {
                FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
                if (!replace(part, target)) return false
            } finally {
                part.delete()
            }
            if (!writeMeta(meta.copy(committed = true, commitBytes = bytes.size.toLong()))) {
                target.delete()
                return false
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Forgets a commit payload that could not be used, keeping the source. */
    fun discardCommit(id: String) {
        try {
            val meta = readMeta() ?: return
            if (meta.id != id || !meta.committed) return
            writeMeta(meta.copy(committed = false, commitBytes = 0))
            File(dir, commitName(id)).delete()
        } catch (e: Exception) {
            // best effort
        }
    }

    /**
     * Reads the record, verifying names and exact sizes. A record that is demonstrably inconsistent (malformed or
     * tampered meta, source missing or of the wrong size) is removed and null is returned, so a damaged or
     * half-written record can never be shown as a structure. A damaged commit payload only drops the commit
     * ([Restored.commitLost]); the verified source is kept.
     *
     * An [IOException] while reading is NOT evidence of damage (it may be transient), so it is thrown to the caller
     * and nothing is deleted.
     */
    fun read(): Restored? {
        val meta = readMeta()
        if (meta == null) {
            if (File(dir, META).exists()) clear()
            return null
        }
        val src = File(dir, srcName(meta.id))
        if (!src.isFile || src.length() != meta.sourceBytes) {
            clear()
            return null
        }
        var commitJson: String? = null
        if (meta.committed) {
            val f = File(dir, commitName(meta.id))
            if (f.isFile && f.length() == meta.commitBytes && f.length() <= maxCommitBytes) commitJson = f.readText(Charsets.UTF_8)
        }
        var ensembleJson: String? = null
        if (meta.ensembleName != null) {
            val f = File(dir, meta.ensembleName)
            if (f.isFile && f.length() == meta.ensembleBytes && f.length() <= maxEnsembleBytes) ensembleJson = f.readText(Charsets.UTF_8)
        }
        return Restored(
            Record(meta.id, meta.sourceName, src, commitJson != null, ensembleJson != null), commitJson,
            commitLost = meta.committed && commitJson == null,
            ensembleJson = ensembleJson, ensembleLost = meta.ensembleName != null && ensembleJson == null,
        )
    }

    /**
     * Saves the candidate ensemble payload with the record [id], replacing any earlier one. Returns the file name that
     * identifies it (pass it to [discardEnsemble]) or null if the record is gone/changed or the payload is too large;
     * on failure the previous ensemble, if any, is left untouched.
     */
    fun saveEnsemble(id: String, ensembleJson: String): String? {
        return try {
            val meta = readMeta() ?: return null
            if (meta.id != id) return null
            val bytes = ensembleJson.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > maxEnsembleBytes) return null
            val name = "ens-$id-${UUID.randomUUID().toString().replace("-", "").take(8)}.json"
            val part = File(dir, "$id.ens.part")
            val target = File(dir, name)
            try {
                FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
                if (!rename(part, target)) return null
            } finally {
                part.delete()
            }
            if (!writeMeta(meta.copy(ensembleName = name, ensembleBytes = bytes.size.toLong()))) {
                target.delete()
                return null
            }
            meta.ensembleName?.let { File(dir, it).delete() } // superseded; the new one is already the commit point
            name
        } catch (e: Exception) {
            null
        }
    }

    /** Forgets the ensemble [name] (as returned by [saveEnsemble]) if it is still the record's; a newer one is kept. */
    fun discardEnsemble(id: String, name: String?) {
        try {
            val meta = readMeta() ?: return
            if (meta.id != id) return
            if (name != null && meta.ensembleName != name) return
            val old = meta.ensembleName ?: return
            writeMeta(meta.copy(ensembleName = null, ensembleBytes = 0))
            File(dir, old).delete()
        } catch (e: Exception) {
            // best effort
        }
    }

    /** Deletes the commit point first, then every file this store owns. */
    fun clear() {
        File(dir, META).delete()
        removeAllExcept(keep = emptySet())
    }

    /** Removes files the commit point does not reference (partial writes, superseded records). */
    fun sweep() {
        val meta = readMeta()
        if (meta == null) {
            clear()
            return
        }
        removeAllExcept(keep = setOfNotNull(META, srcName(meta.id), commitName(meta.id), meta.ensembleName))
    }

    private data class Meta(
        val id: String,
        val sourceName: String?,
        val sourceBytes: Long,
        val committed: Boolean,
        val commitBytes: Long,
        val ensembleName: String?,
        val ensembleBytes: Long,
    )

    private fun readMeta(): Meta? {
        val f = File(dir, META)
        if (!f.isFile || f.length() > 4096) return null
        return try {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            val version = o.optInt("v", -1)
            if (version != 1 && version != VERSION) return null
            val id = o.optString("id", "")
            if (!ID.matches(id)) return null // also blocks path traversal through a tampered meta file
            val sourceBytes = o.optLong("sourceBytes", -1)
            val committed = o.optBoolean("committed", false)
            val commitBytes = o.optLong("commitBytes", 0)
            if (sourceBytes <= 0 || (committed && commitBytes <= 0)) return null
            // Version 1 has no ensemble fields; anything not matching the exact owned pattern is ignored (no traversal).
            val ensembleName = if (version >= 2 && !o.isNull("ensemble")) o.optString("ensemble").takeIf { ENSEMBLE.matches(it) && it.startsWith("ens-$id-") } else null
            val ensembleBytes = if (ensembleName != null) o.optLong("ensembleBytes", 0) else 0
            if (ensembleName != null && ensembleBytes <= 0) return null
            Meta(id, if (o.isNull("sourceName")) null else o.optString("sourceName").take(256), sourceBytes, committed, commitBytes, ensembleName, ensembleBytes)
        } catch (e: JSONException) {
            null // malformed: demonstrably corrupt. IOException is deliberately not caught (see read()).
        }
    }

    private fun writeMeta(m: Meta): Boolean {
        val part = File(dir, "meta.part")
        return try {
            val json = JSONObject()
                .put("v", VERSION).put("id", m.id)
                .put("sourceName", m.sourceName?.take(256) ?: JSONObject.NULL)
                .put("sourceBytes", m.sourceBytes)
                .put("committed", m.committed).put("commitBytes", m.commitBytes)
                .put("ensemble", m.ensembleName ?: JSONObject.NULL).put("ensembleBytes", m.ensembleBytes)
            FileOutputStream(part).use { it.write(json.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
            replace(part, File(dir, META))
        } catch (e: Exception) {
            false
        } finally {
            part.delete()
        }
    }

    /**
     * rename() replaces atomically on Android/Linux. On hosts that refuse to overwrite, the old target is moved
     * aside first and put back if the second rename fails, so a failed replacement never loses the old file.
     */
    private fun replace(from: File, to: File): Boolean {
        if (rename(from, to)) return true
        if (!to.exists()) return false
        val aside = File(to.parentFile, to.name + ".old.part")
        aside.delete()
        if (!rename(to, aside)) return false
        if (rename(from, to)) {
            aside.delete()
            return true
        }
        rename(aside, to) // restore the previous file
        return false
    }

    private fun copySynced(from: File, to: File) {
        FileInputStream(from).use { i -> FileOutputStream(to).use { o -> i.copyTo(o); o.fd.sync() } }
    }

    private fun ensureDir() = dir.isDirectory || dir.mkdirs() || dir.isDirectory

    private fun removeAllExcept(keep: Set<String>) {
        dir.listFiles()?.forEach { f -> if (f.isFile && f.name !in keep && isOurs(f.name)) f.delete() }
    }

    private fun isOurs(name: String) =
        name == META || name == "meta.part" || name.endsWith(".part") || OWNED.matches(name)

    private fun srcName(id: String) = "src-$id.cif"
    private fun commitName(id: String) = "commit-$id.json"

    companion object {
        const val MAX_COMMIT_BYTES: Long = 32L * 1024 * 1024
        const val MAX_ENSEMBLE_BYTES: Long = 16L * 1024 * 1024
        private const val META = "meta.json"
        private const val VERSION = 2
        private val ID = Regex("[0-9a-f]{32}")
        private val ENSEMBLE = Regex("ens-[0-9a-f]{32}-[0-9a-f]{8}\\.json")
        private val OWNED = Regex("(src-[0-9a-f]{32}\\.cif|commit-[0-9a-f]{32}\\.json|ens-[0-9a-f]{32}-[0-9a-f]{8}\\.json)")
    }
}
