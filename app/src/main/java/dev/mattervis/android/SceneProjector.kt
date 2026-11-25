package dev.mattervis.android

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure projection / depth-sort / fit-to-bounds logic for [AtomView].
 * Rotation is applied locally to the already-computed coordinates; nothing here touches chemistry.
 * [project] is allocation-free so dragging stays smooth on large structures.
 */
class SceneProjector {
    companion object {
        /** Fraction of Angstrom covalent radius that is drawn as the ball radius. */
        const val BALL_SCALE = 0.5f
        const val FILL_FRACTION = 0.92f
        const val CAMERA_DISTANCE_IN_RADII = 4f
        const val MIN_SCREEN_RADIUS = 3f
        const val FAR_SHADE = 0.55f
    }

    var atomCount = 0; private set
    private var bondCount = 0

    private var cx = FloatArray(0)
    private var cy = FloatArray(0)
    private var cz = FloatArray(0)
    private var ballRadius = FloatArray(0)
    private var baseColor = IntArray(0)
    private var alpha = IntArray(0)
    private var groups: Array<String> = emptyArray()
    private var assemblies: Array<String> = emptyArray()
    private var bondA = IntArray(0)
    private var bondB = IntArray(0)

    /** Radius (Angstrom) of the sphere around the centre containing every drawn ball. */
    var boundRadius = 1f; private set

    // outputs of project()
    private var sx = FloatArray(0)
    private var sy = FloatArray(0)
    private var depth = FloatArray(0)
    private var sr = FloatArray(0)
    private var shown = BooleanArray(0)
    private var order = LongArray(0)
    var drawCount = 0; private set

    fun setStructure(structure: Structure) {
        val n = structure.sites.size
        atomCount = n
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (s in structure.sites) {
            minX = min(minX, s.x); maxX = max(maxX, s.x)
            minY = min(minY, s.y); maxY = max(maxY, s.y)
            minZ = min(minZ, s.z); maxZ = max(maxZ, s.z)
        }
        val ox = (minX + maxX) / 2f
        val oy = (minY + maxY) / 2f
        val oz = (minZ + maxZ) / 2f
        cx = FloatArray(n); cy = FloatArray(n); cz = FloatArray(n)
        ballRadius = FloatArray(n); baseColor = IntArray(n); alpha = IntArray(n)
        groups = Array(n) { structure.sites[it].group }
        assemblies = Array(n) { structure.sites[it].assembly }
        var r = 0f
        for (i in 0 until n) {
            val s = structure.sites[i]
            cx[i] = s.x - ox; cy[i] = s.y - oy; cz[i] = s.z - oz
            val style = ElementStyle.styleFor(s.symbol)
            ballRadius[i] = style.covalentRadius * BALL_SCALE
            baseColor[i] = style.color
            alpha[i] = SnapshotRules.calculateAlpha(s.occupancy)
            r = max(r, sqrt(cx[i] * cx[i] + cy[i] * cy[i] + cz[i] * cz[i]) + ballRadius[i])
        }
        boundRadius = if (r > 0f) r else 1f
        val sticks = structure.bonds.filter { it.isStick }
        bondCount = sticks.size
        bondA = IntArray(bondCount) { sticks[it].left }
        bondB = IntArray(bondCount) { sticks[it].right }
        sx = FloatArray(n); sy = FloatArray(n); depth = FloatArray(n); sr = FloatArray(n)
        shown = BooleanArray(n)
        order = LongArray(n + bondCount)
        drawCount = 0
    }

    /** Computes screen positions and the back-to-front draw order for the current view. */
    fun project(rotX: Float, rotY: Float, width: Float, height: Float, selectedGroup: String?) =
        project(rotX, rotY, width, height, GroupSelection.unscoped(selectedGroup))

