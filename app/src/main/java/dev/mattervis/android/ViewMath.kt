package dev.mattervis.android

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * User-controlled orientation and zoom of the structure. Pure Kotlin so interaction rules can be unit tested.
 *
 * The orientation is a row-major 3x3 rotation matrix that maps structure coordinates (centred, Angstrom)
 * to view coordinates (x right, y up, z towards the viewer). It is re-orthonormalised after every change so
 * a long drag can never skew the picture, and non-finite or absurd inputs are ignored.
 */
class ViewTransform {
    companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 8f
        const val INITIAL_YAW = -0.5f
        const val INITIAL_PITCH = 0.35f

        /** A drag across the short side of the view turns the structure by half a turn. */
        const val RADIANS_PER_VIEW_EXTENT = PI.toFloat()

        /** No single touch event may rotate further than this (guards against corrupt deltas). */
        const val MAX_STEP = (PI / 2).toFloat()
    }

    private val r = FloatArray(9)
    private var home: FloatArray? = null
    private var homeYaw = 0f
    private var homePitch = 0f
    var zoom = 1f
        private set

    init {
        reset()
    }

    /**
     * Sets the orientation that [reset] returns to: [rotation] (row-major 3x3) followed by a screen yaw / pitch,
     * or the default orbit start when null or not a usable rotation. Does not move the current view.
     */
    fun setHome(rotation: FloatArray?, yaw: Float = 0f, pitch: Float = 0f) {
        val ok = rotation != null && rotation.size == 9 && rotation.all { it.isFinite() } && yaw.isFinite() && pitch.isFinite()
        home = if (ok) rotation!!.copyOf() else null
        homeYaw = if (ok) yaw else 0f
        homePitch = if (ok) pitch else 0f
    }

    /** Initial orientation and fit-to-view zoom. */
    fun reset() {
        val h = home
        if (h == null) {
            setIdentity()
            rotateScreen(INITIAL_YAW, INITIAL_PITCH)
        } else {
            System.arraycopy(h, 0, r, 0, 9)
            orthonormalize()
            if (homeYaw != 0f || homePitch != 0f) rotateScreen(homeYaw, homePitch)
        }
        zoom = 1f
    }

    /** Fit to view: zoom back to 1 while keeping the current orientation. */
    fun fit() {
        zoom = 1f
    }

    /** Immutable copy of orientation and zoom. */
    internal class Snapshot internal constructor(rotation: FloatArray, val zoom: Float) {
        private val rot: FloatArray = rotation.copyOf()

        /** A fresh copy of the row-major 3x3 orientation. */
        fun rotation(): FloatArray = rot.copyOf()
    }

    internal fun takeSnapshot(): Snapshot = Snapshot(r, zoom)

    /**
     * Restores a snapshot. Returns false and changes nothing when the matrix is not a usable rotation
     * (wrong size, non-finite, rows far from unit length) or the zoom is non-finite or outside the allowed range.
     */
    internal fun restoreSnapshot(s: Snapshot): Boolean {
        val m = s.rotation()
        if (m.size != 9 || !m.all { it.isFinite() }) return false
        if (!s.zoom.isFinite() || s.zoom < MIN_ZOOM || s.zoom > MAX_ZOOM) return false
        for (row in 0 until 3) {
            val len2 = m[row * 3] * m[row * 3] + m[row * 3 + 1] * m[row * 3 + 1] + m[row * 3 + 2] * m[row * 3 + 2]
            if (len2 < 0.5f || len2 > 2f) return false
        }
        // The rows of a genuine orientation must be linearly independent and right-handed.
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        if (det !in 0.99f..1.01f) return false
        val backup = r.copyOf()
        System.arraycopy(m, 0, r, 0, 9)
        orthonormalize()
        if (!r.all { it.isFinite() }) {
            System.arraycopy(backup, 0, r, 0, 9)
            return false
        }
        zoom = s.zoom
        return true
    }

    /** Touch drag in pixels. Returns false (and changes nothing) for unusable input. */
    fun dragBy(dxPx: Float, dyPx: Float, extentPx: Float): Boolean {
        if (!dxPx.isFinite() || !dyPx.isFinite() || !extentPx.isFinite() || extentPx <= 0f) return false
        val k = RADIANS_PER_VIEW_EXTENT / extentPx
        return rotateScreen(dxPx * k, dyPx * k)
    }

    /**
     * Rotates about the screen's vertical axis by [yaw] (positive: the near side moves right) and
     * about its horizontal axis by [pitch] (positive: the near side moves down).
     */
    fun rotateScreen(yaw: Float, pitch: Float): Boolean {
        if (!yaw.isFinite() || !pitch.isFinite()) return false
        val y = yaw.coerceIn(-MAX_STEP, MAX_STEP)
        val p = pitch.coerceIn(-MAX_STEP, MAX_STEP)
        val cy = cos(y); val sy = sin(y)
        val cp = cos(p); val sp = sin(p)
        // Ry(yaw): x' = x cos + z sin, z' = -x sin + z cos
        val ry = floatArrayOf(cy, 0f, sy, 0f, 1f, 0f, -sy, 0f, cy)
        // Rx(pitch): y' = y cos - z sin, z' = y sin + z cos
        val rx = floatArrayOf(1f, 0f, 0f, 0f, cp, -sp, 0f, sp, cp)
        val tmp = FloatArray(9)
        multiply3(ry, r, tmp)
        multiply3(rx, tmp, r)
        orthonormalize()
        return true
    }

    /** Multiplicative zoom (pinch). Returns false for unusable factors. */
    fun scaleBy(factor: Float): Boolean {
        if (!factor.isFinite() || factor <= 0f) return false
        zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        return true
    }

    fun copyRotation(out: FloatArray) {
        System.arraycopy(r, 0, out, 0, 9)
    }

    /** View-space vector for a structure-space vector: out = R * (x, y, z). */
    fun apply(x: Float, y: Float, z: Float, out: FloatArray) {
        out[0] = r[0] * x + r[1] * y + r[2] * z
        out[1] = r[3] * x + r[4] * y + r[5] * z
        out[2] = r[6] * x + r[7] * y + r[8] * z
    }

    private fun setIdentity() {
        java.util.Arrays.fill(r, 0f)
        r[0] = 1f; r[4] = 1f; r[8] = 1f
    }

    private fun orthonormalize() {
        normalizeRow(0)
        val d = r[0] * r[3] + r[1] * r[4] + r[2] * r[5]
        for (i in 0..2) r[3 + i] -= d * r[i]
        normalizeRow(1)
        r[6] = r[1] * r[5] - r[2] * r[4]
        r[7] = r[2] * r[3] - r[0] * r[5]
        r[8] = r[0] * r[4] - r[1] * r[3]
    }

    private fun normalizeRow(row: Int) {
        val o = row * 3
        val n = sqrt(r[o] * r[o] + r[o + 1] * r[o + 1] + r[o + 2] * r[o + 2])
        if (n > 1e-12f) for (i in 0..2) r[o + i] /= n
    }

    private fun multiply3(a: FloatArray, b: FloatArray, out: FloatArray) {
        for (i in 0..2) for (j in 0..2) {
            out[i * 3 + j] = a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
        }
    }
}

