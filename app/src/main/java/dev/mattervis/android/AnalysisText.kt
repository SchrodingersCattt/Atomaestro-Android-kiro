package dev.mattervis.android

import java.util.Locale

/**
 * Turns [AnalysisFacts] into plain titled lines for the Analysis panel. Pure text, no Android types, so the
 * displayed values can be compared with the underlying snapshot in unit tests.
 */
object AnalysisText {
    class Section(val title: String, val lines: List<String>)

    fun sections(f: AnalysisFacts): List<Section> {
        val out = ArrayList<Section>()

        val source = mutableListOf<String>()
        source.add("Source: ${f.sourceName ?: "unnamed"}")
        source.add("Snapshot revision: ${f.revision}")
        source.add(
            when {
                f.preview != null -> "Status: preview of ${f.preview}; the loaded CIF is unchanged"
                f.committed -> "Status: major component committed"
                else -> "Status: as analysed"
            },
        )
        out.add(Section("Snapshot", source))

        val counts = mutableListOf("Sites: ${f.siteCount}", "Bonds: ${f.bondCount}")
        if (f.coordinationCount > 0) counts.add("Coordination records: ${f.coordinationCount}")
        if (f.periodicBondCount > 0) counts.add("Bonds to a periodic image: ${f.periodicBondCount}")
        if (f.committed) counts.add("As loaded, before commit: ${f.loadedSiteCount} sites, ${f.loadedBondCount} bonds")
        out.add(Section("Counts", counts))

        val cell = f.cellParameters
        val vectors = f.cellVectors
        if (cell != null && vectors != null) {
            val lines = mutableListOf(
                "a = ${num(cell.a)} Å, b = ${num(cell.b)} Å, c = ${num(cell.c)} Å",
                "α = ${deg(cell.alpha)}, β = ${deg(cell.beta)}, γ = ${deg(cell.gamma)}",
                "Volume: ${num(cell.volume)} Å³",
            )
            val names = listOf("a", "b", "c")
            for (i in 0 until 3) lines.add("${names[i]}: " + vectors[i].joinToString(", ") { num(it.toDouble()) })
            out.add(Section("Lattice", lines))
        } else {
            out.add(Section("Lattice", listOf("No valid unit cell in this snapshot")))
        }

        out.add(
            Section(
                "Elements",
                f.elements.map { e ->
                    val partial = if (e.partialSites > 0) ", ${e.partialSites} partial (min occupancy ${num(e.minOccupancy.toDouble())})" else ""
                    "${e.symbol}: ${e.sites} ${if (e.sites == 1) "site" else "sites"}$partial"
                },
            )
        )

        val occupancy = mutableListOf<String>()
        if (f.partialSiteCount == 0 && f.aboveOneSiteCount == 0) {
            occupancy.add("All ${f.siteCount} sites fully occupied")
        } else {
            if (f.partialSiteCount > 0) {
                occupancy.add("${f.partialSiteCount} of ${f.siteCount} sites partially occupied")
                occupancy.add("Lowest occupancy: ${num(f.minOccupancy.toDouble())}")
            }
            if (f.aboveOneSiteCount > 0) {
                occupancy.add("${f.aboveOneSiteCount} of ${f.siteCount} sites report occupancy above 1 (highest: ${num(f.maxOccupancy.toDouble())})")
                occupancy.add("Values shown as reported; displayed opacity is capped at 1")
            }
        }
        out.add(Section("Occupancy", occupancy))

        out.add(Section("Disorder", disorderLines(f)))
        return out
    }

    /** Groups are listed per assembly (a group name only has meaning inside its own assembly). */
    private fun disorderLines(f: AnalysisFacts): List<String> {
        if (!f.hasDisorder) return listOf("No disorder groups reported")
        val lines = ArrayList<String>()
        val named = f.assemblies.any { !it.isUnscoped }
        for (a in f.assemblies) {
            val prefix = when {
                a.isUnscoped && !named -> ""
                a.isUnscoped -> "No assembly · "
                else -> "Assembly ${a.key} · "
            }
            for (g in a.groups) lines.add("${prefix}Group ${g.name}: ${g.sites} ${if (g.sites == 1) "site" else "sites"}")
        }
        if (named) lines.add("Ordered sites (always shown): ${f.orderedSiteCount}")
        // View state only: which alternatives the Display layer currently shows. Counts above never change.
        val picked = f.assemblies.filter { it.selectedGroup != null }
        if (picked.isNotEmpty()) {
            for (a in picked) {
                val who = if (a.isUnscoped) (if (named) "No assembly" else "Disorder") else "Assembly ${a.key}"
                lines.add("Display: $who shows group ${a.selectedGroup} only")
            }
            lines.add("Display: ${f.visibleSiteCount} of ${f.siteCount} sites shown")
        }
        return lines
    }

    private fun num(v: Double): String =
        if (Math.abs(v) < 5e-5) "0" else String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
    private fun deg(v: Double): String = num(v) + "°"
}
