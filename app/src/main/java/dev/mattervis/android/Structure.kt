package dev.mattervis.android

import org.json.JSONException
import org.json.JSONObject

class SnapshotException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class Site(
    val symbol: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val occupancy: Float,
    val group: String,
    /** Canonical `fractional_position` from newer snapshots (null for older ones). */
    val fractional: Vec3? = null,
    /** Canonical `image_shift` (lattice translation relative to the home cell) from newer snapshots, if reported. */
    val imageShift: List<Int>? = null,
    /**
     * Canonical `disorder_assembly` ([Assembly.UNSCOPED] when the snapshot has none). Disorder groups are only
     * comparable inside one assembly.
     */
    val assembly: String = Assembly.UNSCOPED,
)

data class Vec3(val x: Float, val y: Float, val z: Float) {
    val isNonZero: Boolean get() = x * x + y * y + z * z > 1e-12f
}

/**
 * A canonical bond record. [vector] is MatterVis' `vector_A`: the Cartesian displacement drawn from the
 * [left] site (it may end at a periodic image of [right]). It is null only for older snapshots without it.
 * [role] is `covalent` (drawn as a stick) or `coordination` (never drawn as a stick).
 */
data class Bond(
    val left: Int,
    val right: Int,
    val role: String = ROLE_COVALENT,
    val vector: Vec3? = null,
    /** Canonical `right_image_shift`: [left] at cell q is bonded to [right] at cell q + shift (null for older snapshots). */
    val rightImageShift: List<Int>? = null,
) {
    val isStick: Boolean get() = role == ROLE_COVALENT

    companion object {
        const val ROLE_COVALENT = "covalent"
        const val ROLE_COORDINATION = "coordination"
    }
}

data class Structure(
    val sites: List<Site>,
    val bonds: List<Bond>,
    val revision: Int,
    /** Lattice vectors a, b, c (rows, Angstrom) when the snapshot reports a valid cell; used only for the axis key. */
    val cell: List<List<Float>>? = null,
) {
    /** The valid nondegenerate unit cell, or null when [cell] is missing or invalid (Unit cell mode is then unavailable). */
    val lattice: Lattice? = Lattice.from(cell)

    /**
     * Disorder assemblies that need user selection, each with its own groups (ordered "0", "." and "" excluded).
     * Sites without an assembly form one [Assembly.UNSCOPED] family. Empty when nothing is disordered.
     */
    val assemblies: List<Assembly> = sites
        .filterNot { SnapshotRules.isOrderedGroup(it.group) }
        .groupBy { it.assembly }
        .map { (key, members) -> Assembly(key, members.map { it.group }.distinct().sortedWith(GROUP_ORDER)) }
        .sortedWith(compareBy(Assembly.ORDER) { it.key })

    /** Distinct disorder group names across all assemblies (a name may exist in several assemblies). */
    val groups: List<String> = sites.map { it.group }
        .filterNot { SnapshotRules.isOrderedGroup(it) }
        .distinct()
        .sortedWith(GROUP_ORDER)

    companion object {
        /** Numeric groups first in numeric order, then the rest alphabetically. */
        val GROUP_ORDER: Comparator<String> = Comparator { a, b ->
            val ia = a.toIntOrNull()
            val ib = b.toIntOrNull()
            when {
                ia != null && ib != null -> ia.compareTo(ib)
                ia != null -> -1
                ib != null -> 1
                else -> a.compareTo(b)
            }
        }
    }
}

/** Parses the Python snapshot dict (as JSON) into a [Structure]. No chemistry happens here. */
object SnapshotParser {

