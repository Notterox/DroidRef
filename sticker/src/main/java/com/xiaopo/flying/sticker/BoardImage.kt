package com.xiaopo.flying.sticker

import android.graphics.Bitmap

/**
 * One image on the board: its original encoded bytes (what gets saved) and the bitmaps it's
 * drawn from, as a pyramid of levels of detail (see [LevelMath]).
 *
 * [width] x [height] is the image's shown size (level 0, see [ImageCodec.displaySize]); sticker
 * coordinates are in these units whatever level is drawn. Only [preview] stays in memory; the
 * sharper levels are decoded when the zoom needs them and kept in [ImageLevels]' cache, so a
 * zoomed-out board of many large images costs little memory and draws fast.
 *
 * Several stickers can share one image (duplicates, or one image placed twice in a file).
 */
class BoardImage private constructor(
    val bytes: ByteArray,
    val sha256: String,
    val width: Int,
    val height: Int,
    val preview: Bitmap,
    val previewLevel: Int
) {
    /** Cache key of [level]. */
    internal fun key(level: Int) = "$sha256/$width/$level"

    fun levelSize(level: Int) = ImageCodec.Size(LevelMath.levelWidth(width, level), LevelMath.levelWidth(height, level))

    /**
     * The bitmap to draw when one image pixel covers [scale] screen pixels. If the right level
     * isn't decoded yet, it's requested and a level that is ready is returned meanwhile: one
     * level sharper if cached (cheap enough to draw), otherwise the nearest coarser one.
     */
    fun bitmapFor(scale: Float): Bitmap {
        val want = LevelMath.levelFor(scale, previewLevel)
        if (want == previewLevel) return preview
        ImageLevels.get(this, want)?.let { return it }
        ImageLevels.request(this, want)
        if (want > 0) ImageLevels.get(this, want - 1)?.let { return it }
        for (level in want + 1 until previewLevel) ImageLevels.get(this, level)?.let { return it }
        return preview
    }

    /** Like [bitmapFor], but decodes the right level now if needed (for export). Slow. */
    fun bitmapNow(scale: Float): Bitmap {
        val want = LevelMath.levelFor(scale, previewLevel)
        if (want == previewLevel) return preview
        return ImageLevels.get(this, want) ?: ImageLevels.decodeNow(this, want) ?: preview
    }

    companion object {
        /**
         * Reads an image shown at [shown] size, decoding only its preview. Returns null if
         * [bytes] can't be decoded. Slow: call on a background thread.
         */
        fun create(bytes: ByteArray, sha256: String, shown: ImageCodec.Size): BoardImage? {
            val previewLevel = LevelMath.previewLevel(shown.width, shown.height)
            val previewSize = ImageCodec.Size(LevelMath.levelWidth(shown.width, previewLevel), LevelMath.levelWidth(shown.height, previewLevel))
            val preview = ImageCodec.decode(bytes, previewSize) ?: return null
            return BoardImage(bytes, sha256, shown.width, shown.height, preview, previewLevel)
        }

        /** An image whose full-size bitmap is already at hand, e.g. after a destructive crop. */
        fun fromBitmap(full: Bitmap, bytes: ByteArray, sha256: String): BoardImage {
            val previewLevel = LevelMath.previewLevel(full.width, full.height)
            val preview = if (previewLevel == 0) full
            else Bitmap.createScaledBitmap(full, LevelMath.levelWidth(full.width, previewLevel), LevelMath.levelWidth(full.height, previewLevel), true)
            val image = BoardImage(bytes, sha256, full.width, full.height, preview, previewLevel)
            if (previewLevel > 0) ImageLevels.put(image, 0, full)
            return image
        }
    }
}
