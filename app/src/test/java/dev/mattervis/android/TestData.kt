package dev.mattervis.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Builds the same JSON shape as MatterVis `mat_viewer.phone` snapshots. */
object TestData {
    fun site(symbol: String, x: Double, y: Double, z: Double, occ: Double = 1.0, group: String = "."): JSONObject =
        JSONObject()
            .put("symbol", symbol)
            .put("position", JSONArray(listOf(x, y, z)))
            .put("occupancy", occ)
            .put("disorder_group", group)

    fun snapshot(sites: List<JSONObject>, bonds: List<Pair<Int, Int>> = emptyList(), revision: Int = 1): JSONObject =
        JSONObject()
            .put("sites", JSONArray(sites))
            .put("bonds", JSONArray(bonds.map { JSONObject().put("left", it.first).put("right", it.second) }))
            .put("revision", revision)

    /** C(.) bonded to two alternative O positions in groups 1 and 2, plus an extra group 10. */
    fun disorderedSnapshot(revision: Int = 1): JSONObject = snapshot(
        listOf(
            site("C", 0.0, 0.0, 0.0, 1.0, "."),
            site("O", 1.2, 0.0, 0.0, 0.7, "1"),
            site("O", -1.2, 0.0, 0.0, 0.3, "2"),
            site("N", 0.0, 1.3, 0.0, 0.5, "10"),
            site("H", 0.0, -1.0, 0.0, 1.0, "0"),
        ),
        bonds = listOf(0 to 1, 0 to 2, 0 to 3, 0 to 4),
        revision = revision,
    )

    fun orderedSnapshot(): JSONObject = snapshot(listOf(site("C", 0.0, 0.0, 0.0), site("O", 1.2, 0.0, 0.0)), listOf(0 to 1))

    const val CIF_TEXT = "data_major\n_cell_length_a 5.0\nloop_\n_atom_site_label\nC1\n"

    fun commitJson(snapshot: JSONObject = disorderedSnapshot(2), cif: String = CIF_TEXT): String =
        JSONObject().put("snapshot", snapshot).put("cif", cif).toString()

    const val SIMPLE_CIF = "data_test\n_cell_length_a 5.0\n"
}

/** Backend whose calls block (non-cancellably, like a running Python call) until the test releases them. */
class GatedBackend : CifBackend {
    class Call(val path: String, val result: CompletableDeferred<String> = CompletableDeferred())

    val analyzeCalls = mutableListOf<Call>()
    val commitCalls = mutableListOf<Call>()

    class GenerateCall(
        val path: String,
        val sourceName: String?,
        val request: CandidateRequest,
        val result: CompletableDeferred<String> = CompletableDeferred(),
    )

    val generateCalls = mutableListOf<GenerateCall>()

    override suspend fun generateCandidates(path: String, sourceName: String?, request: CandidateRequest): String {
        val call = GenerateCall(path, sourceName, request)
        generateCalls.add(call)
        return withContext(NonCancellable) { call.result.await() }
    }

    override suspend fun analyze(path: String): String {
        val call = Call(path)
        analyzeCalls.add(call)
        return withContext(NonCancellable) { call.result.await() }
    }

    override suspend fun commitMajorWithCif(path: String): String {
        val call = Call(path)
        commitCalls.add(call)
        return withContext(NonCancellable) { call.result.await() }
    }
}
