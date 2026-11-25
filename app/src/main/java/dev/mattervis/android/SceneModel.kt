package dev.mattervis.android

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Immutable render-ready copy of a [Structure]: centred coordinates, MatterVis display radii and colours,
 * and occupancy-derived alpha.
 *
 * As loaded: one sphere per site and one stick per reported bond (plus a shared image endpoint where a periodic bond
 * leaves its right site). Unit cell: the structure is laid out by [BoundaryReplicas] (complete finite molecules at the
 * translations that put their atoms in or near the home cell, wrapped sites plus one-hop image endpoints for periodic
 * networks). Either way this is display geometry only: spheres are copies of real sites (same element, occupancy and
 * disorder group) and the [Structure] itself, including its atom and bond counts, is never modified.
 */
class SceneModel(structure: Structure, requestedMode: DisplayMode = DisplayMode.AS_LOADED) {
    /** The mode actually shown: Unit cell silently falls back to As loaded when the cell is missing or invalid. */
    val mode: DisplayMode = DisplayMode.effective(structure, requestedMode)

    private val lattice: Lattice? = if (mode == DisplayMode.UNIT_CELL) structure.lattice else null

    /** Number of sites in the structure (not the number of displayed spheres, see [atomCount]). */
    val siteCount: Int = structure.sites.size

    /** Unit cell layout details (components, copies, home nodes); null in As loaded mode. */
    val boundary: BoundaryReplicas.Result? = lattice?.let { BoundaryReplicas.build(structure, it) }

    private val graph: NodeGraph = boundary?.graph ?: asLoadedGraph(structure)

    /** Index of the structure site each displayed sphere stands for. */
    val nodeSite: IntArray = graph.site

    /** Number of displayed spheres: sites, boundary copies and periodic-image endpoints. */
    val atomCount: Int = graph.nodeCount

    /** Number of displayed sticks. */
    val bondCount: Int = graph.edgeCount

    val x = FloatArray(atomCount)
    val y = FloatArray(atomCount)
    val z = FloatArray(atomCount)
    val radius = FloatArray(atomCount)

    /** Opaque 0xRRGGBB. */
    val color = IntArray(atomCount)

    /** Occupancy as 0..1 (the site alpha, quantised exactly like [SnapshotRules.calculateAlpha]). */
    val alpha = FloatArray(atomCount)
    val groups: Array<String> = Array(atomCount) { structure.sites[nodeSite[it]].group }

    /** Disorder assembly of the site each displayed sphere stands for (copies and images inherit it). */
    val assemblies: Array<String> = Array(atomCount) { structure.sites[nodeSite[it]].assembly }
    val bondA: IntArray = graph.edgeA
    val bondB: IntArray = graph.edgeB
    val bondRadius: Float = ElementStyle.BOND_RADIUS

    /** Radius (Angstrom) of the sphere around the centre that contains every ball, whatever is visible. */
    val boundRadius: Float

    /** Lattice vectors (a, b, c) as unit directions in structure coordinates, or null without a valid cell. */
    val cellAxes: Array<FloatArray>? = structure.lattice?.let { lat -> Array(3) { lat.unitAxis(it) } }

    /** The 8 cell corners in scene coordinates (x, y, z each), only in Unit cell mode. */
    val cellCorners: FloatArray?

    /** Number of cell edges to draw: 12 in Unit cell mode, 0 in As loaded mode. */
    val cellEdgeCount: Int

    private val cellEdgePairs: List<IntArray> = Lattice.EDGES

