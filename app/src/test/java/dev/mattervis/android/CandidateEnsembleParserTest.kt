package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The real [CandidateEnsembleParser] and [CandidateRequest] on the two-assembly sample (no mocks of either). */
class CandidateEnsembleParserTest {
    private val D = CandidateTestData

    private fun refused(code: CandidateErrorCode, request: CandidateRequest? = null, json: String): CandidateException {
        try {
            CandidateEnsembleParser.parse(json, request)
        } catch (e: CandidateException) {
            assertEquals(e.message, code, e.code)
            return e
        }
        fail("expected a $code refusal")
        throw AssertionError()
    }

    @Test fun enumerateOfTwoIndependentAssembliesGivesTheCrossProduct() {
        val e = CandidateEnsembleParser.parse(D.json(D.ENUMERATE_4), D.ENUMERATE_4)
        assertEquals(DisorderMethod.ENUMERATE, e.method)
        assertNull(e.seed)
        assertEquals(4, e.requestedCount); assertEquals(4, e.actualCount); assertEquals(4, e.uniqueCount)
        assertTrue(e.independentAssemblies); assertFalse(e.coupled)
        assertEquals(D.INDEPENDENT, e.candidates.map { it.keptIndices })
        assertEquals(listOf("candidate-001", "candidate-002", "candidate-003", "candidate-004"), e.candidates.map { it.id })
        assertEquals(0, e.duplicateCount); assertFalse(e.fewerThanRequested)
        // Each candidate is ordered: one O and two H, nothing partially occupied, bonds O-H.
        val first = SnapshotParser.parse(e.candidates[0].snapshotJson)
        assertEquals(listOf("O", "H", "H"), first.sites.map { it.symbol })
        assertTrue(first.sites.all { it.occupancy == 1f })
        assertEquals(2, first.bonds.size)
        assertEquals(D.sha(D.TWO_ASSEMBLIES_CIF), e.source.sha256)
        assertEquals(D.TWO_ASSEMBLIES_CIF.toByteArray().size.toLong(), e.source.bytes)
    }

    @Test fun defaultCouplingReturnsFewerAndSaysSoWithoutInventingCandidates() {
        val request = CandidateRequest(DisorderMethod.ENUMERATE, 5)
        val e = CandidateEnsembleParser.parse(D.json(request, warnings = listOf(D.warning(D.MCK_COUPLING))), request)
        assertEquals(5, e.requestedCount); assertEquals(2, e.actualCount)
        assertTrue(e.fewerThanRequested)
        assertEquals(D.COUPLED, e.candidates.map { it.keptIndices })
    }

    @Test fun randomKeepsTheExplicitSeedEveryDuplicateAndEveryWarningVerbatim() {
        val e = CandidateEnsembleParser.parse(D.randomJson(), D.RANDOM_5_SEED_42)
        assertEquals(DisorderMethod.RANDOM, e.method)
        assertEquals(42L, e.seed)
        assertEquals(5, e.actualCount); assertEquals(3, e.uniqueCount); assertEquals(2, e.duplicateCount)
        assertEquals(listOf(null, null, "candidate-001", "candidate-002", null), e.candidates.map { it.duplicateOf })
        // A duplicate is a distinct, retained candidate with its own CIF (upstream commits each sample separately, so
        // the data-block name and bytes may differ); what repeats is the kept set and the commit fingerprint.
        assertTrue("duplicates are retained, not removed", e.candidates[2].isDuplicate && e.candidates[2].cif.isNotBlank())
        assertEquals(e.candidates[0].keptIndices.toSet(), e.candidates[2].keptIndices.toSet())
        assertEquals(e.candidates[0].fingerprint, e.candidates[2].fingerprint)
        assertEquals(e.candidates.size, e.candidates.map { it.id }.toSet().size)
        // Two identical MolCrysKit warnings stay two entries, in order, with their source/category.
        assertEquals(listOf(D.MCK_COUPLING, D.MCK_COUPLING, D.MCK_DUPLICATES), e.warnings.map { it.message })
        assertEquals(listOf("molcrys_kit", "molcrys_kit", "molcrys_kit"), e.warnings.map { it.source })
        assertEquals("UserWarning", e.warnings[0].category)
    }

    @Test fun reportedLimitsAreEchoedExactly() {
        val e = CandidateEnsembleParser.parse(D.json(D.ENUMERATE_4), D.ENUMERATE_4)
        assertEquals(CandidateOptions(16, 8L * 1024 * 1024, 8L * 1024 * 1024), e.options)
    }

    @Test fun aResultProducedUnderOtherLimitsIsRefusedForAFreshRequestButReadableWhenRestored() {
        val other = D.json(D.ENUMERATE_4) { it.getJSONObject("options").put("max_candidates", 64) }
        refused(CandidateErrorCode.FAILED, D.ENUMERATE_4, other)
        assertEquals(64, CandidateEnsembleParser.parse(other).options.maxCandidates)
        refused(CandidateErrorCode.FAILED, null, D.json(D.ENUMERATE_4) { it.getJSONObject("options").put("max_payload_bytes", 0) })
    }

