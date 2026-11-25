package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.GregorianCalendar
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** MolCrysKit's two ordered-structure generators. The legacy "optimal"/major path is deliberately not offered. */
enum class DisorderMethod(val wire: String) {
    ENUMERATE("enumerate"),
    RANDOM("random"),
}

/** Bounds of one generation. They are fixed by this build; nothing is truncated when one is exceeded, the call fails. */
object CandidateLimits {
    /** Candidates per request (MatterVis' default; its hard ceiling is 64). */
    const val MAX_CANDIDATES = 16

    /** Largest plain-text source CIF handed to the solver (within MatterVis' 64 MiB hard cap; its default is 2 MiB). */
    const val MAX_SOURCE_BYTES: Long = 8L * 1024 * 1024

    /** Largest serialized candidate payload (MatterVis' default). */
    const val MAX_PAYLOAD_BYTES: Long = 8L * 1024 * 1024

    /** `random_seed` is an unsigned 32-bit integer. */
    const val MAX_SEED: Long = 4_294_967_295L

    /** Defensive cap on the bridge's JSON before it is parsed (payload plus per-candidate metadata and warnings). */
    const val MAX_RESPONSE_CHARS = 16 * 1024 * 1024
}

/**
 * What the user asked for. [count] is a request, not a promise: MolCrysKit may return fewer, and the result says
 * how many. [seed] is required for [DisorderMethod.RANDOM] and must be absent for [DisorderMethod.ENUMERATE].
 * [independentAssemblies] defaults to false (MolCrysKit's legacy coupling of separate assemblies); set it only when
 * the source confirms the assemblies are independent.
 */
data class CandidateRequest(
    val method: DisorderMethod,
    val count: Int,
    val seed: Long? = null,
    val coupled: Boolean = false,
    val independentAssemblies: Boolean = false,
) {
    /** A user-facing reason this request cannot be sent, or null when it is valid. */
    fun validationError(): String? = when {
        count < 1 -> "Ask for at least one candidate."
        count > CandidateLimits.MAX_CANDIDATES ->
            "At most ${CandidateLimits.MAX_CANDIDATES} candidates can be generated at once (asked for $count)."
        method == DisorderMethod.RANDOM && seed == null -> "Random sampling needs an explicit seed."
        method == DisorderMethod.RANDOM && seed!! !in 0..CandidateLimits.MAX_SEED ->
            "The seed must be between 0 and ${CandidateLimits.MAX_SEED}."
        method == DisorderMethod.ENUMERATE && seed != null -> "A seed only applies to random sampling."
        else -> null
    }
}

/** Why a generation (or its result) was refused. [message] is always user-facing. */
enum class CandidateErrorCode {
    /** The installed MatterVis (or Python) has no candidate API. */
    UNAVAILABLE,

    /** The source CIF is damaged or unsupported. */
    INVALID_CIF,

    /** The request itself is invalid. */
    INVALID_REQUEST,

    /** A phone bound (candidates, source size, payload size) prevents generation. Nothing was truncated. */
    LIMIT,

    /** The solver or bridge failed, or returned an inconsistent result. */
    FAILED,

    /** The result could not be read at all. */
    MALFORMED,
}

class CandidateException(val code: CandidateErrorCode, message: String, cause: Throwable? = null) :
    Exception(message, cause)

data class CandidateWarning(val source: String, val category: String, val message: String)

/** The analysed source: [name] is a base name only (never a private cache path); [sha256] is of the plain-text CIF. */
data class CandidateSource(val name: String, val sha256: String, val bytes: Long)

data class CandidateOptions(val maxCandidates: Int, val maxSourceBytes: Long, val maxPayloadBytes: Long)

/**
 * One ordered structure. [snapshotJson] is kept as text and parsed into a [Structure] only when the user selects the
 * candidate, so an ensemble costs its serialized size (bounded by [CandidateLimits.MAX_PAYLOAD_BYTES]) and not a
 * parsed scene per candidate. [cif] is the P1 CIF of the same crystal as [snapshotJson].
 */
