package dev.mattervis.android

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The orientation key lives in its own screen-space inset that the scene viewport never uses. These tests cover the
 * pure geometry ([GizmoInset]), the camera fit inside the scene viewport (no clipping of structure or cell outline),
 * and the wiring contract of the renderer / views (GL state restored, same inset function on both sides).
 */
class GizmoInsetTest {

    private val density = 2.75f
    private val gizmoPx = GizmoInset.sizePx(density)
    private val marginPx = GizmoInset.marginPx(density)

    /** Typical phone viewer areas (px): portrait, landscape, tablet, square, and short or narrow extremes. */
    private val viewSizes = listOf(
        1080 to 1200, 1080 to 900, 1200 to 1000, 1600 to 700, 700 to 1600, 900 to 900, 2000 to 1400, 600 to 500, 400 to 400,
    )

    private fun layout(w: Int, h: Int, reserve: Boolean = true) = GizmoInset.layout(w, h, gizmoPx, marginPx, reserve)

    // ---- pure geometry -------------------------------------------------------------------------------------------

    @Test fun sceneAndGizmoAreInsideTheViewAndNeverOverlapInPortraitAndLandscape() {
        for ((w, h) in viewSizes) {
            val l = layout(w, h)
            assertTrue("$w x $h has a gizmo", l.hasGizmo)
            assertTrue("$w x $h scene inside", l.view.contains(l.scene))
            assertTrue("$w x $h gizmo inside", l.view.contains(l.gizmo))
            assertFalse("$w x $h overlap ${l.scene} ${l.gizmo}", l.scene.intersects(l.gizmo))
            assertTrue("scene at least 32px each way", l.scene.width >= GizmoInset.MIN_SCENE_PX && l.scene.height >= GizmoInset.MIN_SCENE_PX)
        }
    }

    @Test fun gizmoSitsInTheLowerLeftCornerWithItsMargin() {
        for ((w, h) in viewSizes) {
            val g = layout(w, h).gizmo
            assertEquals(marginPx, g.left)
            assertEquals(h - marginPx, g.bottom)
            assertEquals(g.width, g.height)
            assertTrue(g.width <= gizmoPx)
        }
    }

    @Test fun portraitReservesABottomStripAndLandscapeALeftStrip() {
        val p = layout(1080, 1200)
        assertEquals(0, p.scene.left); assertEquals(0, p.scene.top); assertEquals(1080, p.scene.right)
        assertTrue(p.scene.bottom < 1200)
        assertTrue("whole width kept in portrait", p.scene.width == 1080)

        val ls = layout(1600, 700)
        assertEquals(0, ls.scene.top); assertEquals(700, ls.scene.bottom); assertEquals(1600, ls.scene.right)
        assertTrue(ls.scene.left > 0)
        assertTrue("whole height kept in landscape", ls.scene.height == 700)
    }

    @Test fun scenePaysOnlyForTheInsetAndKeepsMostOfTheViewer() {
        for ((w, h) in viewSizes) {
            val l = layout(w, h)
            val fraction = l.scene.width.toDouble() * l.scene.height / (w.toDouble() * h)
            assertTrue("$w x $h keeps ${(fraction * 100).toInt()}%", fraction > 0.5)
            if (min(w, h) >= 600) assertTrue("$w x $h keeps ${(fraction * 100).toInt()}%", fraction > 0.65)
        }
    }

    @Test fun withoutAKeyTheSceneUsesTheWholeView() {
        for ((w, h) in viewSizes) {
            val l = layout(w, h, reserve = false)
            assertFalse(l.hasGizmo)
            assertEquals(l.view, l.scene)
            assertTrue(l.gizmo.isEmpty)
        }
    }

    @Test fun guardsDropTheInsetInsteadOfSqueezingTheSceneOrOverlapping() {
        // Degenerate or tiny views: never negative, never overlapping, never a scene below the minimum.
        for ((w, h) in listOf(0 to 0, 0 to 500, 500 to 0, -5 to -5, 1 to 1, 10 to 10, 40 to 40, 60 to 400, 400 to 60, 64 to 64)) {
            val l = layout(w, h)
            assertTrue(l.view.width >= 0 && l.view.height >= 0)
            assertTrue(l.view.contains(l.scene))
            assertFalse("$w x $h", l.scene.intersects(l.gizmo))
            if (l.hasGizmo) {
                assertTrue(l.view.contains(l.gizmo))
                assertTrue(l.scene.width >= GizmoInset.MIN_SCENE_PX && l.scene.height >= GizmoInset.MIN_SCENE_PX)
            } else {
                assertEquals(l.view, l.scene)
            }
        }
        assertFalse(GizmoInset.layout(800, 800, 0, 10).hasGizmo)
        assertFalse(GizmoInset.layout(800, 800, -4, 10).hasGizmo)
    }

