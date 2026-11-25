package dev.mattervis.android

import kotlin.math.max
import kotlin.math.min

/**
 * Screen-space split of the viewer into a **scene viewport** (structure and cell outline) and a small **gizmo inset**
 * (the a / b / c orientation key) that never overlap. Pure integer geometry so the guarantees can be unit tested; both
 * the GL renderer (scene viewport) and [AxisTripodView] (gizmo rectangle) call the same function with the same view
 * size, so they cannot disagree.
 *
 * Coordinates are view pixels with the origin at the top left (Android convention). The gizmo is anchored at the
 * lower left in portrait and landscape: in portrait (height >= width) the inset is a strip along the bottom, in
 * landscape (width > height) a strip along the left edge. The scene viewport is everything else, so the cell outline
 * and atoms, which the camera fits inside the scene viewport, can never reach the key.
 *
 * Guards: the key is never larger than [MAX_SHORT_SIDE_FRACTION] of the short side, the margin never more than a
 * quarter of the key, and if the remaining scene viewport would be smaller than [MIN_SCENE_PX] on either axis the
 * inset is dropped entirely (scene = whole view, no key) instead of squeezing the structure.
 */
object GizmoInset {
    const val SIZE_DP = 84f
    const val MARGIN_DP = 6f
    const val MAX_SHORT_SIDE_FRACTION = 0.30f
    const val MIN_SCENE_PX = 32

    class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
        val isEmpty: Boolean get() = width <= 0 || height <= 0

        fun intersects(o: Rect): Boolean =
            !isEmpty && !o.isEmpty && left < o.right && o.left < right && top < o.bottom && o.top < bottom

        fun contains(o: Rect): Boolean =
            o.isEmpty || (o.left >= left && o.right <= right && o.top >= top && o.bottom <= bottom)

        override fun equals(other: Any?) =
            other is Rect && left == other.left && top == other.top && right == other.right && bottom == other.bottom

        override fun hashCode() = ((left * 31 + top) * 31 + right) * 31 + bottom
        override fun toString() = "Rect($left,$top,$right,$bottom)"
    }

    /** [gizmo] is empty (and [hasGizmo] false) when no inset was reserved. */
    class Result(val view: Rect, val scene: Rect, val gizmo: Rect) {
        val hasGizmo: Boolean get() = !gizmo.isEmpty
    }

    fun sizePx(density: Float): Int = max(1, Math.round(SIZE_DP * density))
    fun marginPx(density: Float): Int = max(0, Math.round(MARGIN_DP * density))

    /**
     * @param reserve false when the key is hidden (no cell, or Axes switched off): the scene then uses the whole view.
     */
    fun layout(width: Int, height: Int, gizmoPx: Int, marginPx: Int, reserve: Boolean = true): Result {
        val w = max(width, 0)
        val h = max(height, 0)
        val view = Rect(0, 0, w, h)
        val none = Result(view, view, Rect(0, 0, 0, 0))
        if (!reserve || w == 0 || h == 0 || gizmoPx <= 0) return none

        val size = min(gizmoPx, (min(w, h) * MAX_SHORT_SIDE_FRACTION).toInt())
        if (size <= 0) return none
        val margin = min(max(marginPx, 0), size / 4)
        val strip = size + 2 * margin

        val portrait = h >= w
        val scene = if (portrait) Rect(0, 0, w, h - strip) else Rect(strip, 0, w, h)
        if (scene.width < MIN_SCENE_PX || scene.height < MIN_SCENE_PX) return none
        val gizmo = Rect(margin, h - margin - size, margin + size, h - margin)
        return Result(view, scene, gizmo)
    }

    /** OpenGL's viewport origin is the lower left: converts a top-left [Rect] to (x, y, width, height). */
    fun toGlViewport(r: Rect, viewHeight: Int): IntArray = intArrayOf(r.left, viewHeight - r.bottom, r.width, r.height)
}
