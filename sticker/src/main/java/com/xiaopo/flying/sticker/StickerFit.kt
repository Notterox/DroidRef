package com.xiaopo.flying.sticker

import android.graphics.Matrix
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

object StickerFit {
    /** World bounds of the visible (cropped) part of [stickers], or null if there are none. */
    fun bounds(stickers: List<Sticker>): RectF? {
        var result: RectF? = null
        for (s in stickers) {
            val c = s.croppedBounds
            val pts = floatArrayOf(c.left, c.top, c.right, c.top, c.right, c.bottom, c.left, c.bottom)
            s.matrix.mapPoints(pts)
            for (i in 0 until 8 step 2) {
                val r = result
                if (r == null) result = RectF(pts[i], pts[i + 1], pts[i], pts[i + 1]) else r.union(pts[i], pts[i + 1])
            }
        }
        return result
    }

    /** A canvas matrix showing all of [stickers], centered, within [fraction] of the view. */
    fun matrixFor(stickers: List<Sticker>, viewWidth: Int, viewHeight: Int, fraction: Float = 0.9f): Matrix {
        val bounds = bounds(stickers)
        if (bounds == null || viewWidth <= 0 || viewHeight <= 0) return Matrix()
        val scale = fraction * min(viewWidth / max(bounds.width(), 1f), viewHeight / max(bounds.height(), 1f))
        return Matrix().apply {
            setTranslate(-bounds.centerX(), -bounds.centerY())
            postScale(scale, scale)
            postTranslate(viewWidth / 2f, viewHeight / 2f)
        }
    }
}