/**
 * Perspective camera that looks at the structure centre from +z. The camera distance is derived from the
 * bounding sphere, so the structure fits at any rotation; zoom narrows the field of view instead of moving
 * the camera, so the eye never ends up inside the structure.
 */
object Camera {
    const val FOV_Y_DEGREES = 30f

    /** Fraction of the half-viewport the bounding sphere may fill at zoom 1. */
    const val FILL = 0.92f

    fun distance(boundRadius: Float, aspect: Float): Float {
        val halfV = Math.toRadians(FOV_Y_DEGREES / 2.0).toFloat()
        val tanH = tan(halfV) * aspect
        val tanHalf = min(tan(halfV), tanH) * FILL
        val sinAlpha = sin(atan(tanHalf))
        return boundRadius / sinAlpha
    }

    fun near(distance: Float, boundRadius: Float): Float = max((distance - boundRadius) * 0.9f, distance * 0.02f)
    fun far(distance: Float, boundRadius: Float): Float = distance + boundRadius * 1.1f

    /** Column-major OpenGL perspective projection. */
    fun projection(boundRadius: Float, aspect: Float, zoom: Float, out: FloatArray) {
        val d = distance(boundRadius, aspect)
        val n = near(d, boundRadius)
        val f = far(d, boundRadius)
        val top = n * tan(Math.toRadians(FOV_Y_DEGREES / 2.0).toFloat()) / zoom
        val right = top * aspect
        java.util.Arrays.fill(out, 0f)
        out[0] = n / right
        out[5] = n / top
        out[10] = -(f + n) / (f - n)
        out[11] = -1f
        out[14] = -2f * f * n / (f - n)
    }

