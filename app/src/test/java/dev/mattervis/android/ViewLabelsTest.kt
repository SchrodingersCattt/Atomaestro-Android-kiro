package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ViewLabelsTest {
    @Test fun titleDropsCifExtensionsAndDirectories() {
        assertEquals("DAP-4", ViewLabels.titleOf("DAP-4.cif"))
        assertEquals("DAP-4", ViewLabels.titleOf("DAP-4.CIF.GZ"))
        assertEquals("DAP-4", ViewLabels.titleOf("/storage/emulated/0/Download/DAP-4.cif.gz"))
        assertEquals("a.b", ViewLabels.titleOf("a.b.cif"))
        assertNull(ViewLabels.titleOf(null))
        assertNull(ViewLabels.titleOf("  "))
        assertNull(ViewLabels.titleOf(".cif"))
    }

    @Test fun summaryMatchesTheMatterVisStatusLine() {
        val s = Structure(List(42) { Site("C", it.toFloat(), 0f, 0f, 1f, ".") }, List(39) { Bond(it, it + 1) }, 1)
        assertEquals("42 atoms · 39 bonds", ViewLabels.summary(s))
        val one = Structure(listOf(Site("C", 0f, 0f, 0f, 1f, "1")), emptyList(), 1)
        assertEquals("1 atom · 0 bonds", ViewLabels.summary(one))
        assertEquals("5 atoms · 4 bonds", ViewLabels.summary(SnapshotParser.parse(TestData.disorderedSnapshot().toString())))
    }

    @Test fun cellIsParsedWhenValidAndIgnoredWhenMalformed() {
        val ok = TestData.orderedSnapshot().put("cell", org.json.JSONArray("[[5,0,0],[0,6,0],[0,0,7]]"))
        assertNotNull(SnapshotParser.parse(ok.toString()).cell)
        for (bad in listOf("[[1,0,0],[0,1,0]]", "[[1,0,0],[0,1,0],[0,0]]", "\"x\"", "[[1,0,0],[0,1,0],[0,0,\"a\"]]")) {
            val snap = TestData.orderedSnapshot().put("cell", org.json.JSONTokener(bad).nextValue())
            assertNull(bad, SnapshotParser.parse(snap.toString()).cell)
        }
        assertNull(SnapshotParser.parse(TestData.orderedSnapshot().toString()).cell)
    }
}