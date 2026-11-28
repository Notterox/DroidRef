package xyz.ruin.droidref.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import xyz.ruin.droidref.R

/**
 * The redesign's slider: a thin track with a filled part and a thumb. Vertical (side bar, value
 * grows upward, rounded-rect thumb) or horizontal (sheets, round thumb). Value is 0..1.
 */
class BarSlider @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val vertical: Boolean
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.track) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.track_fill) }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.thumb)
        setShadowLayer(3 * resources.displayMetrics.density, 0f, 1 * resources.displayMetrics.density, 0x66000000)
    }
    private val rect = RectF()

    var value = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    /** Called while dragging ([fromUser] true) with the new value, and with done = true on release. */
    var onChange: ((value: Float, done: Boolean) -> Unit)? = null

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.BarSlider)
        vertical = a.getInt(R.styleable.BarSlider_android_orientation, 0) == 1
        a.recycle()
        setLayerType(LAYER_TYPE_SOFTWARE, null) // for the thumb shadow
    }

    fun setAccentFill(accent: Boolean) {
        fillPaint.color = ContextCompat.getColor(context, if (accent) R.color.accent else R.color.track_fill)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (vertical) {
            val w = 8 * dp
            val left = (width - w) / 2
            val pad = 12 * dp
            val top = pad
            val bottom = height - pad
            rect.set(left, top, left + w, bottom)
            canvas.drawRoundRect(rect, w / 2, w / 2, trackPaint)
            val y = bottom - value * (bottom - top)
            rect.set(left, y, left + w, bottom)
            canvas.drawRoundRect(rect, w / 2, w / 2, fillPaint)
            val tw = 28 * dp
            val th = 20 * dp
            rect.set(width / 2f - tw / 2, y - th / 2, width / 2f + tw / 2, y + th / 2)
            canvas.drawRoundRect(rect, 6 * dp, 6 * dp, thumbPaint)
        } else {
            val h = 6 * dp
            val pad = 11 * dp
            val cy = height / 2f
            rect.set(pad, cy - h / 2, width - pad, cy + h / 2)
            canvas.drawRoundRect(rect, h / 2, h / 2, trackPaint)
            val x = pad + value * (width - 2 * pad)
            rect.set(pad, cy - h / 2, x, cy + h / 2)
            canvas.drawRoundRect(rect, h / 2, h / 2, fillPaint)
            canvas.drawCircle(x, cy, 11 * dp, thumbPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                value = if (vertical) {
                    val pad = 12 * dp
                    1f - (event.y - pad) / (height - 2 * pad)
                } else {
                    val pad = 11 * dp
                    (event.x - pad) / (width - 2 * pad)
                }
                onChange?.invoke(value, false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onChange?.invoke(value, true)
        }
        return true
    }
}
