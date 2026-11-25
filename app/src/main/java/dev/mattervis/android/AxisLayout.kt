package dev.mattervis.android

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Geometry of the a / b / c axis key, kept pure so the bounds can be unit tested. The key's origin is the centre of
 * its square, the arrow length is chosen so that every arrow tip *and every label rectangle* stays inside the view
 * for any orientation, and a label is always clamped into the view as a final safety net.
 */
object AxisLayout {
    class Result(
        val originX: Float,
        val originY: Float,
        /** Arrow length (px) for a unit axis lying in the screen plane. */
        val length: Float,
        val tipX: FloatArray,
        val tipY: FloatArray,
        /** Label centres. */
        val labelX: FloatArray,
        val labelY: FloatArray,
        /** True where the axis points (nearly) at or away from the viewer, so no arrow is drawn. */
        val foreshortened: BooleanArray,
    )

    /** Axes shorter than this fraction of full length (on screen) get a label beside the origin instead. */
    const val MIN_VISIBLE_FRACTION = 0.18f

    /**
     * @param rotation row-major 3x3 orientation
     * @param axes unit lattice directions (structure space), one array of 3 per axis
     * @param labelW widest label width (px); [labelH] the label line height (px)
     * @param margin free space (px) kept between everything and the view edge; [pad] gap between tip and label
     */
    fun layout(
        rotation: FloatArray,
        axes: Array<FloatArray>,
        width: Float,
        height: Float,
        labelW: Float,
        labelH: Float,
        margin: Float,
        pad: Float,
    ): Result {
        val ox = width / 2f
        val oy = height / 2f
        val hw = labelW / 2f
        val hh = labelH / 2f
        val half = min(width, height) / 2f
        val length = max(0f, half - margin - pad - 2f * max(hw, hh))
        val n = axes.size
        val tipX = FloatArray(n); val tipY = FloatArray(n)
        val labelX = FloatArray(n); val labelY = FloatArray(n)
        val short = BooleanArray(n)
        for (i in 0 until n) {
            val a = axes[i]
            val vx = rotation[0] * a[0] + rotation[1] * a[1] + rotation[2] * a[2]
            val vy = rotation[3] * a[0] + rotation[4] * a[1] + rotation[5] * a[2]
            val sx = vx * length
            val sy = -vy * length // view y is up, screen y is down
            val len = hypot(sx, sy)
            tipX[i] = ox + sx; tipY[i] = oy + sy
            var dx: Float; var dy: Float
            var base: Float
            if (len >= MIN_VISIBLE_FRACTION * length && len > 0f) {
                dx = sx / len; dy = sy / len; base = len
            } else {
                // Pointing at the viewer: park the label diagonally beside the origin, one slot per axis.
                short[i] = true
                tipX[i] = ox; tipY[i] = oy
                val slot = i % 4
                dx = if (slot % 2 == 0) 1f else -1f
                dy = if (slot < 2) -1f else 1f
                val inv = 0.70710678f
                dx *= inv; dy *= inv
                base = 0f
            }
            val support = min(
                if (abs(dx) > 1e-4f) hw / abs(dx) else Float.MAX_VALUE,
                if (abs(dy) > 1e-4f) hh / abs(dy) else Float.MAX_VALUE,
            )
            val reach = base + pad + support
            labelX[i] = (ox + dx * reach).coerceIn(margin + hw, max(margin + hw, width - margin - hw))
            labelY[i] = (oy + dy * reach).coerceIn(margin + hh, max(margin + hh, height - margin - hh))
        }
        return Result(ox, oy, length, tipX, tipY, labelX, labelY, short)
    }
}
