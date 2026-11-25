package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SnapshotParserTest {

    private fun failure(json: String): String {
        try {
            SnapshotParser.parse(json)
        } catch (e: SnapshotException) {
            return e.message ?: ""
        }
        fail("expected SnapshotException for $json")
        return ""
    }

    @Test fun parsesSitesBondsRevisionAndDiscoversGroups() {
        val s = SnapshotParser.parse(TestData.disorderedSnapshot(revision = 3).toString())
        assertEquals(5, s.sites.size)
        assertEquals(4, s.bonds.size)
        assertEquals(3, s.revision)
        assertEquals(listOf("1", "2", "10"), s.groups)
        assertEquals(0.7f, s.sites[1].occupancy, 1e-6f)
    }

    @Test fun orderedGroupsAreNeverOffered() {
        val s = SnapshotParser.parse(
            TestData.snapshot(
                listOf(
                    TestData.site("C", 0.0, 0.0, 0.0, group = "0"),
                    TestData.site("C", 1.0, 0.0, 0.0, group = "."),
                    TestData.site("C", 2.0, 0.0, 0.0, group = ""),
                )
            ).toString()
        )
        assertEquals(emptyList<String>(), s.groups)
    }

    @Test fun nonNumericGroupsSortAfterNumericOnes() {
        val s = SnapshotParser.parse(
            TestData.snapshot(listOf("B", "2", "A", "-1", "11").mapIndexed { i, g -> TestData.site("C", i.toDouble(), 0.0, 0.0, group = g) }).toString()
        )
        assertEquals(listOf("-1", "2", "11", "A", "B"), s.groups)
    }

    @Test fun rawOccupancyIsPreservedAlphaIsCappedAndDanglingBondsDropped() {
        val s = SnapshotParser.parse(
            TestData.snapshot(
                listOf(TestData.site("C", 0.0, 0.0, 0.0, 1.7), TestData.site("O", 1.0, 0.0, 0.0, -0.2)),
                bonds = listOf(0 to 1, 0 to 0, 0 to 9),
            ).toString()
        )
        // The model keeps the finite reported values; only the drawable alpha is capped.
        assertEquals(1.7f, s.sites[0].occupancy, 0f)
        assertEquals(-0.2f, s.sites[1].occupancy, 0f)
        assertEquals(255, SnapshotRules.calculateAlpha(s.sites[0].occupancy))
        assertEquals(0, SnapshotRules.calculateAlpha(s.sites[1].occupancy))
        assertEquals(listOf(Bond(0, 1)), s.bonds)
    }

    @Test fun errorsAndMalformedPayloadsAreRejectedWithMessages() {
        assertTrue(failure("""{"error": "Analysis failed: bad cif"}""").contains("bad cif"))
        assertTrue(failure("not json").contains("Malformed"))
        assertTrue(failure("{}").contains("no atom"))
        assertTrue(failure("""{"sites": []}""").contains("no atoms"))
        assertTrue(failure("""{"sites": [{"position": [1, 2]}]}""").contains("position"))
        assertTrue(failure("""{"sites": [{"position": [1, 2, "x"]}]}""").isNotEmpty())
    }

    @Test fun commitResultNeedsSnapshotAndCompleteCif() {
        val ok = SnapshotParser.parseCommit(TestData.commitJson())
        assertEquals(TestData.CIF_TEXT, ok.cif)
        assertEquals(2, ok.structure.revision)

        for (bad in listOf(
            """{"cif": "data_x"}""",
            """{"snapshot": ${TestData.orderedSnapshot()}}""",
            """{"snapshot": ${TestData.orderedSnapshot()}, "cif": null}""",
            """{"snapshot": ${TestData.orderedSnapshot()}, "cif": "loop_"}""",
            """{"error": "boom"}""",
        )) {
            try {
                SnapshotParser.parseCommit(bad)
                fail("accepted $bad")
            } catch (_: SnapshotException) {
            }
        }
    }
}
