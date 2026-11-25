package dev.mattervis.android

import kotlin.math.abs
import kotlin.math.floor

/** Render graph: one entry per displayed sphere ([site] is the index of the structure site it stands for) and per stick. */
class NodeGraph(
    val site: IntArray,
    val x: FloatArray,
    val y: FloatArray,
    val z: FloatArray,
    val edgeA: IntArray,
    val edgeB: IntArray,
) {
    val nodeCount: Int get() = site.size
    val edgeCount: Int get() = edgeA.size
}

/**
 * Unit cell display geometry. A port of MatterVis' desktop `render/boundary_replicas.py` (display_mode="unit_cell")
 * driven by the canonical covalent bond records (`vector_A`, `right_image_shift`) and the cell lattice. Display only:
 * the [Structure] (sites, bonds, counts) is never modified, and every displayed copy carries its site's own element,
 * occupancy and disorder group.
 *
 * The bond graph is split into connected components (covalent sticks only; disorder groups are NOT a boundary, so a
 * component may mix groups and the result does not depend on the selected group). Integer image potentials are
 * reconstructed from the signed shifts exactly like `loader/periodic_unwrap.py`: `left@q` is bonded to `right@(q+s)`.
 *
 *  - Finite component (consistent potentials, extent < [SPAN_LIMIT] cells on every axis): the whole molecule is placed so its
 *    anchor (lowest site index) lies in the home cell. Every member then asks for the translations that bring it into the
 *    home cell (`-image`) and, when within [FACE_TOLERANCE] fractional units of a face, to the opposite face (0.99 -> -0.01,
 *    0.01 -> 1.01). The union of those translations is applied to the *whole* molecule, so every copy is chemically complete
 *    and shows all of its real bonds. At most [MAX_COPIES_PER_COMPONENT] copies are made.
 *  - Periodic component (a cycle with a nonzero image shift, i.e. a chain / layer / framework such as ZIF-8; or extent
 *    >= [SPAN_LIMIT] cells; or over the copy / [MAX_NODES] budget): never unwrapped as a molecule. Its sites stay on their
 *    wrapped crystallographic positions, and every bond with a nonzero shift is drawn from both home ends to a single
 *    one-hop image endpoint (shared, deduplicated by site and cell offset). Growth is linear in sites + bonds.
 *  - Bonds whose `vector_A` is not a lattice-consistent displacement keep the legacy rule: drawn from the home left
 *    site along the vector to a shared endpoint.
 */
object BoundaryReplicas {
    /** Same as upstream `_PERIODIC_FACE_TOL`; fractional units. */
    const val FACE_TOLERANCE = 3e-2

    /** Same as upstream `_SOURCE_IMAGE_TOL`. */
    const val SOURCE_IMAGE_TOLERANCE = 1e-5

    /** Components at least this many cells wide on an axis are treated as periodic (upstream `periodic_unwrap` uses 0.9). */
    const val SPAN_LIMIT = 0.9

    /** Upper bound on copies (base placement + replicas) of one finite component. */
    const val MAX_COPIES_PER_COMPONENT = 27

    /** Budget of displayed spheres spent on finite-molecule copies; beyond it components fall back to the periodic rule. */
    const val MAX_NODES = 200_000

    private const val SHIFT_TOLERANCE = 1e-3
    private const val LOOSE_SNAP = 1e-3

    class Result(
        val graph: NodeGraph,
        /** Per site: the displayed node that sits at the site's home-cell position. */
        val homeNode: IntArray,
        val finiteComponents: Int,
        val periodicComponents: Int,
        /** Components that would have been finite but exceeded the copy / node budget. */
        val downgradedComponents: Int,
        /** Total finite copies drawn (each finite component contributes at least 1). */
        val copies: Int,
    )

    private class IntList(cap: Int = 16) {
        var a = IntArray(cap); var size = 0
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray(): IntArray = a.copyOf(size)
    }

    private class FloatList(cap: Int = 16) {
        var a = FloatArray(cap); var size = 0
        fun add(v: Float) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray(): FloatArray = a.copyOf(size)
    }