    fun parse(json: String): Structure {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw SnapshotException("Malformed result from Python: ${e.message}", e)
        }
        return parse(root)
    }

    fun parse(root: JSONObject): Structure {
        if (root.has("error")) throw SnapshotException(root.optString("error", "unknown error"))
        try {
            val arr = root.optJSONArray("sites") ?: throw SnapshotException("Result has no atom sites")
            if (arr.length() == 0) throw SnapshotException("Structure contains no atoms")
            val sites = ArrayList<Site>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                val p = s.getJSONArray("position")
                if (p.length() != 3) throw SnapshotException("Site $i has an invalid position")
                val x = p.getDouble(0)
                val y = p.getDouble(1)
                val z = p.getDouble(2)
                val occ = if (s.has("occupancy")) s.getDouble("occupancy") else 1.0
                if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !occ.isFinite()) {
                    throw SnapshotException("Site $i has a non-finite value")
                }
                // The model is Float: a finite Double beyond Float range would become Infinity and be drawn.
                val fx = x.toFloat(); val fy = y.toFloat(); val fz = z.toFloat(); val fo = occ.toFloat()
                if (!fx.isFinite() || !fy.isFinite() || !fz.isFinite()) {
                    throw SnapshotException("Site $i has a position too large to display")
                }
                if (!fo.isFinite()) throw SnapshotException("Site $i has an occupancy too large to display")
                sites.add(
                    Site(
                        symbol = s.optString("symbol", ""),
                        x = fx, y = fy, z = fz,
                        // Reported value kept (e.g. 1.02 from 1.02(1)); only rendering caps opacity.
                        occupancy = fo,
                        group = if (s.isNull("disorder_group")) "." else s.optString("disorder_group", "."),
                        assembly = Assembly.normalize(if (s.isNull("disorder_assembly")) null else s.optString("disorder_assembly", "")),
                        fractional = parseVector(s.optJSONArray("fractional_position")),
                        imageShift = parseShift(s.optJSONArray("image_shift")),
                    )
                )
            }
            val bonds = ArrayList<Bond>()
            val barr = root.optJSONArray("bonds")
            if (barr != null) {
                for (i in 0 until barr.length()) {
                    val b = barr.getJSONObject(i)
                    val l = b.getInt("left")
                    val r = b.getInt("right")
                    if (l !in sites.indices || r !in sites.indices) continue
                    val role = if (b.isNull("role")) Bond.ROLE_COVALENT else b.optString("role", Bond.ROLE_COVALENT)
                        .ifEmpty { Bond.ROLE_COVALENT }
                    val vector = parseVector(b.optJSONArray("vector_A"))
                    // A self bond is only real when its vector is a valid nonzero periodic-image displacement.
                    if (l == r && (vector == null || !vector.isNonZero)) continue
                    bonds.add(Bond(l, r, role, vector, parseShift(b.optJSONArray("right_image_shift"))))
                }
            }
            return Structure(sites, bonds, root.optInt("revision", 1), parseCell(root))
        } catch (e: JSONException) {
            throw SnapshotException("Malformed structure data: ${e.message}", e)
        }
    }

    private fun parseVector(a: org.json.JSONArray?): Vec3? {
        if (a == null || a.length() != 3) return null
        val v = (0 until 3).map { a.optDouble(it, Double.NaN) }
        if (v.any { !it.isFinite() }) return null
        val f = Vec3(v[0].toFloat(), v[1].toFloat(), v[2].toFloat())
        // Optional metadata: a component that overflows Float is ignored rather than drawn as Infinity.
        return if (f.x.isFinite() && f.y.isFinite() && f.z.isFinite()) f else null
    }

    /** Optional metadata: anything that is not three whole numbers is ignored. */
    private fun parseShift(a: org.json.JSONArray?): List<Int>? {
        if (a == null || a.length() != 3) return null
        val v = (0 until 3).map { a.optDouble(it, Double.NaN) }
        if (v.any { !it.isFinite() || it != Math.rint(it) || Math.abs(it) > 1e6 }) return null
        return v.map { it.toInt() }
    }

    /** The lattice is optional and cosmetic: anything malformed is ignored rather than failing the load. */
    private fun parseCell(root: JSONObject): List<List<Float>>? {
        val rows = root.optJSONArray("cell") ?: return null
        if (rows.length() != 3) return null
        val out = ArrayList<List<Float>>(3)
        for (i in 0 until 3) {
            val row = rows.optJSONArray(i) ?: return null
            if (row.length() != 3) return null
            val v = (0 until 3).map { row.optDouble(it, Double.NaN) }
            if (v.any { !it.isFinite() }) return null
            val f = v.map { it.toFloat() }
            if (f.any { !it.isFinite() }) return null
            out.add(f)
        }
        return out
    }

    /** Parsed result of the commit-and-export bridge call. */
    data class CommitResult(val structure: Structure, val cif: String)

    fun parseCommit(json: String): CommitResult {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw SnapshotException("Malformed result from Python: ${e.message}", e)
        }
        if (root.has("error")) throw SnapshotException(root.optString("error", "unknown error"))
        val snap = root.optJSONObject("snapshot") ?: throw SnapshotException("Commit result has no snapshot")
        val cif = if (root.has("cif") && !root.isNull("cif")) root.optString("cif", "") else ""
        validateCif(cif)
        return CommitResult(parse(snap), cif)
    }

    /** Minimal sanity check; the content itself comes from upstream, never synthesized here. */
    fun validateCif(cif: String) {
        if (cif.isBlank()) throw SnapshotException("Commit result has no CIF text")
        val hasDataBlock = cif.lineSequence().any { it.trimStart().startsWith("data_", ignoreCase = true) }
        if (!hasDataBlock) throw SnapshotException("Commit result is not a valid CIF (no data_ block)")
    }
}