    init {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        fun extend(x: Float, y: Float, z: Float) {
            minX = minOf(minX, x); maxX = maxOf(maxX, x)
            minY = minOf(minY, y); maxY = maxOf(maxY, y)
            minZ = minOf(minZ, z); maxZ = maxOf(maxZ, z)
        }
        for (i in 0 until atomCount) extend(graph.x[i], graph.y[i], graph.z[i])
        val corners = lattice?.let { lat ->
            FloatArray(24).also { out ->
                for (k in 0 until 8) {
                    val c = lat.corner(k)
                    out[k * 3] = c[0].toFloat(); out[k * 3 + 1] = c[1].toFloat(); out[k * 3 + 2] = c[2].toFloat()
                    extend(out[k * 3], out[k * 3 + 1], out[k * 3 + 2])
                }
            }
        }
        val ox = (minX + maxX) / 2f
        val oy = (minY + maxY) / 2f
        val oz = (minZ + maxZ) / 2f
        var bound = 0f
        for (i in 0 until atomCount) {
            val s = structure.sites[nodeSite[i]]
            val style = ElementStyle.styleFor(s.symbol)
            x[i] = graph.x[i] - ox; y[i] = graph.y[i] - oy; z[i] = graph.z[i] - oz
            radius[i] = style.displayRadius
            color[i] = style.color and 0xFFFFFF
            alpha[i] = SnapshotRules.calculateAlpha(s.occupancy) / 255f
            bound = max(bound, sqrt(x[i] * x[i] + y[i] * y[i] + z[i] * z[i]) + radius[i])
        }
        if (corners != null) {
            for (k in 0 until 8) {
                corners[k * 3] -= ox; corners[k * 3 + 1] -= oy; corners[k * 3 + 2] -= oz
                val cx = corners[k * 3]; val cy = corners[k * 3 + 1]; val cz = corners[k * 3 + 2]
                bound = max(bound, sqrt(cx * cx + cy * cy + cz * cz) + CELL_EDGE_RADIUS)
            }
        }
        cellCorners = corners
        cellEdgeCount = if (corners != null) cellEdgePairs.size else 0
        boundRadius = if (bound > 0f) bound else 1f
    }

    /**
     * Cell edges as cylinder instances ([FrameBatcher.CYLINDER_FLOATS] floats each) in a subtle neutral grey,
     * opaque, so they take part in depth testing like the sticks. Empty in As loaded mode.
     */
    fun cellEdgeInstances(): FloatArray {
        val c = cellCorners ?: return FloatArray(0)
        val out = FloatArray(cellEdgeCount * FrameBatcher.CYLINDER_FLOATS)
        val r = ((CELL_EDGE_COLOR shr 16) and 0xff) / 255f
        val g = ((CELL_EDGE_COLOR shr 8) and 0xff) / 255f
        val b = (CELL_EDGE_COLOR and 0xff) / 255f
        for ((e, pair) in cellEdgePairs.withIndex()) {
            val o = e * FrameBatcher.CYLINDER_FLOATS
            val s = pair[0] * 3; val t = pair[1] * 3
            out[o] = c[s]; out[o + 1] = c[s + 1]; out[o + 2] = c[s + 2]; out[o + 3] = CELL_EDGE_RADIUS
            out[o + 4] = c[t]; out[o + 5] = c[t + 1]; out[o + 6] = c[t + 2]
            for (k in intArrayOf(7, 11)) { out[o + k] = r; out[o + k + 1] = g; out[o + k + 2] = b; out[o + k + 3] = 1f }
        }
        return out
    }

    /**
     * Half extents (x, y) of everything that must be visible, projected with the row-major [rotation], symmetric
     * about the view centre: every ball (with its radius), every periodic image endpoint and every cell corner.
     */
    fun fitExtents(rotation: FloatArray, out: FloatArray) {
        var hx = 0f; var hy = 0f
        for (i in 0 until atomCount) {
            val vx = rotation[0] * x[i] + rotation[1] * y[i] + rotation[2] * z[i]
            val vy = rotation[3] * x[i] + rotation[4] * y[i] + rotation[5] * z[i]
            hx = max(hx, abs(vx) + radius[i]); hy = max(hy, abs(vy) + radius[i])
        }
        val c = cellCorners
        if (c != null) for (k in 0 until 8) {
            val cx = c[k * 3]; val cy = c[k * 3 + 1]; val cz = c[k * 3 + 2]
            hx = max(hx, abs(rotation[0] * cx + rotation[1] * cy + rotation[2] * cz) + CELL_EDGE_RADIUS)
            hy = max(hy, abs(rotation[3] * cx + rotation[4] * cy + rotation[5] * cz) + CELL_EDGE_RADIUS)
        }
        out[0] = max(hx, MIN_EXTENT); out[1] = max(hy, MIN_EXTENT)
    }

    /** Initial view orientation (row-major) and extra tilt for [mode]; null means the default orbit start. */
    fun homeRotation(): FloatArray? = lattice?.let { CellView.homeRotation(it) }

