package xyz.ruin.droidref.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.View
import androidx.core.content.ContextCompat
import com.xiaopo.flying.sticker.ink.Brush
import com.xiaopo.flying.sticker.ink.InkRenderer
import com.xiaopo.flying.sticker.ink.Stroke
import xyz.ruin.droidref.R
import kotlin.math.PI
import kotlin.math.sin

/** A sample wave drawn with the real brush, for the brush library. */
class BrushPreviewView(context: Context, private val brush: Brush) : View(context) {
    private var stroke: Stroke? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        val dp = resources.displayMetrics.density
        val n = 48
        val pts = FloatArray(n * 3)
        for (i in 0 until n) {
            val t = i / (n - 1f)
            pts[i * 3] = 6 * dp + t * (w - 12 * dp)
            pts[i * 3 + 1] = h / 2f + sin(t * 2 * PI).toFloat() * h * 0.22f
            pts[i * 3 + 2] = 0.25f + 0.75f * sin(t * PI).toFloat() // light at the ends, heavy in the middle
        }
        val size = when (brush) {
            Brush.CHARCOAL -> 9f
            Brush.MARKER, Brush.HIGHLIGHTER -> 8f
            Brush.SOFT_PENCIL -> 5f
            Brush.LINER -> 2f
            Brush.GRAPHITE -> 3f
        } * dp
        stroke = Stroke(pts, ContextCompat.getColor(context, R.color.text), size, 1f, brush)
    }

    override fun onDraw(canvas: Canvas) {
        stroke?.let { InkRenderer.draw(canvas, listOf(it), Matrix()) }
    }
}
