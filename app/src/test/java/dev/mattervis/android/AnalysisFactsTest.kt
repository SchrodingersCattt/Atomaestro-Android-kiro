package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeNotNull

/** Analysis values must match the underlying immutable snapshot and never invent chemistry. */
class AnalysisFactsTest {
    private val dap4: Structure by lazy {
        SnapshotParser.parse(optionalAnalysisFactsTestFixture().bufferedReader().readText())
    }

    private fun lines(f: AnalysisFacts, title: String) = AnalysisText.sections(f).single { it.title == title }.lines

    @Test fun realSnapshotCountsMatchTheSnapshotItself() {
        val f = AnalysisFacts.of(dap4, "DAP-4.cif")
        assertEquals("DAP-4.cif", f.sourceName)
        assertEquals(dap4.revision, f.revision)
        assertEquals(368, f.siteCount)
        assertEquals(344, f.bondCount)
        assertEquals(dap4.bonds.count { it.isStick }, f.bondCount)
        assertEquals(dap4.bonds.count { !it.isStick }, f.coordinationCount)
        assertEquals(f.siteCount, f.elements.sumOf { it.sites })
        assertEquals(setOf("C", "Cl", "H", "N", "O"), f.elements.map { it.symbol }.toSet())
        assertEquals(dap4.sites.count { it.occupancy < 1f }, f.partialSiteCount)
        assertEquals(dap4.sites.minOf { it.occupancy }, f.minOccupancy, 0f)
        assertEquals(f.partialSiteCount, f.elements.sumOf { it.partialSites })
        assertEquals(dap4.groups, f.groups.map { it.name })
        for (g in f.groups) assertEquals(dap4.sites.count { s -> s.group == g.name }, g.sites)
        assertFalse(f.committed)
        assertEquals(f.siteCount, f.loadedSiteCount)
    }

    @Test fun latticeVectorsAndParametersComeFromTheReportedCell() {
        val f = AnalysisFacts.of(dap4, "DAP-4.cif")
        assertEquals(dap4.cell, f.cellVectors)
        val p = f.cellParameters!!
        for (len in listOf(p.a, p.b, p.c)) assertEquals(14.4264, len, 1e-3)
        for (angle in listOf(p.alpha, p.beta, p.gamma)) assertEquals(90.0, angle, 1e-6)
        assertEquals(14.4264 * 14.4264 * 14.4264, p.volume, 0.05)
        val text = lines(f, "Lattice")
        assertTrue(text.toString(), text[0].startsWith("a = 14.4264 Å, b = 14.4264 Å, c = 14.4264 Å"))
        assertEquals("α = 90°, β = 90°, γ = 90°", text[1])
        assertEquals("a: 14.4264, 0, 0", text[3])
    }

    @Test fun triclinicParametersAreMathematicallyCorrect() {
        val lat = Lattice.from(listOf(listOf(10f, 0f, 0f), listOf(2f, 9f, 0f), listOf(1f, 2f, 8f)))!!
        val p = lat.parameters()
        assertEquals(10.0, p.a, 1e-9)
        assertEquals(Math.sqrt(85.0), p.b, 1e-9)
        assertEquals(Math.sqrt(69.0), p.c, 1e-9)
        assertEquals(720.0, p.volume, 1e-6) // triangular matrix: 10 * 9 * 8
        assertEquals(Math.toDegrees(Math.acos((2.0 * 1 + 9.0 * 2) / (Math.sqrt(85.0) * Math.sqrt(69.0)))), p.alpha, 1e-9)
        assertEquals(Math.toDegrees(Math.acos(10.0 * 1 / (10.0 * Math.sqrt(69.0)))), p.beta, 1e-9)
        assertEquals(Math.toDegrees(Math.acos(10.0 * 2 / (10.0 * Math.sqrt(85.0)))), p.gamma, 1e-9)
    }

    @Test fun missingOrInvalidCellIsReportedAsAbsentNotInvented() {
        val none = AnalysisFacts.of(SnapshotParser.parse(TestData.orderedSnapshot().toString()), "x.cif")
        assertNull(none.cellVectors)
        assertNull(none.cellParameters)
        assertEquals(listOf("No valid unit cell in this snapshot"), lines(none, "Lattice"))

        val degenerate = TestData.orderedSnapshot().put("cell", JSONArray("[[10,0,0],[20,0,0],[0,0,10]]"))
        val f = AnalysisFacts.of(SnapshotParser.parse(degenerate.toString()), "x.cif")
        assertNull(f.cellParameters)
        assertNull(f.cellVectors)
    }