    /** Extra (yaw, pitch) applied after [homeRotation]: none for orthogonal cells, a fixed small tilt otherwise. */
    fun homeTilt(): Pair<Float, Float> = lattice?.let { CellView.homeTilt(it) } ?: (0f to 0f)

    companion object {
        /** Cell edge stroke radius (Angstrom) and colour: thin and neutral so it never competes with atoms. */
        const val CELL_EDGE_RADIUS = 0.03f
        const val CELL_EDGE_COLOR = 0x9AA5B5
        private const val MIN_EXTENT = 0.5f

        /**
         * As loaded layout, unchanged: sites exactly as reported, one stick per reported covalent bond drawn along its
         * canonical `vector_A` from the left site, with a shared image endpoint where it does not land on the right site.
         */
        private fun asLoadedGraph(structure: Structure): NodeGraph {
            val n = structure.sites.size
            val site = ArrayList<Int>(n)
            val xs = ArrayList<Float>(n); val ys = ArrayList<Float>(n); val zs = ArrayList<Float>(n)
            for (i in 0 until n) {
                val s = structure.sites[i]
                site.add(i); xs.add(s.x); ys.add(s.y); zs.add(s.z)
            }
            val seen = HashMap<List<Long>, Int>()
            val a = ArrayList<Int>(); val b = ArrayList<Int>()
            for (bond in structure.bonds) {
                if (!bond.isStick) continue // coordination records never become sticks
                val l = structure.sites[bond.left]
                val r = structure.sites[bond.right]
                val v = bond.vector
                val vx = v?.x ?: (r.x - l.x)
                val vy = v?.y ?: (r.y - l.y)
                val vz = v?.z ?: (r.z - l.z)
                val ex = l.x + vx; val ey = l.y + vy; val ez = l.z + vz
                val dx = ex - r.x; val dy = ey - r.y; val dz = ez - r.z
                val end = if (dx * dx + dy * dy + dz * dz <= 1e-6f) {
                    bond.right
                } else {
                    val key = listOf(bond.right.toLong(), Math.round(ex * 1000f).toLong(), Math.round(ey * 1000f).toLong(), Math.round(ez * 1000f).toLong())
                    seen.getOrPut(key) { site.add(bond.right); xs.add(ex); ys.add(ey); zs.add(ez); site.size - 1 }
                }
                if (end == bond.left) continue
                a.add(bond.left); b.add(end)
            }
            return NodeGraph(site.toIntArray(), xs.toFloatArray(), ys.toFloatArray(), zs.toFloatArray(), a.toIntArray(), b.toIntArray())
        }
    }
}

/**
 * Sorts a [SceneModel] for the GPU. Opaque instances (occupancy 1) never need ordering because the depth
 * buffer resolves them exactly. Translucent instances (partial occupancy) are drawn after the opaque ones,
 * with depth testing but without depth writes, back to front by their centre depth.
 *
 * Instance layouts (floats):
 *  - sphere: centre xyz, radius, rgba (8)
 *  - cylinder: start xyz, radius, end xyz, start rgba, end rgba (15); the start half uses the start atom's
 *    colour and alpha, the end half the end atom's, split at the middle.
 */
class FrameBatcher {
    companion object {
        const val SPHERE_FLOATS = 8
        const val CYLINDER_FLOATS = 15
    }

    var opaqueSpheres = FloatArray(0); private set
    var opaqueSphereCount = 0; private set
    var opaqueCylinders = FloatArray(0); private set
    var opaqueCylinderCount = 0; private set
    var translucentSpheres = FloatArray(0); private set
    var translucentSphereCount = 0; private set
    var translucentCylinders = FloatArray(0); private set
    var translucentCylinderCount = 0; private set

    private var tSphereIdx = IntArray(0)
    private var tCylinderIdx = IntArray(0)
    private var keys = LongArray(0)

    /** Legacy single-family form: [selectedGroup] applies to the unscoped family only; null shows all. */
    fun rebuild(scene: SceneModel, selectedGroup: String?) = rebuild(scene, GroupSelection.unscoped(selectedGroup))

