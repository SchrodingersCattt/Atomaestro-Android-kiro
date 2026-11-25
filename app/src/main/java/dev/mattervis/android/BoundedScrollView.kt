package dev.mattervis.android

import android.content.Context
import android.util.AttributeSet
import android.view.View.MeasureSpec
import android.widget.ScrollView
import kotlin.math.min

/**
 * A ScrollView that never grows beyond a fraction of the screen height, so a long Analysis list scrolls inside
 * its panel instead of squeezing the persistent viewport away in portrait.
 */
class BoundedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScrollView(context, attrs) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = (resources.displayMetrics.heightPixels * MAX_FRACTION).toInt()
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val bounded = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap else min(size, cap)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(bounded, MeasureSpec.AT_MOST))
    }

    private companion object {
        const val MAX_FRACTION = 0.40f
    }
}