    fun build(structure: Structure, lat: Lattice, maxNodes: Int = MAX_NODES): Result {
        val sites = structure.sites
        val n = sites.size
        val frac = Array(n) { lat.homeFraction(sites[it]) }

        // ---- canonical covalent edges: (left, right, integer shift), deduplicated, plus loose ones ----------------------
        val edges = IntList()       // 5 ints per edge: l, r, sx, sy, sz
        val looseL = IntList(); val looseR = IntList()
        val looseV = ArrayList<DoubleArray>()
        val seen = HashSet<List<Int>>()
        for (bond in structure.bonds) {
            if (!bond.isStick) continue
            val l = bond.left; val r = bond.right
            if (l !in 0 until n || r !in 0 until n) continue
            val sl = sites[l]; val sr = sites[r]
            val v = bond.vector
            val vx = (v?.x ?: (sr.x - sl.x)).toDouble()
            val vy = (v?.y ?: (sr.y - sl.y)).toDouble()
            val vz = (v?.z ?: (sr.z - sl.z)).toDouble()
            val fv = lat.toFractional(vx, vy, vz)
            // Cell offset of the bond's end relative to the right site's home position.
            val expected = DoubleArray(3) { frac[l][it] + fv[it] - frac[r][it] }
            var shift: IntArray? = null
            if (expected.all { it.isFinite() && abs(it) < 1e6 }) {
                val explicit = bond.rightImageShift
                if (explicit != null && explicit.size == 3 && (0..2).all { abs(expected[it] - explicit[it]) <= SHIFT_TOLERANCE }) {
                    shift = intArrayOf(explicit[0], explicit[1], explicit[2])
                } else {
                    val d = IntArray(3) { Math.rint(expected[it]).toInt() }
                    if ((0..2).all { abs(expected[it] - d[it]) <= SHIFT_TOLERANCE }) shift = d
                }
            }
            if (shift == null) {
                if (l == r && vx * vx + vy * vy + vz * vz <= 1e-12) continue
                val key = listOf(-1, l, r, Math.round(vx * 1000.0).toInt(), Math.round(vy * 1000.0).toInt(), Math.round(vz * 1000.0).toInt())
                if (seen.add(key)) { looseL.add(l); looseR.add(r); looseV.add(doubleArrayOf(vx, vy, vz)) }
                continue
            }
            var a = l; var b = r; var s: IntArray = shift
            val flip = l > r || (l == r && firstNonZero(s) < 0)
            if (flip) { a = r; b = l; s = intArrayOf(-s[0], -s[1], -s[2]) }
            if (a == b && s[0] == 0 && s[1] == 0 && s[2] == 0) continue
            if (!seen.add(listOf(a, b, s[0], s[1], s[2]))) continue
            edges.add(a); edges.add(b); edges.add(s[0]); edges.add(s[1]); edges.add(s[2])
        }
        val edgeCount = edges.size / 5

        // ---- adjacency (half edges) and components with integer image potentials -----------------------------------
        val head = IntArray(n) { -1 }
        val nextHalf = IntArray(edgeCount * 2)
        val toHalf = IntArray(edgeCount * 2)
        val shHalf = IntArray(edgeCount * 6)
        for (e in 0 until edgeCount) {
            val l = edges.a[e * 5]; val r = edges.a[e * 5 + 1]
            val sx = edges.a[e * 5 + 2]; val sy = edges.a[e * 5 + 3]; val sz = edges.a[e * 5 + 4]
            val h0 = e * 2; val h1 = e * 2 + 1
            toHalf[h0] = r; shHalf[h0 * 3] = sx; shHalf[h0 * 3 + 1] = sy; shHalf[h0 * 3 + 2] = sz
            nextHalf[h0] = head[l]; head[l] = h0
            toHalf[h1] = l; shHalf[h1 * 3] = -sx; shHalf[h1 * 3 + 1] = -sy; shHalf[h1 * 3 + 2] = -sz
            nextHalf[h1] = head[r]; head[r] = h1
        }
        val comp = IntArray(n) { -1 }
        val pot = IntArray(n * 3)
        val order = IntArray(n)
        var ordN = 0
        val compStart = IntList()
        val compBad = ArrayList<Boolean>()
        for (a in 0 until n) {
            if (comp[a] >= 0) continue
            val c = compBad.size
            compStart.add(ordN)
            var bad = false
            comp[a] = c
            var qh = ordN
            order[ordN++] = a
            while (qh < ordN) {
                val cur = order[qh++]
                var h = head[cur]
                while (h >= 0) {
                    val nb = toHalf[h]
                    val px = pot[cur * 3] + shHalf[h * 3]
                    val py = pot[cur * 3 + 1] + shHalf[h * 3 + 1]
                    val pz = pot[cur * 3 + 2] + shHalf[h * 3 + 2]
                    if (comp[nb] < 0) {
                        comp[nb] = c
                        pot[nb * 3] = px; pot[nb * 3 + 1] = py; pot[nb * 3 + 2] = pz
                        order[ordN++] = nb
                    } else if (pot[nb * 3] != px || pot[nb * 3 + 1] != py || pot[nb * 3 + 2] != pz) {
                        bad = true // a cycle with a nonzero translation: a periodic network, not a finite molecule
                    }
                    h = nextHalf[h]
                }
            }
            compBad.add(bad)
        }
        compStart.add(n)
        val compCount = compBad.size

        // Edges grouped by component of their left site.
        val ceStart = IntArray(compCount + 1)
        for (e in 0 until edgeCount) ceStart[comp[edges.a[e * 5]] + 1]++
        for (c in 0 until compCount) ceStart[c + 1] += ceStart[c]
        val ceFill = ceStart.copyOf()
        val compEdges = IntArray(edgeCount)
        for (e in 0 until edgeCount) compEdges[ceFill[comp[edges.a[e * 5]]]++] = e

        // ---- emit nodes ------------------------------------------------------------------------------------------
        val nSite = IntList(); val nx = FloatList(); val ny = FloatList(); val nz = FloatList()
        val eA = IntList(); val eB = IntList()
        val homeNode = IntArray(n) { -1 }
        val anyNode = IntArray(n) { -1 }
        val local = IntArray(n)
        val ghosts = HashMap<List<Int>, Int>()

        fun addNode(site: Int, f0: Double, f1: Double, f2: Double): Int {
            val c = lat.toCartesian(f0, f1, f2)
            nSite.add(site); nx.add(c[0].toFloat()); ny.add(c[1].toFloat()); nz.add(c[2].toFloat())
            return nSite.size - 1
        }

        fun ghostAt(site: Int, ox: Int, oy: Int, oz: Int): Int =
            ghosts.getOrPut(listOf(site, ox, oy, oz)) {
                val f = frac[site]
                addNode(site, f[0] + ox, f[1] + oy, f[2] + oz)
            }

        var finite = 0; var periodic = 0; var downgraded = 0; var copiesTotal = 0
        val cf = DoubleArray(3)
        for (c in 0 until compCount) {
            val start = compStart.a[c]; val end = compStart.a[c + 1]
            val m = end - start
            for (j in 0 until m) local[order[start + j]] = j
            var isPeriodic = compBad[c]
            var translations: IntArray? = null
            val anchorIdx = IntArray(3)
            if (!isPeriodic) {
                val anchor = order[start]
                for (a in 0..2) anchorIdx[a] = floor(frac[anchor][a] + SOURCE_IMAGE_TOLERANCE).toInt()
                val minF = DoubleArray(3) { Double.MAX_VALUE }; val maxF = DoubleArray(3) { -Double.MAX_VALUE }
                val set = HashSet<Int>()
                var ok = true
                for (j in 0 until m) {
                    val i = order[start + j]
                    for (a in 0..2) {
                        cf[a] = frac[i][a] + pot[i * 3 + a] - anchorIdx[a]
                        minF[a] = minOf(minF[a], cf[a]); maxF[a] = maxOf(maxF[a], cf[a])
                    }
                    if (ok) ok = collectTranslations(cf, set)
                }
                if ((0..2).any { maxF[it] - minF[it] >= SPAN_LIMIT }) {
                    isPeriodic = true
                } else if (!ok) {
                    isPeriodic = true; downgraded++
                } else {
                    set.remove(encode(0, 0, 0))
                    val copies = 1 + set.size
                    if (copies > MAX_COPIES_PER_COMPONENT || nSite.size.toLong() + m.toLong() * copies > maxNodes) {
                        isPeriodic = true; downgraded++
                    } else {
                        translations = IntArray(set.size).also { arr -> set.sorted().forEachIndexed { k, v -> arr[k] = v } }
                    }
                }
            }
            if (!isPeriodic) {
                finite++
                val all = IntArray(1 + translations!!.size)
                all[0] = encode(0, 0, 0)
                for (k in translations.indices) all[k + 1] = translations[k]
                copiesTotal += all.size
                val base = nSite.size
                for (k in all.indices) {
                    val t = decode(all[k])
                    for (j in 0 until m) {
                        val i = order[start + j]
                        val idx = addNode(
                            i,
                            frac[i][0] + pot[i * 3] - anchorIdx[0] + t[0],
                            frac[i][1] + pot[i * 3 + 1] - anchorIdx[1] + t[1],
                            frac[i][2] + pot[i * 3 + 2] - anchorIdx[2] + t[2],
                        )
                        if (anyNode[i] < 0) anyNode[i] = idx
                        if (homeNode[i] < 0 && t[0] == anchorIdx[0] - pot[i * 3] && t[1] == anchorIdx[1] - pot[i * 3 + 1] &&
                            t[2] == anchorIdx[2] - pot[i * 3 + 2]) homeNode[i] = idx
                    }
                }
                for (q in ceStart[c] until ceStart[c + 1]) {
                    val e = compEdges[q]
                    val l = local[edges.a[e * 5]]; val r = local[edges.a[e * 5 + 1]]
                    for (k in all.indices) { eA.add(base + k * m + l); eB.add(base + k * m + r) }
                }
            } else {
                periodic++
                for (j in 0 until m) {
                    val i = order[start + j]
                    val idx = addNode(i, frac[i][0], frac[i][1], frac[i][2])
                    homeNode[i] = idx; anyNode[i] = idx
                }
                for (q in ceStart[c] until ceStart[c + 1]) {
                    val e = compEdges[q]
                    val l = edges.a[e * 5]; val r = edges.a[e * 5 + 1]
                    val sx = edges.a[e * 5 + 2]; val sy = edges.a[e * 5 + 3]; val sz = edges.a[e * 5 + 4]
                    if (sx == 0 && sy == 0 && sz == 0) {
                        eA.add(homeNode[l]); eB.add(homeNode[r])
                    } else {
                        // The bond seen from either end: l -> r@s and r -> l@(-s). Same record, never an invented bond.
                        eA.add(homeNode[l]); eB.add(ghostAt(r, sx, sy, sz))
                        eA.add(homeNode[r]); eB.add(ghostAt(l, -sx, -sy, -sz))
                    }
                }
            }
        }
        for (i in 0 until n) if (homeNode[i] < 0) homeNode[i] = anyNode[i]

        // ---- bonds whose vector is not a lattice-consistent displacement: legacy one-hop endpoint --------------------
        val looseGhosts = HashMap<List<Int>, Int>()
        for (k in 0 until looseL.size) {
            val l = looseL.a[k]; val r = looseR.a[k]; val v = looseV[k]
            val a = homeNode[l]
            val ex = nx.a[a].toDouble() + v[0]; val ey = ny.a[a].toDouble() + v[1]; val ez = nz.a[a].toDouble() + v[2]
            val rn = homeNode[r]
            val dx = ex - nx.a[rn]; val dy = ey - ny.a[rn]; val dz = ez - nz.a[rn]
            val end = if (dx * dx + dy * dy + dz * dz <= LOOSE_SNAP * LOOSE_SNAP) {
                rn
            } else {
                val key = listOf(r, Math.round(ex * 1000.0).toInt(), Math.round(ey * 1000.0).toInt(), Math.round(ez * 1000.0).toInt())
                looseGhosts.getOrPut(key) {
                    nSite.add(r); nx.add(ex.toFloat()); ny.add(ey.toFloat()); nz.add(ez.toFloat()); nSite.size - 1
                }
            }
            if (end == a) continue
            eA.add(a); eB.add(end)
        }

        val graph = NodeGraph(nSite.toArray(), nx.toArray(), ny.toArray(), nz.toArray(), eA.toArray(), eB.toArray())
        return Result(graph, homeNode, finite, periodic, downgraded, copiesTotal)
    }