    @Test fun anOversizedKeyIsShrunkToAFractionOfTheShortSide() {
        val l = GizmoInset.layout(300, 300, 900, 40)
        assertTrue(l.hasGizmo)
        assertTrue(l.gizmo.width <= (300 * GizmoInset.MAX_SHORT_SIDE_FRACTION).toInt())
        assertFalse(l.scene.intersects(l.gizmo))
        // A margin larger than a quarter of the key is capped too, so the strip stays proportionate.
        assertTrue(l.gizmo.left <= l.gizmo.width / 4)
    }

    @Test fun glViewportUsesTheLowerLeftOrigin() {
        val l = layout(1080, 1200)
        val vp = GizmoInset.toGlViewport(l.scene, 1200)
        assertEquals(0, vp[0])
        assertEquals(1200 - l.scene.bottom, vp[1])
        assertEquals(l.scene.width, vp[2]); assertEquals(l.scene.height, vp[3])
        // The inset is the strip below the scene in screen terms, i.e. the lowest GL rows.
        assertEquals(1200 - l.scene.bottom, GizmoInset.toGlViewport(l.scene, 1200)[1])
        val gl = GizmoInset.toGlViewport(l.gizmo, 1200)
        assertEquals(marginPx, gl[1])
    }

    // ---- the camera fits structure and cell inside the scene viewport ----------------------------------------------

    private fun structure(keep: Set<Int>? = null): Structure {
        val all = listOf(
            TestData.site("C", 1.0, 1.0, 1.0), TestData.site("C", 2.4, 1.0, 1.0), TestData.site("N", 8.7, 7.9, 6.9),
            TestData.site("O", 4.0, 6.0, 3.0), TestData.site("H", 9.5, 0.4, 7.4, 0.35, "2"),
        )
        val sites = all.filterIndexed { i, _ -> keep == null || i in keep }
        val root = JSONObject().put("sites", JSONArray(sites)).put("bonds", JSONArray()).put("revision", 1)
            .put("cell", JSONArray(listOf(listOf(10.0, 0.0, 0.0), listOf(1.5, 9.0, 0.0), listOf(0.0, 0.8, 8.0)).map { JSONArray(it) }))
        return SnapshotParser.parse(root.toString())
    }