    fun project(rotX: Float, rotY: Float, width: Float, height: Float, selection: GroupSelection) {
        val cosY = cos(rotY); val sinY = sin(rotY)
        val cosX = cos(rotX); val sinX = sin(rotX)
        val camera = boundRadius * CAMERA_DISTANCE_IN_RADII
        // Largest possible perspective magnification occurs for a point at z = +boundRadius.
        val maxMag = camera / (camera - boundRadius)
        val fit = min(width, height) / 2f * FILL_FRACTION / (boundRadius * maxMag)
        val midX = width / 2f
        val midY = height / 2f
        var count = 0
        for (i in 0 until atomCount) {
            val x1 = cx[i] * cosY + cz[i] * sinY
            val z1 = -cx[i] * sinY + cz[i] * cosY
            val y2 = cy[i] * cosX - z1 * sinX
            val z2 = cy[i] * sinX + z1 * cosX
            val mag = camera / (camera - z2)
            sx[i] = midX + x1 * fit * mag
            sy[i] = midY + y2 * fit * mag
            depth[i] = z2
            sr[i] = max(MIN_SCREEN_RADIUS, ballRadius[i] * fit * mag)
            val vis = selection.isVisible(assemblies[i], groups[i])
            shown[i] = vis
            if (vis) order[count++] = key(z2, i)
        }
        for (b in 0 until bondCount) {
            val a = bondA[b]; val c = bondB[b]
            if (shown[a] && shown[c]) {
                // Sit just behind the farther end so the bond emerges from under both balls.
                order[count++] = key(min(depth[a], depth[c]) - 1e-4f, atomCount + b)
            }
        }
        java.util.Arrays.sort(order, 0, count)
        drawCount = count
    }

    private fun key(depth: Float, index: Int): Long {
        val bits = java.lang.Float.floatToIntBits(depth)
        val sortable = bits xor ((bits shr 31) and 0x7fffffff)
        return (sortable.toLong() shl 32) or (index.toLong() and 0xffffffffL)
    }

    // ---- draw list accessors: k in [0, drawCount), back to front ----
    fun itemIndex(k: Int): Int = (order[k] and 0xffffffffL).toInt()
    fun isBond(item: Int): Boolean = item >= atomCount

    fun screenX(atom: Int) = sx[atom]
    fun screenY(atom: Int) = sy[atom]
    fun screenRadius(atom: Int) = sr[atom]
    fun atomAlpha(atom: Int) = alpha[atom]
    fun atomDepth(atom: Int) = depth[atom]

    /** Base element colour darkened with distance (0 = far, 1 = near) to give a depth cue. */
    fun atomColor(atom: Int): Int {
        val t = ((depth[atom] / boundRadius) + 1f) / 2f
        val shade = FAR_SHADE + (1f - FAR_SHADE) * t.coerceIn(0f, 1f)
        val c = baseColor[atom]
        val r = (((c shr 16) and 0xff) * shade).toInt()
        val g = (((c shr 8) and 0xff) * shade).toInt()
        val b = ((c and 0xff) * shade).toInt()
        return (0xff shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun bondFrom(item: Int) = bondA[item - atomCount]
    fun bondTo(item: Int) = bondB[item - atomCount]
    fun bondAlpha(item: Int): Int = min(alpha[bondFrom(item)], alpha[bondTo(item)])

    /** Bounding box of all currently drawn balls on screen: left, top, right, bottom. Used for fit checks. */
    fun screenBounds(out: FloatArray, selectedGroup: String?): Boolean =
        screenBounds(out, GroupSelection.unscoped(selectedGroup))

    fun screenBounds(out: FloatArray, selection: GroupSelection): Boolean {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var any = false
        for (i in 0 until atomCount) {
            if (!selection.isVisible(assemblies[i], groups[i])) continue
            any = true
            l = min(l, sx[i] - sr[i]); r = max(r, sx[i] + sr[i])
            t = min(t, sy[i] - sr[i]); b = max(b, sy[i] + sr[i])
        }
        out[0] = l; out[1] = t; out[2] = r; out[3] = b
        return any
    }
}