data class DisorderCandidate(
    val id: String,
    val index: Int,
    /** Source-atom indices kept by this candidate, in MolCrysKit's order. */
    val keptIndices: List<Int>,
    /** The earlier candidate with the same set of kept atoms, or null. Duplicates are reported, never removed. */
    val duplicateOf: String?,
    val fingerprint: String,
    val snapshotJson: String,
    val cif: String,
) {
    val isDuplicate: Boolean get() = duplicateOf != null
}

/**
 * Every candidate of one request plus the provenance needed to reproduce and audit it. Immutable. The source
 * session is never changed by generating or by selecting from an ensemble.
 */
data class CandidateEnsemble(
    val method: DisorderMethod,
    val requestedCount: Int,
    val seed: Long?,
    val coupled: Boolean,
    val independentAssemblies: Boolean,
    val actualCount: Int,
    val uniqueCount: Int,
    val source: CandidateSource,
    val options: CandidateOptions,
    /** MolCrysKit's messages (verbatim) plus MatterVis' own notices about shortfalls and duplicates. */
    val warnings: List<CandidateWarning>,
    val candidates: List<DisorderCandidate>,
) {
    val duplicateCount: Int get() = candidates.count { it.isDuplicate }
    val fewerThanRequested: Boolean get() = actualCount < requestedCount
    fun candidate(id: String): DisorderCandidate? = candidates.firstOrNull { it.id == id }
}

/** Parses and cross-checks the bridge's `generate_candidates` JSON. Pure JVM. */
object CandidateEnsembleParser {
    private val ID = Regex("candidate-[0-9]{3,6}")
    private val SHA = Regex("[0-9a-f]{64}")