    @Test fun disorderAndOccupancyShowOnlyWhatIsPresent() {
        val s = SnapshotParser.parse(TestData.disorderedSnapshot().toString())
        val f = AnalysisFacts.of(s, "d.cif")
        assertTrue(f.hasDisorder)
        assertEquals(listOf("1" to 1, "2" to 1, "10" to 1), f.groups.map { it.name to it.sites })
        assertEquals(3, f.partialSiteCount) // 0.7, 0.3, 0.5
        assertEquals(0.3f, f.minOccupancy, 0f)
        assertEquals(listOf("Group 1: 1 site", "Group 2: 1 site", "Group 10: 1 site"), lines(f, "Disorder"))
        assertEquals(listOf("3 of 5 sites partially occupied", "Lowest occupancy: 0.3"), lines(f, "Occupancy"))

        val ordered = AnalysisFacts.of(SnapshotParser.parse(TestData.orderedSnapshot().toString()), "o.cif")
        assertFalse(ordered.hasDisorder)
        assertEquals(listOf("No disorder groups reported"), lines(ordered, "Disorder"))
        assertEquals(listOf("All 2 sites fully occupied"), lines(ordered, "Occupancy"))
    }

    private fun overOneSnapshot() = SnapshotParser.parse(
        TestData.snapshot(
            listOf(
                TestData.site("C", 0.0, 0.0, 0.0, 1.02),
                TestData.site("O", 1.2, 0.0, 0.0, 0.5),
                TestData.site("N", 0.0, 1.3, 0.0, 1.0),
            )
        ).toString()
    )

    @Test fun occupancyAboveOneIsKeptAsReportedInModelAndAnalysis() {
        val s = overOneSnapshot()
        assertEquals(1.02f, s.sites[0].occupancy, 0f)
        assertEquals(0.5f, s.sites[1].occupancy, 0f)
        assertEquals(1.0f, s.sites[2].occupancy, 0f)
        val f = AnalysisFacts.of(s, "o.cif")
        assertEquals(1.02f, f.maxOccupancy, 0f)
        assertEquals(1, f.aboveOneSiteCount)
        assertEquals(1, f.partialSiteCount)
        assertEquals(
            listOf(
                "1 of 3 sites partially occupied",
                "Lowest occupancy: 0.5",
                "1 of 3 sites report occupancy above 1 (highest: 1.02)",
                "Values shown as reported; displayed opacity is capped at 1",
            ),
            lines(f, "Occupancy"),
        )
        // Only above-one sites: never called fully occupied.
        val only = AnalysisFacts.of(SnapshotParser.parse(TestData.snapshot(listOf(TestData.site("C", 0.0, 0.0, 0.0, 1.02))).toString()), "o.cif")
        assertFalse(lines(only, "Occupancy").any { it.contains("fully occupied") })
    }

    @Test fun renderingAlphaIsCappedButNormalValuesAreUnchanged() {
        assertEquals(255, SnapshotRules.calculateAlpha(1.02f))
        assertEquals(255, SnapshotRules.calculateAlpha(1.0f))
        assertEquals(127, SnapshotRules.calculateAlpha(0.5f))
        assertEquals(0, SnapshotRules.calculateAlpha(-0.1f))
        val scene = SceneModel(overOneSnapshot())
        assertEquals(1f, scene.alpha[0], 0f)
        assertEquals(127 / 255f, scene.alpha[1], 0f)
        assertEquals(1.02f, overOneSnapshot().sites[0].occupancy, 0f) // scene building did not alter the model
    }

    @Test fun valuesThatOverflowFloatAreRejectedWithAClearError() {
        fun rejects(site: org.json.JSONObject, text: String) {
            val e = org.junit.Assert.assertThrows(SnapshotException::class.java) {
                SnapshotParser.parse(TestData.snapshot(listOf(site)).toString())
            }
            assertTrue(e.message, e.message!!.contains(text))
        }
        rejects(TestData.site("C", 1e300, 0.0, 0.0), "position too large")
        rejects(TestData.site("C", 0.0, -1e39, 0.0), "position too large")
        rejects(TestData.site("C", 0.0, 0.0, 0.0, 1e39), "occupancy too large")
        rejects(TestData.site("C", 0.0, 0.0, 0.0, 1.0).put("occupancy", Double.MAX_VALUE), "occupancy too large")
    }