    /** Column-major model-view: rotate by [rotation] (row-major 3x3), then move [distance] in front of the eye. */
    fun modelView(rotation: FloatArray, distance: Float, out: FloatArray) {
        java.util.Arrays.fill(out, 0f)
        for (row in 0..2) for (col in 0..2) out[col * 4 + row] = rotation[row * 3 + col]
        out[14] = -distance
        out[15] = 1f
    }

    /** Multiplies a column-major 4x4 with a point (w = 1); writes clip x, y, z, w. */
    fun transform(m: FloatArray, x: Float, y: Float, z: Float, out: FloatArray) {
        for (row in 0..3) out[row] = m[row] * x + m[4 + row] * y + m[8 + row] * z + m[12 + row]
    }

    /** a * b for column-major 4x4 matrices. */
    fun multiply(a: FloatArray, b: FloatArray, out: FloatArray) {
        val t = FloatArray(16)
        for (col in 0..3) for (row in 0..3) {
            var s = 0f
            for (k in 0..3) s += a[k * 4 + row] * b[col * 4 + k]
            t[col * 4 + row] = s
        }
        System.arraycopy(t, 0, out, 0, 16)
    }
}


/**
 * Orthographic camera used in Unit cell mode, so a face-on cubic cell is a true square like the MatterVis
 * reference. The visible half-height at zoom 1 is derived from the actual projected extents of everything that
 * has to be shown ([SceneModel.fitExtents]), so the picture is tightly fitted for the current orientation.
 */
object OrthoCamera {
    /** Fraction of the half-viewport the fitted content may fill at zoom 1. */
    const val FILL = 0.92f

    /** Half-height (Angstrom) of the visible region at zoom 1 for content half extents [hx], [hy]. */
    fun halfHeight(hx: Float, hy: Float, aspect: Float): Float = max(hy, hx / aspect) / FILL

    fun distance(boundRadius: Float): Float = 2f * boundRadius

    fun near(boundRadius: Float): Float = distance(boundRadius) - boundRadius * 1.05f
    fun far(boundRadius: Float): Float = distance(boundRadius) + boundRadius * 1.05f

    /** Column-major OpenGL orthographic projection. */
    fun projection(hx: Float, hy: Float, boundRadius: Float, aspect: Float, zoom: Float, out: FloatArray) {
        val top = halfHeight(hx, hy, aspect) / zoom
        val right = top * aspect
        val n = near(boundRadius)
        val f = far(boundRadius)
        java.util.Arrays.fill(out, 0f)
        out[0] = 1f / right
        out[5] = 1f / top
        out[10] = -2f / (f - n)
        out[14] = -(f + n) / (f - n)
        out[15] = 1f
    }
}

/** Initial camera for Unit cell mode, derived from the actual lattice geometry. */
object CellView {
    /** Extra yaw / pitch (radians) for cells that are not orthogonal, so their skew is visible; orthogonal cells get none. */
    const val SKEW_YAW = -0.35f
    const val SKEW_PITCH = 0.25f

    /**
     * Row-major rotation that looks along the cell normal (a x b) towards the origin of the view, with the a axis
     * pointing right and the b side up (for a cubic cell: a right, b up, c towards the viewer). Well defined for every
     * nondegenerate cell; for an a that is parallel to the normal this cannot happen because the cell is valid.
     */
    fun homeRotation(lattice: Lattice): FloatArray {
        val a = lattice.unitAxis(0)
        val n = lattice.abNormal()
        // Remove any component of a along the normal (zero by construction, kept for numerical safety).
        val dotAn = a[0] * n[0] + a[1] * n[1] + a[2] * n[2]
        val ex = doubleArrayOf(a[0] - dotAn * n[0], a[1] - dotAn * n[1], a[2] - dotAn * n[2])
        val len = sqrt(ex[0] * ex[0] + ex[1] * ex[1] + ex[2] * ex[2])
        for (i in 0..2) ex[i] /= len
        // ey = n x ex
        val ey = doubleArrayOf(n[1] * ex[2] - n[2] * ex[1], n[2] * ex[0] - n[0] * ex[2], n[0] * ex[1] - n[1] * ex[0])
        return floatArrayOf(
            ex[0].toFloat(), ex[1].toFloat(), ex[2].toFloat(),
            ey[0].toFloat(), ey[1].toFloat(), ey[2].toFloat(),
            n[0].toFloat(), n[1].toFloat(), n[2].toFloat(),
        )
    }

    fun homeTilt(lattice: Lattice): Pair<Float, Float> =
        if (lattice.isOrthogonal) 0f to 0f else SKEW_YAW to SKEW_PITCH
}
