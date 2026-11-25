package dev.mattervis.android

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/** How the structure is placed in the viewer. Display geometry only; the analysis result is never touched. */
enum class DisplayMode {
    /** Every site wrapped into the home cell, with the 12 cell edges drawn. */
    UNIT_CELL,

    /** The positions exactly as MolCrysKit reported them (molecules kept contiguous); no cell outline. */
    AS_LOADED;

    companion object {
        /** The mode that is actually shown: Unit cell needs a valid nondegenerate cell, else As loaded. */
        fun effective(structure: Structure?, requested: DisplayMode): DisplayMode =
            if (requested == UNIT_CELL && structure?.lattice != null) UNIT_CELL else AS_LOADED
    }
}

/**
 * A valid, nondegenerate unit cell: rows [a], [b], [c] in Angstrom with the origin at (0, 0, 0), so a Cartesian
 * position is `f0*a + f1*b + f2*c` for fractional coordinates f. Build with [from]; invalid input gives null.
 */
class Lattice private constructor(val a: DoubleArray, val b: DoubleArray, val c: DoubleArray) {
    private val bxc = cross(b, c)
    private val cxa = cross(c, a)
    private val axb = cross(a, b)

    /** Signed cell volume (negative for a left-handed a, b, c). */
    val volume: Double = dot(a, bxc)

    /** True when alpha, beta and gamma are all within [ORTHOGONAL_TOLERANCE_DEG] of 90 degrees. */
    val isOrthogonal: Boolean = run {
        val tol = Math.sin(Math.toRadians(ORTHOGONAL_TOLERANCE_DEG))
        fun right(u: DoubleArray, v: DoubleArray) = abs(dot(u, v)) <= tol * norm(u) * norm(v)
        right(a, b) && right(b, c) && right(c, a)
    }

    /** Cell lengths (Angstrom), angles (degrees) and absolute volume (cubic Angstrom) derived from the vectors. */
    class Parameters(
        val a: Double, val b: Double, val c: Double,
        val alpha: Double, val beta: Double, val gamma: Double,
        val volume: Double,
    )

    fun parameters(): Parameters {
        fun angle(u: DoubleArray, v: DoubleArray): Double =
            Math.toDegrees(Math.acos((dot(u, v) / (norm(u) * norm(v))).coerceIn(-1.0, 1.0)))
        return Parameters(norm(a), norm(b), norm(c), angle(b, c), angle(c, a), angle(a, b), abs(volume))
    }

    /** Fractional coordinates of a Cartesian position. */
    fun toFractional(x: Double, y: Double, z: Double): DoubleArray {
        val p = doubleArrayOf(x, y, z)
        return doubleArrayOf(dot(p, bxc) / volume, dot(p, cxa) / volume, dot(p, axb) / volume)
    }

    fun toCartesian(f0: Double, f1: Double, f2: Double): DoubleArray = doubleArrayOf(
        f0 * a[0] + f1 * b[0] + f2 * c[0],
        f0 * a[1] + f1 * b[1] + f2 * c[1],
        f0 * a[2] + f1 * b[2] + f2 * c[2],
    )

    /** Unit vector along a (0), b (1) or c (2). */
    fun unitAxis(i: Int): FloatArray {
        val v = when (i) { 0 -> a; 1 -> b; else -> c }
        val n = norm(v)
        return floatArrayOf((v[0] / n).toFloat(), (v[1] / n).toFloat(), (v[2] / n).toFloat())
    }

    /** Unit normal of the a-b plane (a x b). */
    fun abNormal(): DoubleArray {
        val n = norm(axb)
        return doubleArrayOf(axb[0] / n, axb[1] / n, axb[2] / n)
    }

    /** Corner k (bit 0 = a, bit 1 = b, bit 2 = c) in Cartesian coordinates. */
    fun corner(k: Int): DoubleArray = toCartesian((k and 1).toDouble(), ((k shr 1) and 1).toDouble(), ((k shr 2) and 1).toDouble())

    /**
     * The home-cell fractional coordinate for [site]. A canonical `fractional_position` from the snapshot is used when it
     * is consistent with the Cartesian position (equal modulo whole lattice translations); otherwise, and for older
     * snapshots without it, the fractional coordinates are computed from the Cartesian position and the cell.
     */
    fun homeFraction(site: Site): DoubleArray {
        val computed = toFractional(site.x.toDouble(), site.y.toDouble(), site.z.toDouble())
        val canonical = site.fractional
        val source = if (canonical != null && agreesModuloLattice(canonical, computed)) {
            doubleArrayOf(canonical.x.toDouble(), canonical.y.toDouble(), canonical.z.toDouble())
        } else {
            computed
        }
        return DoubleArray(3) { wrap(source[it]) }
    }

    private fun agreesModuloLattice(canonical: Vec3, computed: DoubleArray): Boolean {
        val c3 = doubleArrayOf(canonical.x.toDouble(), canonical.y.toDouble(), canonical.z.toDouble())
        for (i in 0..2) {
            val d = c3[i] - computed[i]
            if (!d.isFinite() || abs(d - Math.rint(d)) > CONSISTENCY_TOLERANCE) return false
        }
        return true
    }

    companion object {
        const val ORTHOGONAL_TOLERANCE_DEG = 1.0
        private const val MIN_LENGTH = 1e-3
        private const val MAX_LENGTH = 1e6
        private const val MIN_SIN_PRODUCT = 1e-4
        private const val WRAP_EPSILON = 1e-6
        private const val CONSISTENCY_TOLERANCE = 1e-3

        /** The 12 cell edges as pairs of corner indices (corners differing in exactly one bit). */
        val EDGES: List<IntArray> = buildList {
            for (k in 0 until 8) for (bit in intArrayOf(1, 2, 4)) if (k and bit == 0) add(intArrayOf(k, k or bit))
        }

        /** Maps a fractional coordinate into [0, 1); values within 1e-6 below 1 snap to 0. */
        fun wrap(f: Double): Double {
            val w = f - floor(f)
            return if (w >= 1.0 - WRAP_EPSILON || w < 0.0) 0.0 else w
        }

        /** Null for a missing, malformed, zero-length or (nearly) coplanar cell. */
        fun from(cell: List<List<Float>>?): Lattice? {
            if (cell == null || cell.size != 3 || cell.any { it.size != 3 }) return null
            val rows = cell.map { r -> DoubleArray(3) { r[it].toDouble() } }
            if (rows.any { r -> r.any { !it.isFinite() } }) return null
            val lengths = rows.map { norm(it) }
            if (lengths.any { it < MIN_LENGTH || it > MAX_LENGTH }) return null
            val l = Lattice(rows[0], rows[1], rows[2])
            if (abs(l.volume) < MIN_SIN_PRODUCT * lengths[0] * lengths[1] * lengths[2]) return null
            return l
        }

        private fun dot(u: DoubleArray, v: DoubleArray) = u[0] * v[0] + u[1] * v[1] + u[2] * v[2]
        private fun norm(u: DoubleArray) = sqrt(dot(u, u))
        private fun cross(u: DoubleArray, v: DoubleArray) =
            doubleArrayOf(u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
    }
}