    /**
     * @param request when given, the echoed method / count / seed / coupling must equal it (a mismatch means the
     * result is not the one that was asked for and is refused).
     */
    fun parse(json: String, request: CandidateRequest? = null, privatePaths: List<String> = emptyList()): CandidateEnsemble {
        if (json.length > CandidateLimits.MAX_RESPONSE_CHARS) {
            throw CandidateException(CandidateErrorCode.LIMIT, "The candidate result is larger than ${CandidateLimits.MAX_RESPONSE_CHARS / (1024 * 1024)} MiB and was refused.")
        }
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw CandidateException(CandidateErrorCode.MALFORMED, "Malformed candidate result from Python: ${e.message}", e)
        }
        if (root.has("error")) {
            val code = when (root.optString("code")) {
                "unavailable" -> CandidateErrorCode.UNAVAILABLE
                "invalid_cif" -> CandidateErrorCode.INVALID_CIF
                "invalid_request" -> CandidateErrorCode.INVALID_REQUEST
                "limit" -> CandidateErrorCode.LIMIT
                else -> CandidateErrorCode.FAILED
            }
            throw CandidateException(code, root.optString("error", "unknown error"))
        }
        try {
            return build(root, request, privatePaths)
        } catch (e: CandidateException) {
            throw e
        } catch (e: JSONException) {
            throw CandidateException(CandidateErrorCode.MALFORMED, "Malformed candidate result: ${e.message}", e)
        }
    }

    private fun bad(text: String): Nothing = throw CandidateException(CandidateErrorCode.FAILED, "Inconsistent candidate result: $text")

    private fun build(root: JSONObject, request: CandidateRequest?, privatePaths: List<String>): CandidateEnsemble {
        if (root.optInt("schema_version", -1) != 1 || root.optInt("bridge_schema", -1) != 1) bad("unsupported schema version")
        val method = DisorderMethod.values().firstOrNull { it.wire == root.optString("method") } ?: bad("unknown method")
        val requested = root.getInt("requested_count")
        val seed = if (root.isNull("seed")) null else root.getLong("seed")
        val coupled = root.getBoolean("coupled")
        val independent = root.getBoolean("independent_assemblies")
        if (request != null && (method != request.method || requested != request.count || seed != request.seed ||
                coupled != request.coupled || independent != request.independentAssemblies)
        ) bad("it does not match the request that was sent")
        if (method == DisorderMethod.RANDOM && seed == null) bad("a random result without a seed")
        if (requested < 1) bad("requested_count")

        val src = root.getJSONObject("source")
        val sha = src.optString("sha256")
        if (!SHA.matches(sha)) bad("source hash")
        val source = CandidateSource(baseName(src.optString("name")), sha, src.getLong("bytes"))
        val opt = root.getJSONObject("options")
        val options = CandidateOptions(opt.getInt("max_candidates"), opt.getLong("max_source_bytes"), opt.getLong("max_payload_bytes"))
        if (options.maxCandidates < 1 || options.maxSourceBytes < 1 || options.maxPayloadBytes < 1) bad("options")
        // A fresh result must have been produced under exactly the bounds this build sends; they are reported, not widened.
        if (request != null && (options.maxCandidates != CandidateLimits.MAX_CANDIDATES ||
                options.maxSourceBytes != CandidateLimits.MAX_SOURCE_BYTES || options.maxPayloadBytes != CandidateLimits.MAX_PAYLOAD_BYTES)
        ) bad("it was produced under different limits than this phone requested")

        val arr = root.getJSONArray("candidates")
        if (arr.length() == 0) bad("no candidates")
        if (arr.length() > requested) bad("more candidates (${arr.length()}) than requested ($requested)")
        if (root.getInt("actual_count") != arr.length()) bad("actual_count")
        val ids = LinkedHashSet<String>()
        val candidates = ArrayList<DisorderCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.getString("candidate_id")
            if (!ID.matches(id) || !ids.add(id)) bad("candidate id $id")
            if (o.getInt("index") != i || id != "candidate-%03d".format(i + 1)) bad("candidate order at position ${i + 1}")
            val kept = o.getJSONArray("kept_indices")
            val keptList = List(kept.length()) { kept.getInt(it).also { v -> if (v < 0) bad("$id kept_indices") } }
            val dup = if (o.isNull("duplicate_of")) null else o.getString("duplicate_of")
            if (dup != null && (dup !in ids || dup == id)) bad("$id duplicate_of")
            val cif = o.getString("cif")
            if (cif.isBlank()) bad("$id has no CIF")
            val snapshot = o.getJSONObject("snapshot")
            if (snapshot.optJSONArray("sites")?.length().let { it == null || it == 0 }) bad("$id has no sites")
            candidates += DisorderCandidate(id, i, keptList, dup, o.getString("fingerprint"), snapshot.toString(), cif)
        }
        val unique = candidates.count { it.duplicateOf == null }
        if (root.getInt("unique_count") != unique) bad("unique_count")
        // A duplicate must really repeat the kept set of the candidate it names.
        val byId = candidates.associateBy { it.id }
        for (c in candidates) c.duplicateOf?.let { if (byId.getValue(it).keptIndices.toSet() != c.keptIndices.toSet()) bad("${c.id} duplicate_of") }

        val warnArr = root.optJSONArray("warnings") ?: JSONArray()
        val warnings = List(warnArr.length()) {
            val w = warnArr.getJSONObject(it)
            CandidateWarning(
                redact(w.optString("source"), privatePaths, source.name),
                redact(w.optString("category"), privatePaths, source.name),
                redact(w.getString("message"), privatePaths, source.name),
            )
        }
        return CandidateEnsemble(method, requested, seed, coupled, independent, candidates.size, unique, source, options, warnings, candidates)
    }

    /** Defence in depth: the bridge already scrubs, but a private file path must never reach a manifest or the UI. */
    private fun redact(text: String, privatePaths: List<String>, name: String): String {
        var out = text
        for (p in privatePaths.filter { it.length > 1 }.sortedByDescending { it.length }) {
            for (v in setOf(p, p.replace('\\', '/'), p.replace('/', '\\'))) out = out.replace(v, name)
        }
        return out
    }

    private fun baseName(raw: String): String =
        raw.replace('\\', '/').substringAfterLast('/').filter { !it.isISOControl() }.trim().take(128).ifBlank { "structure.cif" }
}

