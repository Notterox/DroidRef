package com.xiaopo.flying.sticker.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Brush presets (v1: Paint settings, no texture engine).
 *
 * @param minWidth width at zero pressure, as a fraction of the brush size
 * @param pressureGamma how strongly pressure widens the stroke; 0 ignores pressure
 * @param alpha opacity multiplier on top of the chosen opacity
 * @param flat square ends and constant width (markers)
 */
enum class Brush(val label: String, val minWidth: Float, val pressureGamma: Float, val alpha: Float, val flat: Boolean = false) {
    GRAPHITE("Graphite", 0.35f, 1.0f, 0.9f),
    SOFT_PENCIL("Soft pencil", 0.5f, 0.8f, 0.7f),
    LINER("Liner", 1f, 0f, 1f),
    CHARCOAL("Charcoal", 0.3f, 1.2f, 0.8f),
    MARKER("Marker", 1f, 0f, 0.6f, flat = true),
    HIGHLIGHTER("Highlighter", 1f, 0f, 0.35f, flat = true);

    companion object {
        fun byId(id: Int) = entries.getOrElse(id) { LINER }
    }
}

/**
 * One stroke, in the coordinates of the layer it belongs to: world coordinates for board ink,
 * image coordinates for ink drawn on an image.
 *
 * @param points x, y, pressure (0..1) triples
 * @param size full width in layer units
 * @param opacity 0..1, before the brush's own alpha
 */
class Stroke(
    val points: FloatArray,
    val color: Int,
    val size: Float,
    val opacity: Float,
    val brush: Brush
) {
    val pointCount get() = points.size / 3

    @Transient private var cachedPath: Path? = null

    /** Bounds in layer units, including the stroke width. */
    val bounds: RectF by lazy {
        val r = RectF(points[0], points[1], points[0], points[1])
        for (i in 0 until pointCount) r.union(points[i * 3], points[i * 3 + 1])
        r.inset(-size, -size)
        r
    }

    fun path(): Path = cachedPath ?: InkGeometry.outline(this).also { cachedPath = it }

    /** Distance from (x, y) to the stroke's center line, minus half its width. */
    fun distanceTo(x: Float, y: Float): Float {
        if (pointCount == 1) return hypot(x - points[0], y - points[1]) - size / 2
        var best = Float.MAX_VALUE
        for (i in 0 until pointCount - 1) {
            best = min(best, InkGeometry.segmentDistance(x, y, points[i * 3], points[i * 3 + 1], points[i * 3 + 3], points[i * 3 + 4]))
        }
        return best - size / 2
    }

    fun copy() = Stroke(points.copyOf(), color, size, opacity, brush)
}

/** Builds a stroke from input points, smoothing them as they come ("streamline"). */
class StrokeBuilder(
    val color: Int,
    val size: Float,
    val opacity: Float,
    val brush: Brush,
    /** 0 = raw input, towards 1 = heavily smoothed. */
    private val streamline: Float
) {
    private var data = FloatArray(3 * 64)
    private var count = 0
    private var sx = 0f
    private var sy = 0f
    private var preview: Stroke? = null

    val isEmpty get() = count == 0

    fun add(x: Float, y: Float, pressure: Float) {
        val p = pressure.coerceIn(0f, 1f)
        if (count == 0) { sx = x; sy = y } else {
            // Exponential moving average; the factor keeps fast strokes responsive.
            val k = 1f - streamline.coerceIn(0f, 0.95f)
            sx += (x - sx) * k
            sy += (y - sy) * k
            // Skip points that barely moved: they only add noise.
            val lx = data[(count - 1) * 3]
            val ly = data[(count - 1) * 3 + 1]
            if (hypot(sx - lx, sy - ly) < size * 0.05f) return
        }
        if ((count + 1) * 3 > data.size) data = data.copyOf(data.size * 2)
        data[count * 3] = sx
        data[count * 3 + 1] = sy
        data[count * 3 + 2] = p
        count++
        preview = null
    }

    /**
     * Ends the stroke exactly where the pen lifted. Smoothing trails the input, so without this
     * the line would stop short of the lift point.
     */
    fun finish(x: Float, y: Float, pressure: Float) {
        if (count == 0) return add(x, y, pressure)
        val lx = data[(count - 1) * 3]
        val ly = data[(count - 1) * 3 + 1]
        if (hypot(x - lx, y - ly) < 0.5f) return
        if ((count + 1) * 3 > data.size) data = data.copyOf(data.size * 2)
        data[count * 3] = x
        data[count * 3 + 1] = y
        data[count * 3 + 2] = pressure.coerceIn(0f, 1f)
        count++
        sx = x
        sy = y
        preview = null
    }

    /** The stroke as drawn so far. */
    fun current(): Stroke? = if (count == 0) null else preview ?: Stroke(data.copyOf(count * 3), color, size, opacity, brush).also { preview = it }

    fun build(): Stroke? = current()
}

