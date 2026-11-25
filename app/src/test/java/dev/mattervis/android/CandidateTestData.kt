package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * The bridge's schema-1 `generate_candidates` JSON for a small, chemically meaningful structure: a water-like O1
 * with two disorder assemblies A and B (copy of MolCrysKit's `synthetic_two_assemblies.cif`; H1/H3 are A's groups 1/2
 * and H2/H4 are B's groups 1/2, occupancies 0.6 / 0.4). The expected kept sets are those MolCrysKit reports
 * (checked by the Python bridge tests): independent assemblies give the 2 x 2 cross product, the default coupled
 * mode gives only [[0,1,2],[0,3,4]].
 */
object CandidateTestData {
    /** Source CIF as handed to the loader. */
    const val TWO_ASSEMBLIES_CIF = """data_synthetic_two_assemblies
_cell_length_a 12
_cell_length_b 12
_cell_length_c 12
_cell_angle_alpha 90
_cell_angle_beta 90
_cell_angle_gamma 90
loop_
_atom_site_label
_atom_site_type_symbol
_atom_site_fract_x
_atom_site_fract_y
_atom_site_fract_z
_atom_site_occupancy
_atom_site_disorder_assembly
_atom_site_disorder_group
O1 O 0.5000 0.5000 0.5000 1.0 . .
H1 H 0.5797 0.5000 0.5000 0.6 A 1
H2 H 0.4800 0.5771 0.5000 0.6 B 1
H3 H 0.5000 0.5000 0.5797 0.4 A 2
H4 H 0.5000 0.5771 0.4800 0.4 B 2
"""

    private val LABELS = listOf("O1", "H1", "H2", "H3", "H4")
    private val SYMBOLS = listOf("O", "H", "H", "H", "H")
    private val FRACT = listOf(
        doubleArrayOf(0.5, 0.5, 0.5), doubleArrayOf(0.5797, 0.5, 0.5), doubleArrayOf(0.48, 0.5771, 0.5),
        doubleArrayOf(0.5, 0.5, 0.5797), doubleArrayOf(0.5, 0.5771, 0.48),
    )

    val INDEPENDENT: List<List<Int>> = listOf(listOf(0, 1, 2), listOf(0, 2, 3), listOf(0, 1, 4), listOf(0, 3, 4))
    val COUPLED: List<List<Int>> = listOf(listOf(0, 1, 2), listOf(0, 3, 4))

    /** MolCrysKit's wording is kept verbatim by the app; these are representative, not invented new texts. */
    const val MCK_COUPLING = "Multiple multi-group assemblies detected; treating them as coupled (legacy behaviour)."
    const val MCK_DUPLICATES = "random: 2 samples repeat an earlier kept_indices set; they are reported, not removed."

    fun sha(text: String): String = sha(text.toByteArray(Charsets.UTF_8))

    fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The P1 CIF of the candidate that keeps [kept] (ordered: every site fully occupied). */
    fun cifOf(kept: List<Int>, id: String = "candidate"): String = buildString {
        append("data_$id\n_cell_length_a 12\n_cell_length_b 12\n_cell_length_c 12\n")
        append("_cell_angle_alpha 90\n_cell_angle_beta 90\n_cell_angle_gamma 90\n")
        append("loop_\n_atom_site_label\n_atom_site_type_symbol\n_atom_site_fract_x\n_atom_site_fract_y\n_atom_site_fract_z\n_atom_site_occupancy\n")
        for (i in kept) append("${LABELS[i]} ${SYMBOLS[i]} ${FRACT[i][0]} ${FRACT[i][1]} ${FRACT[i][2]} 1.0\n")
    }

    /** O at index 0 is bonded to every kept hydrogen. */
    fun snapshotOf(kept: List<Int>): JSONObject {
        val sites = kept.map { TestData.site(SYMBOLS[it], FRACT[it][0] * 12, FRACT[it][1] * 12, FRACT[it][2] * 12) }
        return TestData.snapshot(sites, bonds = (1 until kept.size).map { 0 to it })
    }

    /** `bridge.analyze` snapshot of the disordered source: two assemblies A and B, each with groups 1 (0.6) and 2 (0.4). */
    fun sourceSnapshot(): String {
        val groups = listOf("." to null, "1" to "A", "1" to "B", "2" to "A", "2" to "B")
        val occ = listOf(1.0, 0.6, 0.6, 0.4, 0.4)
        val sites = (0 until 5).map {
            TestData.site(SYMBOLS[it], FRACT[it][0] * 12, FRACT[it][1] * 12, FRACT[it][2] * 12, occ[it], groups[it].first)
                .also { s -> groups[it].second?.let { a -> s.put("disorder_assembly", a) } }
        }
        return TestData.snapshot(sites, bonds = (1..4).map { 0 to it }).toString()
    }

    /** Candidate objects exactly as the bridge emits them; duplicates name the earlier candidate with the same kept set. */
    fun candidates(kept: List<List<Int>>): JSONArray {
        val first = HashMap<Set<Int>, String>()
        val arr = JSONArray()
        kept.forEachIndexed { i, k ->
            val id = "candidate-%03d".format(i + 1)
            val dup = first[k.toSet()]
            first.putIfAbsent(k.toSet(), id)
            arr.put(
                JSONObject()
                    .put("candidate_id", id).put("index", i)
                    .put("kept_indices", JSONArray(k))
                    .put("duplicate_of", dup ?: JSONObject.NULL)
                    .put("fingerprint", sha(k.toString()).take(16))
                    .put("snapshot", snapshotOf(k)).put("cif", cifOf(k, id)),
            )
        }
        return arr
    }

    fun warning(message: String, source: String = "molcrys_kit", category: String = "UserWarning") =
        JSONObject().put("source", source).put("category", category).put("message", message)

    /** A full bridge result. Override [sourceText] to tie it to a different source file (hash and byte count). */
    fun json(
        request: CandidateRequest,
        kept: List<List<Int>> = if (request.independentAssemblies) INDEPENDENT else COUPLED,
        warnings: List<JSONObject> = emptyList(),
        sourceText: String = TWO_ASSEMBLIES_CIF,
        sourceName: String = "two.cif",
        edit: (JSONObject) -> Unit = {},
    ): String {
        val cands = candidates(kept)
        val unique = (0 until cands.length()).count { cands.getJSONObject(it).isNull("duplicate_of") }
        val root = JSONObject()
            .put("schema_version", 1).put("bridge_schema", 1)
            .put("method", request.method.wire)
            .put("requested_count", request.count)
            .put("seed", request.seed ?: JSONObject.NULL)
            .put("coupled", request.coupled).put("independent_assemblies", request.independentAssemblies)
            .put("actual_count", kept.size).put("unique_count", unique)
            .put(
                "source",
                JSONObject().put("name", sourceName).put("sha256", sha(sourceText)).put("bytes", sourceText.toByteArray().size),
            )
            .put(
                "options",
                JSONObject().put("max_candidates", CandidateLimits.MAX_CANDIDATES)
                    .put("max_source_bytes", CandidateLimits.MAX_SOURCE_BYTES)
                    .put("max_payload_bytes", CandidateLimits.MAX_PAYLOAD_BYTES),
            )
            .put("warnings", JSONArray(warnings))
            .put("candidates", cands)
        edit(root)
        return root.toString()
    }

    val ENUMERATE_4 = CandidateRequest(DisorderMethod.ENUMERATE, 4, independentAssemblies = true)
    val RANDOM_5_SEED_42 = CandidateRequest(DisorderMethod.RANDOM, 5, seed = 42)

    /** A seeded random result with a repeated sample (candidate-003 repeats candidate-001). */
    fun randomJson(request: CandidateRequest = RANDOM_5_SEED_42): String = json(
        request, kept = listOf(listOf(0, 1, 2), listOf(0, 3, 4), listOf(0, 1, 2), listOf(0, 3, 4), listOf(0, 1, 4)),
        warnings = listOf(warning(MCK_COUPLING), warning(MCK_COUPLING), warning(MCK_DUPLICATES)),
    )
}
