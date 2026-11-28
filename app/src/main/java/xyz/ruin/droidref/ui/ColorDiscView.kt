package xyz.ruin.droidref.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Hue ring around a saturation/brightness square (the redesign's "Disc"). */
class ColorDiscView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val squarePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val knobShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x66000000
    }
    private val square = RectF()
    private val hsv = floatArrayOf(0f, 1f, 1f)
    private var dragging = 0 // 1 = ring, 2 = square

    /** Called with the new colour while dragging; done = true when the finger lifts. */
    var onColorChange: ((color: Int, done: Boolean) -> Unit)? = null

    var color: Int
        get() = Color.HSVToColor(hsv)
        set(c) {
            val h = hsv[0]
            Color.colorToHSV(c, hsv)
            if (hsv[1] == 0f || hsv[2] == 0f) hsv[0] = h // greys have no hue: keep the ring where it was
            invalidate()
        }

    private val ringWidth get() = 24 * dp
    private val radius get() = min(width, height) / 2f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val colors = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f % 360f, 1f, 1f)) }
        ringPaint.shader = SweepGradient(w / 2f, h / 2f, colors, null)
        ringPaint.strokeWidth = ringWidth
        // Largest square inside the ring's hole, with a small gap.
        val inner = radius - ringWidth - 10 * dp
        val half = inner / Math.sqrt(2.0).toFloat()
        square.set(w / 2f - half, h / 2f - half, w / 2f + half, h / 2f + half)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, radius - ringWidth / 2, ringPaint)

        // Saturation left to right, then brightness as a black overlay top to bottom. (Two
        // layers rather than a ComposeShader: before API 28 the GPU can't compose two gradients.)
        val pure = Color.HSVToColor(floatArrayOf(hsv[0], 1f, 1f))
        squarePaint.shader = LinearGradient(square.left, 0f, square.right, 0f, Color.WHITE, pure, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(square, 6 * dp, 6 * dp, squarePaint)
        squarePaint.shader = LinearGradient(0f, square.top, 0f, square.bottom, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(square, 6 * dp, 6 * dp, squarePaint)

        // Ring knob at the hue angle (0° at the right, clockwise like SweepGradient).
        val a = Math.toRadians(hsv[0].toDouble())
        val r = radius - ringWidth / 2
        drawKnob(canvas, cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat(), 11 * dp, 3 * dp)
        drawKnob(canvas, square.left + hsv[1] * square.width(), square.top + (1 - hsv[2]) * square.height(), 8 * dp, 2.5f * dp)
    }

    private fun drawKnob(canvas: Canvas, x: Float, y: Float, r: Float, stroke: Float) {
        knobShadow.strokeWidth = stroke + 2 * dp
        canvas.drawCircle(x, y, r, knobShadow)
        knobPaint.strokeWidth = stroke
        canvas.drawCircle(x, y, r, knobPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cx = width / 2f
        val cy = height / 2f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val d = hypot(event.x - cx, event.y - cy)
                dragging = when {
                    square.contains(event.x, event.y) -> 2
                    d >= radius - ringWidth - 6 * dp && d <= radius + 6 * dp -> 1
                    else -> 0
                }
                if (dragging == 0) return false
                update(event.x, event.y, false)
            }
            MotionEvent.ACTION_MOVE -> if (dragging != 0) update(event.x, event.y, false)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging != 0) {
                update(event.x, event.y, true)
                dragging = 0
            }
        }
        return true
    }

    private fun update(x: Float, y: Float, done: Boolean) {
        if (dragging == 1) {
            var deg = Math.toDegrees(atan2((y - height / 2f).toDouble(), (x - width / 2f).toDouble())).toFloat()
            if (deg < 0) deg += 360f
            hsv[0] = deg
        } else {
            hsv[1] = ((x - square.left) / square.width()).coerceIn(0f, 1f)
            hsv[2] = 1f - ((y - square.top) / square.height()).coerceIn(0f, 1f)
        }
        invalidate()
        onColorChange?.invoke(color, done)
    }
}