internal object InkGeometry {
    fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    fun width(stroke: Stroke, pressure: Float): Float {
        val b = stroke.brush
        if (b.pressureGamma == 0f) return stroke.size
        return stroke.size * (b.minWidth + (1 - b.minWidth) * pressure.pow(b.pressureGamma))
    }

    /**
     * The filled outline of a stroke: a band along the points whose width follows pressure,
     * with round joints and ends. Drawn with one fill, so overlaps don't darken.
     */
    fun outline(stroke: Stroke): Path {
        val path = Path()
        val n = stroke.pointCount
        val p = stroke.points
        if (n == 0) return path
        if (stroke.brush.flat) {
            // Constant width, square ends: a stroked path, then converted to a fill.
            val center = Path()
            center.moveTo(p[0], p[1])
            if (n == 1) center.lineTo(p[0] + 0.01f, p[1])
            for (i in 1 until n) {
                val mx = (p[(i - 1) * 3] + p[i * 3]) / 2
                val my = (p[(i - 1) * 3 + 1] + p[i * 3 + 1]) / 2
                center.quadTo(p[(i - 1) * 3], p[(i - 1) * 3 + 1], mx, my)
            }
            center.lineTo(p[(n - 1) * 3], p[(n - 1) * 3 + 1])
            val paint = Paint().apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke.size
                strokeCap = Paint.Cap.SQUARE
                strokeJoin = Paint.Join.ROUND
            }
            paint.getFillPath(center, path)
            return path
        }
        // Joints are circles wound the same way as the segment quads below (counter-clockwise
        // on screen), so where they overlap the non-zero fill adds up instead of cancelling.
        for (i in 0 until n) {
            path.addCircle(p[i * 3], p[i * 3 + 1], max(width(stroke, p[i * 3 + 2]) / 2, 0.01f), Path.Direction.CCW)
        }
        for (i in 0 until n - 1) {
            val ax = p[i * 3]; val ay = p[i * 3 + 1]; val bx = p[i * 3 + 3]; val by = p[i * 3 + 4]
            val len = hypot(bx - ax, by - ay)
            if (len < 1e-4f) continue
            val nx = -(by - ay) / len
            val ny = (bx - ax) / len
            val wa = width(stroke, p[i * 3 + 2]) / 2
            val wb = width(stroke, p[i * 3 + 5]) / 2
            path.moveTo(ax + nx * wa, ay + ny * wa)
            path.lineTo(bx + nx * wb, by + ny * wb)
            path.lineTo(bx - nx * wb, by - ny * wb)
            path.lineTo(ax - nx * wa, ay - ny * wa)
            path.close()
        }
        return path
    }
}

/** Draws strokes. */
object InkRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /**
     * Draws [strokes] with [toScreen] mapping their layer coordinates to the screen; if [clip]
     * is set (layer coordinates), nothing outside it is drawn.
     */
    fun draw(canvas: Canvas, strokes: List<Stroke>, toScreen: Matrix, clip: RectF? = null) {
        if (strokes.isEmpty()) return
        canvas.save()
        canvas.concat(toScreen)
        if (clip != null) canvas.clipRect(clip)
        for (s in strokes) drawOne(canvas, s)
        canvas.restore()
    }

    fun drawOne(canvas: Canvas, stroke: Stroke) {
        paint.color = stroke.color
        paint.alpha = (255 * stroke.opacity * stroke.brush.alpha * Color.alpha(stroke.color) / 255f).toInt().coerceIn(0, 255)
        canvas.drawPath(stroke.path(), paint)
    }
}

/** Where a stroke lives: on the board, or on one image. */
sealed class InkTarget {
    object Board : InkTarget()
    class OnSticker(val sticker: com.xiaopo.flying.sticker.Sticker) : InkTarget()
}