    /**
     * Atoms hidden by their own assembly's group choice, or with alpha zero, are skipped; bonds need both ends
     * visible. Ordered sites are always kept.
     */
    fun rebuild(scene: SceneModel, selection: GroupSelection) {
        val shown = BooleanArray(scene.atomCount) { selection.isVisible(scene.assemblies[it], scene.groups[it]) }

        var os = 0; var ts = 0
        for (i in 0 until scene.atomCount) {
            if (!shown[i] || scene.alpha[i] <= 0f) continue
            if (scene.alpha[i] >= 1f) os++ else ts++
        }
        var oc = 0; var tc = 0
        for (b in 0 until scene.bondCount) {
            if (!shown[scene.bondA[b]] || !shown[scene.bondB[b]]) continue
            val a = scene.alpha[scene.bondA[b]]; val c = scene.alpha[scene.bondB[b]]
            if (a <= 0f && c <= 0f) continue
            if (a >= 1f && c >= 1f) oc++ else tc++
        }
        opaqueSpheres = FloatArray(os * SPHERE_FLOATS); opaqueSphereCount = os
        opaqueCylinders = FloatArray(oc * CYLINDER_FLOATS); opaqueCylinderCount = oc
        tSphereIdx = IntArray(ts); tCylinderIdx = IntArray(tc)
        translucentSpheres = FloatArray(ts * SPHERE_FLOATS); translucentSphereCount = ts
        translucentCylinders = FloatArray(tc * CYLINDER_FLOATS); translucentCylinderCount = tc
        keys = LongArray(max(ts, tc))

        var io = 0; var it = 0
        for (i in 0 until scene.atomCount) {
            if (!shown[i] || scene.alpha[i] <= 0f) continue
            if (scene.alpha[i] >= 1f) writeSphere(opaqueSpheres, io++ * SPHERE_FLOATS, scene, i) else tSphereIdx[it++] = i
        }
        io = 0; it = 0
        for (b in 0 until scene.bondCount) {
            if (!shown[scene.bondA[b]] || !shown[scene.bondB[b]]) continue
            val a = scene.alpha[scene.bondA[b]]; val c = scene.alpha[scene.bondB[b]]
            if (a <= 0f && c <= 0f) continue
            if (a >= 1f && c >= 1f) writeCylinder(opaqueCylinders, io++ * CYLINDER_FLOATS, scene, b) else tCylinderIdx[it++] = b
        }
        // Until sorted for a view, translucent data is written in scene order.
        sortTranslucent(scene, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
    }

    /** Re-sorts translucent instances far to near for the row-major rotation [rotation]. */
    fun sortTranslucent(scene: SceneModel, rotation: FloatArray) {
        val r6 = rotation[6]; val r7 = rotation[7]; val r8 = rotation[8]
        val ns = translucentSphereCount
        for (k in 0 until ns) {
            val i = tSphereIdx[k]
            keys[k] = key(r6 * scene.x[i] + r7 * scene.y[i] + r8 * scene.z[i], k)
        }
        java.util.Arrays.sort(keys, 0, ns)
        for (k in 0 until ns) writeSphere(translucentSpheres, k * SPHERE_FLOATS, scene, tSphereIdx[(keys[k] and 0xffffffffL).toInt()])

        val nc = translucentCylinderCount
        for (k in 0 until nc) {
            val b = tCylinderIdx[k]
            val a = scene.bondA[b]; val c = scene.bondB[b]
            val mx = (scene.x[a] + scene.x[c]) / 2f
            val my = (scene.y[a] + scene.y[c]) / 2f
            val mz = (scene.z[a] + scene.z[c]) / 2f
            keys[k] = key(r6 * mx + r7 * my + r8 * mz, k)
        }
        java.util.Arrays.sort(keys, 0, nc)
        for (k in 0 until nc) writeCylinder(translucentCylinders, k * CYLINDER_FLOATS, scene, tCylinderIdx[(keys[k] and 0xffffffffL).toInt()])
    }

    /** Ascending sort key by view depth (z towards the viewer): far first. */
    private fun key(depth: Float, index: Int): Long {
        val bits = java.lang.Float.floatToIntBits(depth)
        val sortable = bits xor ((bits shr 31) and 0x7fffffff)
        return (sortable.toLong() shl 32) or (index.toLong() and 0xffffffffL)
    }

    private fun writeSphere(dst: FloatArray, o: Int, s: SceneModel, i: Int) {
        dst[o] = s.x[i]; dst[o + 1] = s.y[i]; dst[o + 2] = s.z[i]; dst[o + 3] = s.radius[i]
        writeColor(dst, o + 4, s.color[i], s.alpha[i])
    }

    private fun writeCylinder(dst: FloatArray, o: Int, s: SceneModel, b: Int) {
        val a = s.bondA[b]; val c = s.bondB[b]
        dst[o] = s.x[a]; dst[o + 1] = s.y[a]; dst[o + 2] = s.z[a]; dst[o + 3] = s.bondRadius
        dst[o + 4] = s.x[c]; dst[o + 5] = s.y[c]; dst[o + 6] = s.z[c]
        writeColor(dst, o + 7, s.color[a], s.alpha[a])
        writeColor(dst, o + 11, s.color[c], s.alpha[c])
    }

    private fun writeColor(dst: FloatArray, o: Int, rgb: Int, alpha: Float) {
        dst[o] = ((rgb shr 16) and 0xff) / 255f
        dst[o + 1] = ((rgb shr 8) and 0xff) / 255f
        dst[o + 2] = (rgb and 0xff) / 255f
        dst[o + 3] = alpha
    }
}

/** Unit sphere and cylinder triangle meshes shared by every instance. */
object MeshFactory {
    class Mesh(val vertices: FloatArray, val indices: ShortArray)

