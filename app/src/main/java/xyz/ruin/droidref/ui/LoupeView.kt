package xyz.ruin.droidref.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.min

/** Eyedropper loupe: new colour on top, previous colour below, a ring marking the sample point. */
class LoupeView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()

    var current = 0
        set(v) { field = v; invalidate() }
    var previous = 0
        set(v) { field = v; invalidate() }

    init {
        elevation = 12 * dp
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - 3 * dp
        clip.reset()
        clip.addCircle(cx, cy, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        paint.color = current
        canvas.drawRect(0f, 0f, width.toFloat(), cy, paint)
        paint.color = previous
        canvas.drawRect(0f, cy, width.toFloat(), height.toFloat(), paint)
        paint.color = 0xFF262628.toInt()
        canvas.drawCircle(cx, cy, r * 0.42f, paint)
        canvas.restore()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * dp
        paint.color = 0xFFF2F2F4.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.strokeWidth = 2 * dp
        canvas.drawCircle(cx, cy, 7 * dp, paint)
    }
}