    /** Pixel box (in view coordinates) covered by everything the camera is told to show, for [rotation]. */
    private fun pixelBox(scene: SceneModel, rotation: FloatArray, inset: GizmoInset.Result): GizmoInset.Rect {
        val ext = FloatArray(2).also { scene.fitExtents(rotation, it) }
        val aspect = inset.scene.width.toFloat() / inset.scene.height
        val p = FloatArray(16)
        OrthoCamera.projection(ext[0], ext[1], scene.boundRadius, aspect, 1f, p)
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        fun take(vx: Float, vy: Float, r: Float) {
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val nx = p[0] * (vx + sx * r); val ny = p[5] * (vy + sy * r)
                val px = inset.scene.left + (nx + 1f) / 2f * inset.scene.width
                val py = inset.scene.top + (1f - ny) / 2f * inset.scene.height
                minX = min(minX, Math.floor(px.toDouble()).toInt()); maxX = max(maxX, Math.ceil(px.toDouble()).toInt())
                minY = min(minY, Math.floor(py.toDouble()).toInt()); maxY = max(maxY, Math.ceil(py.toDouble()).toInt())
            }
        }
        fun view(x: Float, y: Float, z: Float) = floatArrayOf(
            rotation[0] * x + rotation[1] * y + rotation[2] * z,
            rotation[3] * x + rotation[4] * y + rotation[5] * z,
        )
        for (i in 0 until scene.atomCount) { val v = view(scene.x[i], scene.y[i], scene.z[i]); take(v[0], v[1], scene.radius[i]) }
        val c = scene.cellCorners!!
        for (k in 0 until 8) { val v = view(c[k * 3], c[k * 3 + 1], c[k * 3 + 2]); take(v[0], v[1], SceneModel.CELL_EDGE_RADIUS) }
        return GizmoInset.Rect(minX, minY, maxX, maxY)
    }

    private fun rotations(scene: SceneModel): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val view = ViewTransform()
        view.setHome(scene.homeRotation(), scene.homeTilt().first, scene.homeTilt().second)
        view.reset()
        val rnd = java.util.Random(11)
        repeat(60) { n ->
            if (n > 0) view.rotateScreen((rnd.nextFloat() - 0.5f) * 3f, (rnd.nextFloat() - 0.5f) * 3f)
            out += FloatArray(9).also { view.copyRotation(it) }
        }
        return out
    }

    @Test fun cellOutlineAndAtomsStayInsideTheSceneViewportAndOffTheKeyInPortraitAndLandscape() {
        val scene = SceneModel(structure(), DisplayMode.UNIT_CELL)
        assertEquals(DisplayMode.UNIT_CELL, scene.mode)
        for ((w, h) in viewSizes) {
            val inset = layout(w, h)
            for (rotation in rotations(scene)) {
                val box = pixelBox(scene, rotation, inset)
                assertTrue("$w x $h $box not inside ${inset.scene}", inset.scene.contains(box) || stays(box, inset.scene))
                assertFalse("$w x $h $box overlaps key ${inset.gizmo}", box.intersects(inset.gizmo))
            }
        }
    }

    /** One pixel of rounding slack from floor / ceil of the projected box. */
    private fun stays(b: GizmoInset.Rect, s: GizmoInset.Rect) =
        b.left >= s.left - 1 && b.top >= s.top - 1 && b.right <= s.right + 1 && b.bottom <= s.bottom + 1

    @Test fun aCandidatePreviewWithFewerSitesIsFittedTheSameWay() {
        // A candidate keeps the cell and a subset of the sites; the same inset and fit rules apply.
        val full = SceneModel(structure(), DisplayMode.UNIT_CELL)
        val subset = SceneModel(structure(keep = setOf(0, 1, 3)), DisplayMode.UNIT_CELL)
        for (scene in listOf(full, subset)) for ((w, h) in listOf(1080 to 1200, 1600 to 700)) {
            val inset = layout(w, h)
            for (rotation in rotations(scene)) {
                val box = pixelBox(scene, rotation, inset)
                assertTrue(stays(box, inset.scene))
                assertFalse(box.intersects(inset.gizmo))
            }
        }
    }

    @Test fun withoutTheKeyTheFitUsesTheWholeViewport() {
        val scene = SceneModel(structure(), DisplayMode.UNIT_CELL)
        val inset = layout(1080, 1200, reserve = false)
        for (rotation in rotations(scene)) assertTrue(stays(pixelBox(scene, rotation, inset), inset.view))
    }

    // ---- wiring contract (renderer, views, activity) -------------------------------------------------------------

    private fun src(name: String) = File("src/main/java/dev/mattervis/android/$name").readText()

    @Test fun rendererDrawsTheSceneInItsViewportClearsTheWholeSurfaceAndRestoresState() {
        val r = src("MatterVisRenderer.kt")
        assertTrue("same inset function as the key", r.contains("GizmoInset.layout(width, height, gizmoSizePx, gizmoMarginPx, state.reserveGizmo)"))
        assertTrue(r.contains("GLES30.glViewport(vp[0], vp[1]"))
        // The frame starts with the full surface viewport (so the clear covers the inset) and ends restoring it.
        val draw = r.substring(r.indexOf("override fun onDrawFrame"), r.indexOf("private fun drawScene"))
        assertTrue(draw.indexOf("glViewport(0, 0, width, height)") < draw.indexOf("glClear"))
        assertTrue(draw.contains("finally"))
        assertTrue(draw.substringAfter("finally").contains("glViewport(0, 0, width, height)"))
        assertTrue(draw.substringAfter("finally").contains("glDepthMask(true)"))
        assertTrue(draw.substringAfter("finally").contains("glDisable(GLES30.GL_BLEND)"))
        // The aspect used by the camera is the scene viewport's, not the surface's.
        assertTrue(r.contains("val aspect = max(vp[2], 1).toFloat() / max(vp[3], 1)"))
        assertFalse(r.contains("val aspect = width.toFloat() / height"))
    }

    @Test fun keyViewDrawsOnlyInsideTheInsetRectangleAndIsNotATouchTarget() {
        val v = src("AxisTripodView.kt")
        assertTrue(v.contains("GizmoInset.layout(width, height, GizmoInset.sizePx(density), GizmoInset.marginPx(density))"))
        assertTrue(v.contains("canvas.clipRect("))
        assertTrue(v.contains("IMPORTANT_FOR_ACCESSIBILITY_NO"))
        assertFalse(v.contains("setOnClickListener") || v.contains("isClickable = true"))
        // Both sides take their size from the same constants.
        assertTrue(src("AtomView.kt").contains("GizmoInset.sizePx(resources.displayMetrics.density)"))
        assertTrue(src("AtomView.kt").contains("GizmoInset.marginPx(resources.displayMetrics.density)"))
    }

    @Test fun insetIsReservedExactlyWhileTheKeyIsVisibleAndTheViewerStaysAccessible() {
        val m = src("MainActivity.kt")
        assertTrue(m.contains("atomView.setReserveGizmo(axisView.visibility == View.VISIBLE)"))
        assertTrue(src("AtomView.kt").contains("RenderState(current, selection, rotation, view.zoom, extents, reserveGizmo)"))
        // The viewer keeps its description and TalkBack actions.
        assertTrue(File("src/main/res/layout/view_viewport.xml").readText().contains("android:contentDescription=\"@string/atom_view_description\""))
        assertTrue(src("AtomView.kt").contains("installAccessibilityActions()"))
        // What used to be in the visible title row is still announced.
        assertTrue(m.contains("ViewLabels.titleOf(s.sourceName)"))
        assertTrue(m.contains("ViewLabels.summary(structure)"))
        assertNull(Regex("titleView").find(m))
    }
}