    @Test fun elementRowsCountSitesAndPartialSitesPerElement() {
        val f = AnalysisFacts.of(SnapshotParser.parse(TestData.disorderedSnapshot().toString()), "d.cif")
        val o = f.elements.single { it.symbol == "O" }
        assertEquals(2, o.sites)
        assertEquals(2, o.partialSites)
        assertEquals(0.3f, o.minOccupancy, 0f)
        assertEquals("O: 2 sites, 2 partial (min occupancy 0.3)", lines(f, "Elements").first())
        assertEquals("C: 1 site", lines(f, "Elements").single { it.startsWith("C:") })
    }

    @Test fun bondCountsSeparateCoordinationRecordsAndPeriodicImages() {
        val sites = listOf(TestData.site("C", 0.5, 0.0, 0.0), TestData.site("O", 9.5, 0.0, 0.0), TestData.site("Zn", 5.0, 0.0, 0.0))
        val bonds = listOf(
            JSONObject().put("left", 0).put("right", 1).put("role", "covalent").put("vector_A", JSONArray(listOf(-1.0, 0.0, 0.0))), // image bond
            JSONObject().put("left", 0).put("right", 2).put("role", "covalent").put("vector_A", JSONArray(listOf(4.5, 0.0, 0.0))),   // plain
            JSONObject().put("left", 1).put("right", 2).put("role", "coordination").put("vector_A", JSONArray(listOf(-4.5, 0.0, 0.0))),
        )
        val s = SnapshotParser.parse(JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray(bonds)).put("revision", 4).toString())
        val f = AnalysisFacts.of(s, "p.cif")
        assertEquals(4, f.revision)
        assertEquals(2, f.bondCount)
        assertEquals(1, f.coordinationCount)
        assertEquals(1, f.periodicBondCount)
        val counts = lines(f, "Counts")
        assertTrue(counts.contains("Sites: 3"))
        assertTrue(counts.contains("Bonds: 2"))
        assertTrue(counts.contains("Coordination records: 1"))
        assertTrue(counts.contains("Bonds to a periodic image: 1"))
    }

    @Test fun committedSnapshotKeepsTheOriginalCountsAlongsideTheCurrentOnes() {
        val loaded = SnapshotParser.parse(TestData.disorderedSnapshot().toString())
        val committedSnap = TestData.snapshot(
            listOf(TestData.site("C", 0.0, 0.0, 0.0), TestData.site("O", 1.2, 0.0, 0.0, 0.7, "1")), listOf(0 to 1), revision = 2,
        )
        val committed = SnapshotParser.parse(committedSnap.toString())
        val f = AnalysisFacts.of(committed, "a.cif", committed = true, loaded = loaded)
        assertEquals(2, f.revision)
        assertEquals(2, f.siteCount)
        assertEquals(5, f.loadedSiteCount)
        assertEquals(4, f.loadedBondCount)
        assertTrue(lines(f, "Snapshot").contains("Status: major component committed"))
        assertTrue(lines(f, "Counts").contains("As loaded, before commit: 5 sites, 4 bonds"))
        assertTrue(lines(f, "Snapshot").contains("Snapshot revision: 2"))
        // The facts did not modify either snapshot.
        assertEquals(5, loaded.sites.size)
        assertEquals(2, committed.sites.size)
    }

    @Test fun analysisIsPureAndRepeatable() {
        val a = AnalysisText.sections(AnalysisFacts.of(dap4, "DAP-4.cif")).map { it.title to it.lines }
        val b = AnalysisText.sections(AnalysisFacts.of(dap4, "DAP-4.cif")).map { it.title to it.lines }
        assertEquals(a, b)
        assertEquals(listOf("Snapshot", "Counts", "Lattice", "Elements", "Occupancy", "Disorder"), a.map { it.first })
        assertNotNull(a)
    }

    @Test fun noOpenFileShowsAnEmptyStateInsteadOfFacts() {
        val layout = java.io.File("src/main/res/layout/view_controls.xml").readText()
        assertTrue(layout.contains("@+id/analysisEmpty"))
        assertTrue(java.io.File("src/main/res/values/strings.xml").readText().contains("Open a CIF to see its analysis."))
        // MainActivity only builds facts from a non-null structure.
        val activity = java.io.File("src/main/java/dev/mattervis/android/MainActivity.kt").readText()
        assertTrue(activity.indexOf("if (structure == null) return") in 0 until activity.indexOf("AnalysisFacts.of("))
    }
}

private fun optionalAnalysisFactsTestFixture(): java.io.InputStream {
    val stream = object {}.javaClass.getResourceAsStream("/dap4_snapshot.json")
    assumeNotNull(stream)
    return requireNotNull(stream)
}
