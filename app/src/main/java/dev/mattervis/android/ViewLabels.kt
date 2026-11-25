package dev.mattervis.android

/** Plain text shown around the viewport (MatterVis status line style: "DAP-4 · 42 atoms · 39 bonds"). */
object ViewLabels {

    /** File name without the .cif / .cif.gz extension; null for blank names. */
    fun titleOf(sourceName: String?): String? {
        var name = sourceName?.trim()?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
        for (ext in listOf(".gz", ".cif")) {
            if (name.endsWith(ext, ignoreCase = true)) name = name.dropLast(ext.length)
        }
        return name.takeIf { it.isNotBlank() }
    }

    /** Status line under the title: atom and bond counts only. Disorder is a nested Display control, not global text. */
    fun summary(structure: Structure): String {
        val atoms = structure.sites.size
        val bonds = structure.bonds.count { it.isStick }
        return listOf(
            "$atoms ${if (atoms == 1) "atom" else "atoms"}",
            "$bonds ${if (bonds == 1) "bond" else "bonds"}",
        ).joinToString(" · ")
    }
}
