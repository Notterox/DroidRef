package xyz.ruin.droidref.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/** A colour dot with a dark gap and a grey ring, as on the redesign's colour button. */
class SwatchView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF161618.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A8A90.toInt() }

    var color: Int = Color.RED
        set(v) {
            field = v
            invalidate()
        }

    /** Diameter of the colour dot. */
    var dotSize = 26f * dp
        set(v) {
            field = v
            invalidate()
        }

    var showRing = true

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(dotSize / 2, min(width, height) / 2f - 4 * dp)
        if (showRing) {
            canvas.drawCircle(cx, cy, r + 3.5f * dp, ring)
            canvas.drawCircle(cx, cy, r + 2 * dp, gap)
        }
        fill.color = color
        canvas.drawCircle(cx, cy, r, fill)
    }
}