/** File-name safety for exported candidates and archives. */
object ExportNames {
    private val RESERVED = Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")

    /** Letters, digits, `.`, `_`, `-` only; no leading dot or dash; no Windows device names; at most 64 characters. */
    fun safeBase(displayName: String?): String {
        var n = displayName?.replace('\\', '/')?.substringAfterLast('/')?.trim().orEmpty()
        for (ext in listOf(".gz", ".cif")) if (n.lowercase().endsWith(ext)) n = n.dropLast(ext.length)
        n = n.replace(Regex("[^A-Za-z0-9._-]"), "_").replace(Regex("\\.{2,}"), "_").trimStart('.', '-').trimEnd('.').take(64)
        // Nothing meaningful survived (empty, "..", only replaced characters): fall back to the neutral default name.
        if (n.none { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }) return "structure"
        return if (RESERVED.matches(n)) "_$n" else n
    }

    fun candidateFile(base: String, candidateId: String) = "$base-$candidateId.cif"
    fun archiveFile(base: String) = "$base-candidates.zip"
}

/**
 * A ZIP of EVERY candidate of an ensemble (duplicates included, flagged in the manifest) plus `provenance.json`.
 *
 * Streamed: entries are written one at a time to the supplied stream, and at most one candidate's bytes exist at once.
 * Deterministic: fixed entry order (manifest, then candidates in generation order), fixed 1980-01-01 00:00 entry
 * times, fixed compression level and a manifest with a fixed key order, so the same ensemble yields the same bytes.
 * Entry names are flat, built from [ExportNames.safeBase] and the validated candidate id, and de-duplicated; no path
 * from the source or from MolCrysKit appears anywhere. The caller owns [out] (it is flushed, not closed).
 */
object CandidateZip {
    const val MANIFEST = "provenance.json"
    private const val FORMAT = "mattervis-disorder-candidates"

    /** Entry names in archive order (manifest first). [base] is sanitised here, whatever the caller passes. */
    fun entryNames(ensemble: CandidateEnsemble, base: String): List<String> = listOf(MANIFEST) + candidateNames(ensemble, base).map { it.second }

    private fun candidateNames(ensemble: CandidateEnsemble, rawBase: String): List<Pair<DisorderCandidate, String>> {
        val base = ExportNames.safeBase(rawBase)
        val used = HashSet<String>().apply { add(MANIFEST.lowercase()) }
        return ensemble.candidates.map { c ->
            var name = ExportNames.candidateFile(base, c.id)
            var n = 2
            while (!used.add(name.lowercase())) name = ExportNames.candidateFile(base, c.id).removeSuffix(".cif") + "-${n++}.cif"
            c to name
        }
    }

    fun write(ensemble: CandidateEnsemble, base: String, out: OutputStream): Unit = write(ensemble, base, out, ::ReleasableZip)

    /** A [ZipOutputStream] that exposes its (internally created) deflater so tests can prove it was released. */
    internal open class ReleasableZip(out: OutputStream) : ZipOutputStream(out) {
        val deflater: Deflater get() = def
    }