    @Test fun aResultThatDoesNotMatchTheRequestIsRefused() {
        val json = D.json(D.ENUMERATE_4)
        refused(CandidateErrorCode.FAILED, D.ENUMERATE_4.copy(count = 3), json)
        refused(CandidateErrorCode.FAILED, D.ENUMERATE_4.copy(independentAssemblies = false), json)
        refused(CandidateErrorCode.FAILED, D.ENUMERATE_4.copy(method = DisorderMethod.RANDOM, seed = 1), json)
        refused(CandidateErrorCode.FAILED, D.RANDOM_5_SEED_42.copy(seed = 43), D.randomJson())
    }

    @Test fun requestValidationExplainsEachBound() {
        assertNull(D.ENUMERATE_4.validationError())
        assertNull(D.RANDOM_5_SEED_42.validationError())
        assertNull(CandidateRequest(DisorderMethod.RANDOM, 16, seed = CandidateLimits.MAX_SEED).validationError())
        assertNotNull(CandidateRequest(DisorderMethod.ENUMERATE, 0).validationError())
        assertTrue(CandidateRequest(DisorderMethod.ENUMERATE, 17).validationError()!!.contains("16"))
        assertTrue(CandidateRequest(DisorderMethod.RANDOM, 3).validationError()!!.contains("seed"))
        assertNotNull(CandidateRequest(DisorderMethod.RANDOM, 3, seed = -1).validationError())
        assertNotNull(CandidateRequest(DisorderMethod.RANDOM, 3, seed = CandidateLimits.MAX_SEED + 1).validationError())
        assertNotNull(CandidateRequest(DisorderMethod.ENUMERATE, 3, seed = 1).validationError())
    }

    @Test fun errorResultsKeepTheirCodeAndMessage() {
        val cases = mapOf(
            "unavailable" to CandidateErrorCode.UNAVAILABLE, "invalid_cif" to CandidateErrorCode.INVALID_CIF,
            "invalid_request" to CandidateErrorCode.INVALID_REQUEST, "limit" to CandidateErrorCode.LIMIT,
            "failed" to CandidateErrorCode.FAILED, "something-new" to CandidateErrorCode.FAILED,
        )
        for ((wire, code) in cases) {
            val e = refused(code, json = JSONObject().put("error", "boom $wire").put("code", wire).toString())
            assertEquals("boom $wire", e.message)
        }
    }

    @Test fun malformedAndInconsistentPayloadsAreRefusedNotPartiallyShown() {
        refused(CandidateErrorCode.MALFORMED, json = "{not json")
        refused(CandidateErrorCode.MALFORMED, json = D.json(D.ENUMERATE_4) { it.remove("requested_count") })
        refused(CandidateErrorCode.FAILED, json = JSONObject().put("schema_version", 1).put("bridge_schema", 1).toString())
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("schema_version", 2) })
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("bridge_schema", 0) })
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("actual_count", 3) })
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("unique_count", 3) })
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("candidates", JSONArray()) })
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.getJSONObject("source").put("sha256", "XYZ") })
        refused(CandidateErrorCode.FAILED, json = D.json(D.RANDOM_5_SEED_42) { it.put("seed", JSONObject.NULL) })
        // More candidates than requested, ids out of order or repeated, empty CIF, no sites.
        refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { it.put("requested_count", 2) })
        fun badCandidate(edit: (JSONObject) -> Unit) {
            refused(CandidateErrorCode.FAILED, json = D.json(D.ENUMERATE_4) { r -> edit(r.getJSONArray("candidates").getJSONObject(1)) })
        }
        badCandidate { it.put("candidate_id", "candidate-001") }
        badCandidate { it.put("candidate_id", "../../evil") }
        badCandidate { it.put("candidate_id", "candidate-009") }
        badCandidate { it.put("cif", "  ") }
        badCandidate { it.put("snapshot", JSONObject().put("sites", JSONArray())) }
        badCandidate { it.put("kept_indices", JSONArray(listOf(0, -1))) }
        badCandidate { it.put("duplicate_of", "candidate-001") } // claims a repeat of a candidate with a different kept set
    }

    @Test fun theSourceNameIsABaseNameAndAPrivatePathIsRedactedFromWarnings() {
        val priv = "/data/user/0/dev.mattervis.android/cache/cifs/cif-123456.cif"
        val json = D.json(
            D.ENUMERATE_4,
            warnings = listOf(D.warning("could not read $priv"), D.warning("in ${priv.replace('/', '\\')}"), D.warning(D.MCK_COUPLING)),
            sourceName = "C:\\Users\\me\\Downloads/../secret/DAP-4.cif.gz",
        )
        val e = CandidateEnsembleParser.parse(json, D.ENUMERATE_4, listOf(priv, "/data/user/0/dev.mattervis.android/cache/cifs"))
        assertEquals("DAP-4.cif.gz", e.source.name)
        assertEquals(listOf("could not read DAP-4.cif.gz", "in DAP-4.cif.gz", D.MCK_COUPLING), e.warnings.map { it.message })
        val manifest = CandidateZip.manifest(e, "x")
        assertFalse(manifest.contains("/data/user")); assertFalse(manifest.contains("cif-123456")); assertFalse(manifest.contains("secret"))
    }
}
