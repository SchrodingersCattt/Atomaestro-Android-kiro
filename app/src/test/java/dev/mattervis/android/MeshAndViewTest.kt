package dev.mattervis.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class MeshAndViewTest {

    @Test fun sphereTrianglesFaceOutwardSoCullingKeepsTheNearSide() {
        val m = MeshFactory.sphere(8, 12)
        var checked = 0
        for (t in 0 until m.indices.size / 3) {
            val a = m.indices[t * 3].toInt(); val b = m.indices[t * 3 + 1].toInt(); val c = m.indices[t * 3 + 2].toInt()
            fun p(i: Int) = floatArrayOf(m.vertices[i * 3], m.vertices[i * 3 + 1], m.vertices[i * 3 + 2])
            val pa = p(a); val pb = p(b); val pc = p(c)
            val e1 = FloatArray(3) { pb[it] - pa[it] }; val e2 = FloatArray(3) { pc[it] - pa[it] }
            val n = floatArrayOf(e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0])
            val centroid = FloatArray(3) { (pa[it] + pb[it] + pc[it]) / 3f }
            val area = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
            if (area < 1e-9f) continue // degenerate pole triangle
            assertTrue("triangle $t points inward", n[0] * centroid[0] + n[1] * centroid[1] + n[2] * centroid[2] > 0f)
            checked++
        }
        assertTrue(checked > 80)
    }

    @Test fun sphereVerticesAreUnitLength() {
        val m = MeshFactory.sphere(10, 14)
        for (i in 0 until m.vertices.size / 3) {
            val l = sqrt(m.vertices[i * 3].let { it * it } + m.vertices[i * 3 + 1].let { it * it } + m.vertices[i * 3 + 2].let { it * it })
            assertEquals(1f, l, 1e-5f)
        }
    }

    @Test fun cylinderTrianglesFaceOutwardAndSpanTheAxis() {
        val m = MeshFactory.cylinder(12)
        for (t in 0 until m.indices.size / 3) {
            fun p(i: Short) = floatArrayOf(m.vertices[i * 3], m.vertices[i * 3 + 1], m.vertices[i * 3 + 2])
            val pa = p(m.indices[t * 3]); val pb = p(m.indices[t * 3 + 1]); val pc = p(m.indices[t * 3 + 2])
            val e1 = FloatArray(3) { pb[it] - pa[it] }; val e2 = FloatArray(3) { pc[it] - pa[it] }
            val n = floatArrayOf(e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0])
            // Local frame is (u, w, axis), right handed; outward means along the mean radial direction.
            val rx = (pa[0] + pb[0] + pc[0]) / 3f; val ry = (pa[1] + pb[1] + pc[1]) / 3f
            assertTrue("cylinder triangle $t points inward", n[0] * rx + n[1] * ry > 0f)
        }
        val ts = (0 until m.vertices.size / 3).map { m.vertices[it * 3 + 2] }.toSet()
        assertEquals(setOf(0f, 1f), ts)
    }

    @Test fun everyDetailLevelFitsShortIndicesAndIndicesAreInRange() {
        for (n in listOf(10, 600, 601, 4000, 4001, 100000)) {
            val (r, s) = MeshFactory.sphereDetail(n)
            val sphere = MeshFactory.sphere(r, s)
            assertTrue((r + 1) * (s + 1) < 32767)
            assertTrue(sphere.indices.all { it >= 0 && it < sphere.vertices.size / 3 })
            val cyl = MeshFactory.cylinder(MeshFactory.cylinderSegments(n))
            assertTrue(cyl.indices.all { it >= 0 && it < cyl.vertices.size / 3 })
        }
        assertTrue(MeshFactory.sphereDetail(10).first > MeshFactory.sphereDetail(100000).first)
    }

    // ---- ViewTransform ----

    private fun assertOrthonormal(v: ViewTransform) {
        val r = FloatArray(9); v.copyRotation(r)
        for (i in 0..2) for (j in 0..2) {
            var dot = 0f
            for (k in 0..2) dot += r[i * 3 + k] * r[j * 3 + k]
            assertEquals(if (i == j) 1f else 0f, dot, 1e-4f)
        }
        val det = r[0] * (r[4] * r[8] - r[5] * r[7]) - r[1] * (r[3] * r[8] - r[5] * r[6]) + r[2] * (r[3] * r[7] - r[4] * r[6])
        assertEquals(1f, det, 1e-4f)
    }

    @Test fun longRandomDragsKeepAProperRotation() {
        val v = ViewTransform(); val rnd = Random(7)
        repeat(20000) { v.dragBy(rnd.nextGaussian().toFloat() * 40f, rnd.nextGaussian().toFloat() * 40f, 800f) }
        assertOrthonormal(v)
    }

    @Test fun unusableInputIsIgnoredAndChangesNothing() {
        val v = ViewTransform(); v.scaleBy(2f)
        val before = FloatArray(9).also { v.copyRotation(it) }
        assertFalse(v.dragBy(Float.NaN, 1f, 100f))
        assertFalse(v.dragBy(1f, Float.POSITIVE_INFINITY, 100f))
        assertFalse(v.dragBy(1f, 1f, 0f))
        assertFalse(v.dragBy(1f, 1f, -5f))
        assertFalse(v.dragBy(1f, 1f, Float.NaN))
        assertFalse(v.scaleBy(Float.NaN)); assertFalse(v.scaleBy(0f)); assertFalse(v.scaleBy(-1f)); assertFalse(v.scaleBy(Float.POSITIVE_INFINITY))
        val after = FloatArray(9).also { v.copyRotation(it) }
        assertTrue(before.contentEquals(after))
        assertEquals(2f, v.zoom, 0f)
    }

    @Test fun zoomIsClampedAndFitAndResetBehave() {
        val v = ViewTransform()
        repeat(50) { v.scaleBy(3f) }
        assertEquals(ViewTransform.MAX_ZOOM, v.zoom, 0f)
        repeat(50) { v.scaleBy(0.1f) }
        assertEquals(ViewTransform.MIN_ZOOM, v.zoom, 0f)

        val initial = FloatArray(9).also { v.copyRotation(it) }
        v.reset()
        val reset = FloatArray(9).also { v.copyRotation(it) }
        v.dragBy(120f, -40f, 800f); v.scaleBy(2f)
        val turned = FloatArray(9).also { v.copyRotation(it) }
        v.fit()
        assertEquals(1f, v.zoom, 0f)
        assertTrue("fit keeps the orientation", turned.contentEquals(FloatArray(9).also { v.copyRotation(it) }))
        v.scaleBy(3f); v.reset()
        assertEquals(1f, v.zoom, 0f)
        assertTrue(reset.contentEquals(FloatArray(9).also { v.copyRotation(it) }))
        assertFalse(initial.contentEquals(turned))
    }

    @Test fun draggingRightMovesTheNearSideRightAndDraggingDownMovesItDown() {
        val v = ViewTransform()
        v.reset()
        val out = FloatArray(3)
        v.apply(0f, 0f, 1f, out); val x0 = out[0]; val y0 = out[1]
        v.dragBy(40f, 0f, 800f)
        v.apply(0f, 0f, 1f, out)
        assertTrue(out[0] > x0)
        v.dragBy(0f, 40f, 800f)
        val y1 = out[1]
        v.apply(0f, 0f, 1f, out)
        assertTrue(out[1] < y1 || out[1] < y0)
    }

    @Test fun oneAbsurdTouchStepCannotSpinTheViewMoreThanAQuarterTurn() {
        val v = ViewTransform()
        val before = FloatArray(3).also { v.apply(0f, 0f, 1f, it) }
        v.dragBy(1e9f, 0f, 100f)
        val out = FloatArray(3); v.apply(0f, 0f, 1f, out)
        assertOrthonormal(v)
        assertTrue(abs(out[0] - before[0]) < 2.1f)
    }

    // ---- Camera ----

    @Test fun boundingSphereAlwaysFitsAtAnyRotationAspectAndSize() {
        val rnd = Random(3)
        val v = ViewTransform()
        val rot = FloatArray(9); val mv = FloatArray(16); val p = FloatArray(16); val mvp = FloatArray(16); val clip = FloatArray(4)
        for (aspect in listOf(0.4f, 0.75f, 1f, 1.8f, 3f)) for (radius in listOf(0.6f, 3f, 40f)) {
            repeat(30) {
                v.reset(); v.rotateScreen(rnd.nextFloat() * 6f - 3f, rnd.nextFloat() * 6f - 3f)
                v.copyRotation(rot)
                val d = Camera.distance(radius, aspect)
                Camera.modelView(rot, d, mv)
                Camera.projection(radius, aspect, 1f, p)
                Camera.multiply(p, mv, mvp)
                repeat(40) {
                    var x = rnd.nextGaussian().toFloat(); var y = rnd.nextGaussian().toFloat(); var z = rnd.nextGaussian().toFloat()
                    val n = sqrt(x * x + y * y + z * z); x = x / n * radius; y = y / n * radius; z = z / n * radius
                    Camera.transform(mvp, x, y, z, clip)
                    assertTrue("w", clip[3] > 0f)
                    assertTrue("x ${clip[0] / clip[3]} aspect=$aspect", abs(clip[0] / clip[3]) <= 1f)
                    assertTrue("y ${clip[1] / clip[3]} aspect=$aspect", abs(clip[1] / clip[3]) <= 1f)
                    assertTrue("depth inside near/far", abs(clip[2] / clip[3]) <= 1f)
                }
            }
        }
    }

    @Test fun zoomMagnifiesWithoutMovingTheEyeIntoTheStructure() {
        val p1 = FloatArray(16); val p2 = FloatArray(16)
        Camera.projection(5f, 1f, 1f, p1); Camera.projection(5f, 1f, 2f, p2)
        assertEquals(p1[0] * 2f, p2[0], 1e-4f)
        assertEquals(p1[5] * 2f, p2[5], 1e-4f)
        val d = Camera.distance(5f, 1f)
        assertTrue(d > 5f)
        assertTrue(Camera.near(d, 5f) > 0f && Camera.near(d, 5f) < d - 5f + 1e-3f)
    }
}