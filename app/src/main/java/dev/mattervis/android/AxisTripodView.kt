package dev.mattervis.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import kotlin.math.hypot

/**
 * Small a / b / c axis key in the lower-left corner of the viewport, in the MatterVis style (arrows, italic labels,
 * a dot where an axis points at the viewer). It fills the view's bounds but draws only inside the inset rectangle
 * reserved by [GizmoInset], which the GL scene never uses. Purely decorative, hidden from accessibility, and not
 * clickable, so touches fall through to the viewer.
 */
class AxisTripodView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private var source: AtomView? = null
    private val rotation = FloatArray(9)
    private val out = FloatArray(3)
    private val labels = arrayOf("a", "b", "c")
    private val density = resources.displayMetrics.density

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        color = AXIS_COLOR
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AXIS_COLOR }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LABEL_COLOR
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val head = Path()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(view: AtomView) {
        source = view
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val atoms = source ?: return
        val axes = atoms.cellAxes ?: return
        // Same function and view size as the renderer, so the key sits exactly in the inset the scene leaves free.
        val inset = GizmoInset.layout(width, height, GizmoInset.sizePx(density), GizmoInset.marginPx(density))
        if (!inset.hasGizmo) return
        atoms.copyRotation(rotation)
        val fm = text.fontMetrics
        val labelW = labels.maxOf { text.measureText(it) }
        val labelH = fm.descent - fm.ascent
        val box = inset.gizmo
        val l = AxisLayout.layout(
            rotation, axes, box.width.toFloat(), box.height.toFloat(), labelW, labelH,
            margin = 2f * density, pad = 3f * density,
        )
        if (l.length <= 0f) return
        canvas.save()
        canvas.translate(box.left.toFloat(), box.top.toFloat())
        canvas.clipRect(0f, 0f, box.width.toFloat(), box.height.toFloat())
        drawKey(canvas, l, fm)
        canvas.restore()
    }

    private fun drawKey(canvas: Canvas, l: AxisLayout.Result, fm: Paint.FontMetrics) {
        canvas.drawCircle(l.originX, l.originY, 2.5f * density, fill)
        for (i in 0 until 3) {
            if (!l.foreshortened[i]) {
                val dx = l.tipX[i] - l.originX
                val dy = l.tipY[i] - l.originY
                val len = hypot(dx, dy)
                canvas.drawLine(l.originX, l.originY, l.tipX[i], l.tipY[i], line)
                val ux = dx / len; val uy = dy / len
                val h = 5f * density
                head.reset()
                head.moveTo(l.tipX[i], l.tipY[i])
                head.lineTo(l.tipX[i] - ux * h - uy * h * 0.45f, l.tipY[i] - uy * h + ux * h * 0.45f)
                head.lineTo(l.tipX[i] - ux * h + uy * h * 0.45f, l.tipY[i] - uy * h - ux * h * 0.45f)
                head.close()
                canvas.drawPath(head, fill)
            }
            // Centre the glyph box (not just the baseline) on the computed label position.
            canvas.drawText(labels[i], l.labelX[i], l.labelY[i] - (fm.ascent + fm.descent) / 2f, text)
        }
    }

    private companion object {
        // Slate-blue key on the white canvas: arrows 4.5:1, labels in the shell's navy ink.
        val AXIS_COLOR = Color.parseColor("#4A5A72")
        val LABEL_COLOR = Color.parseColor("#14213D")
    }
}