    /** Fewer facets for very large structures keeps drag smooth; always at least 8 x 12. */
    fun sphereDetail(visibleAtoms: Int): Pair<Int, Int> = when {
        visibleAtoms <= 600 -> 24 to 36
        visibleAtoms <= 4000 -> 14 to 20
        else -> 8 to 12
    }

    fun cylinderSegments(visibleBonds: Int): Int = when {
        visibleBonds <= 800 -> 24
        visibleBonds <= 6000 -> 14
        else -> 8
    }

    /** Vertices are xyz on the unit sphere (also the outward normal); triangles are counter-clockwise from outside. */
    fun sphere(rings: Int, sectors: Int): Mesh {
        val v = FloatArray((rings + 1) * (sectors + 1) * 3)
        var o = 0
        for (i in 0..rings) {
            val theta = Math.PI * i / rings
            for (j in 0..sectors) {
                val phi = 2.0 * Math.PI * j / sectors
                v[o++] = (Math.sin(theta) * Math.cos(phi)).toFloat()
                v[o++] = Math.cos(theta).toFloat()
                v[o++] = (Math.sin(theta) * Math.sin(phi)).toFloat()
            }
        }
        val idx = ShortArray(rings * sectors * 6)
        var k = 0
        for (i in 0 until rings) for (j in 0 until sectors) {
            val a = i * (sectors + 1) + j
            val b = a + sectors + 1
            idx[k++] = a.toShort(); idx[k++] = (a + 1).toShort(); idx[k++] = b.toShort()
            idx[k++] = (a + 1).toShort(); idx[k++] = (b + 1).toShort(); idx[k++] = b.toShort()
        }
        return Mesh(v, idx)
    }

    /** Vertices are (cos, sin, t) with t = 0 at the start and 1 at the end; open tube, counter-clockwise from outside. */
    fun cylinder(segments: Int): Mesh {
        val v = FloatArray((segments + 1) * 2 * 3)
        var o = 0
        for (k in 0..segments) {
            val a = 2.0 * Math.PI * k / segments
            val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
            v[o++] = c; v[o++] = s; v[o++] = 0f
            v[o++] = c; v[o++] = s; v[o++] = 1f
        }
        val idx = ShortArray(segments * 6)
        var n = 0
        for (k in 0 until segments) {
            val v0 = 2 * k; val v1 = v0 + 1; val v2 = v0 + 2; val v3 = v0 + 3
            idx[n++] = v0.toShort(); idx[n++] = v2.toShort(); idx[n++] = v1.toShort()
            idx[n++] = v1.toShort(); idx[n++] = v2.toShort(); idx[n++] = v3.toShort()
        }
        return Mesh(v, idx)
    }
}