    /** Hides `close()` from the ZIP stream: the caller owns [out]. */
    private class KeepOpen(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    /**
     * The ZIP stream is always closed (that is what releases its native [Deflater], on success AND on error), but it
     * is wrapped so that closing it only flushes: [out] itself is never closed here. A failure while closing after an
     * earlier failure is suppressed so the original exception is the one reported.
     */
    internal fun write(ensemble: CandidateEnsemble, base: String, out: OutputStream, newZip: (OutputStream) -> ZipOutputStream) {
        val files = candidateNames(ensemble, base)
        val zip = newZip(KeepOpen(out))
        var completed = false
        try {
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(entry(MANIFEST))
            zip.write(manifest(ensemble, files).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((c, name) in files) {
                zip.putNextEntry(entry(name))
                zip.write(c.cif.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            zip.finish()
            zip.flush()
            completed = true
        } finally {
            try {
                zip.close()
            } catch (e: Exception) {
                if (completed) throw e // otherwise the original failure is the one that propagates
            }
        }
    }

    /** DOS time of 1980-01-01 00:00 in the default zone, so the stored time does not depend on the zone or clock. */
    private fun entry(name: String) = ZipEntry(name).apply { time = GregorianCalendar(1980, 0, 1, 0, 0, 0).timeInMillis }

    fun manifest(ensemble: CandidateEnsemble, base: String): String = manifest(ensemble, candidateNames(ensemble, base))

    private fun manifest(e: CandidateEnsemble, files: List<Pair<DisorderCandidate, String>>): String {
        val sb = StringBuilder()
        fun q(s: String) = JSONObject.quote(s)
        fun ints(v: List<Int>) = v.joinToString(",", "[", "]")
        sb.append("{\n")
        sb.append("  \"format\": ${q(FORMAT)},\n  \"format_version\": 1,\n")
        sb.append("  \"method\": ${q(e.method.wire)},\n")
        sb.append("  \"requested_count\": ${e.requestedCount},\n  \"actual_count\": ${e.actualCount},\n  \"unique_count\": ${e.uniqueCount},\n")
        sb.append("  \"seed\": ${e.seed ?: "null"},\n")
        sb.append("  \"coupled\": ${e.coupled},\n  \"independent_assemblies\": ${e.independentAssemblies},\n")
        sb.append("  \"options\": {\"max_candidates\": ${e.options.maxCandidates}, \"max_source_bytes\": ${e.options.maxSourceBytes}, \"max_payload_bytes\": ${e.options.maxPayloadBytes}},\n")
        sb.append("  \"source\": {\"name\": ${q(e.source.name)}, \"sha256\": ${q(e.source.sha256)}, \"bytes\": ${e.source.bytes}, ")
        sb.append("\"note\": ${q("sha256 and bytes are of the plain-text CIF that was analysed (decompressed if the original was .gz)")}},\n")
        sb.append("  \"warnings\": [")
        e.warnings.forEachIndexed { i, w ->
            sb.append(if (i == 0) "\n" else ",\n")
            sb.append("    {\"source\": ${q(w.source)}, \"category\": ${q(w.category)}, \"message\": ${q(w.message)}}")
        }
        sb.append(if (e.warnings.isEmpty()) "],\n" else "\n  ],\n")
        sb.append("  \"candidates\": [")
        files.forEachIndexed { i, (c, name) ->
            val bytes = c.cif.toByteArray(Charsets.UTF_8)
            sb.append(if (i == 0) "\n" else ",\n")
            sb.append("    {\"candidate_id\": ${q(c.id)}, \"index\": ${c.index}, \"file\": ${q(name)}, ")
            sb.append("\"kept_indices\": ${ints(c.keptIndices)}, \"duplicate_of\": ${c.duplicateOf?.let { q(it) } ?: "null"}, ")
            sb.append("\"fingerprint\": ${q(c.fingerprint)}, \"cif_sha256\": ${q(sha256(bytes))}, \"cif_bytes\": ${bytes.size}}")
        }
        sb.append("\n  ]\n}\n")
        return sb.toString()
    }
}

internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Streams a file through SHA-256 (the source CIF is at most 64 MiB, so nothing is held in memory). */
internal fun sha256(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