    private fun firstNonZero(s: IntArray): Int = s.firstOrNull { it != 0 } ?: 0

    private const val OFFSET = 16

    private fun encode(dx: Int, dy: Int, dz: Int): Int = ((dx + OFFSET) shl 10) or ((dy + OFFSET) shl 5) or (dz + OFFSET)

    private fun decode(code: Int): IntArray =
        intArrayOf((code shr 10) - OFFSET, ((code shr 5) and 31) - OFFSET, (code and 31) - OFFSET)

    /**
     * Upstream `_periodic_translations_for_atom`: the translations that move the atom at continuous fraction [cf] to the
     * home cell and to the adjacent image across any face it is within [FACE_TOLERANCE] of. False when a translation
     * would be out of the supported range.
     */
    private fun collectTranslations(cf: DoubleArray, out: HashSet<Int>): Boolean {
        val img = IntArray(3)
        val per = arrayOfNulls<IntArray>(3)
        for (a in 0..2) {
            img[a] = floor(cf[a] + SOURCE_IMAGE_TOLERANCE).toInt()
            val w = cf[a] - img[a]
            val onZero = w >= -SOURCE_IMAGE_TOLERANCE && w <= FACE_TOLERANCE + SOURCE_IMAGE_TOLERANCE
            val onOne = w >= 1.0 - FACE_TOLERANCE - SOURCE_IMAGE_TOLERANCE && w <= 1.0 + SOURCE_IMAGE_TOLERANCE
            per[a] = if (onZero) intArrayOf(0, 1) else if (onOne) intArrayOf(0, -1) else intArrayOf(0)
        }
        for (sa in per[0]!!) for (sb in per[1]!!) for (sc in per[2]!!) {
            val dx = sa - img[0]; val dy = sb - img[1]; val dz = sc - img[2]
            if (abs(dx) >= OFFSET || abs(dy) >= OFFSET || abs(dz) >= OFFSET) return false
            out.add(encode(dx, dy, dz))
        }
        return true
    }
}
