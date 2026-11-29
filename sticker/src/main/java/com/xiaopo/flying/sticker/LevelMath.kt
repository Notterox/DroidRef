package com.xiaopo.flying.sticker

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max

/**
 * Sizes and choices for an image's levels of detail. Level 0 is the image at its full shown size;
 * each level above halves both sides (rounding up). Pure arithmetic, so it's unit-tested.
 */
object LevelMath {
    /** The coarsest level whose longer side is at most this many pixels is kept in memory always. */
    const val PREVIEW_SIDE = 512

    fun levelWidth(width: Int, level: Int) = max(1, (width + (1 shl level) - 1) shr level)

    /** The level kept in memory always: the first whose longer side fits [PREVIEW_SIDE]. */
    fun previewLevel(width: Int, height: Int): Int {
        var level = 0
        while (max(levelWidth(width, level), levelWidth(height, level)) > PREVIEW_SIDE) level++
        return level
    }

    /**
     * The level to draw when one image pixel covers [scale] screen pixels: the coarsest level
     * whose pixels are still no larger than a screen pixel, so nothing looks soft. Capped at
     * [maxLevel] (the preview), which is used however far the board is zoomed out.
     */
    fun levelFor(scale: Float, maxLevel: Int): Int {
        if (!(scale > 0f) || scale >= 1f) return 0
        // A tiny epsilon keeps exact powers of two (scale 0.25 -> level 2) from rounding down.
        val level = floor(ln(1.0 / scale) / ln(2.0) + 1e-6).toInt()
        return level.coerceIn(0, maxLevel)
    }
}
