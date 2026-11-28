package com.xiaopo.flying.sticker

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import timber.log.Timber
import java.io.ByteArrayInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Decodes images for the board.
 *
 * Boards keep each image's original encoded bytes (what gets saved), and show a bitmap decoded
 * from them. The shown bitmap is the full image unless it exceeds [MAX_SIDE] / [MAX_PIXELS],
 * which keeps a single bitmap well under the ~100 MB per-draw limit of Android's Canvas.
 * EXIF orientation is applied, so phone photos come out upright.
 */
object ImageCodec {
    const val MAX_SIDE = 4096
    const val MAX_PIXELS = 4096 * 4096

    data class Size(val width: Int, val height: Int)

    /** Upright (EXIF-applied) size of [bytes], or null if they aren't a decodable image. */
    fun readSize(bytes: ByteArray): Size? {
        val raw = rawSize(bytes) ?: return null
        return if (swapsAxes(orientation(bytes))) Size(raw.height, raw.width) else raw
    }

    /** The size an image of [source] size is shown at: unchanged, or scaled down to fit the limits. */
    fun displaySize(source: Size): Size = fitWithin(source, MAX_SIDE, MAX_PIXELS.toLong())

    /** [source], scaled down (never up) to at most [maxSide] per side and [maxPixels] in total. */
    fun fitWithin(source: Size, maxSide: Int, maxPixels: Long): Size {
        val w = source.width.toDouble()
        val h = source.height.toDouble()
        val scale = min(1.0, min(maxSide / max(w, h), sqrt(maxPixels / (w * h))))
        return Size(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
    }

    /**
     * Decodes [bytes] upright and at exactly [target] size (upright coordinates), using
     * power-of-two subsampling and then filtered scaling. Returns null if decoding fails.
     */
    fun decode(bytes: ByteArray, target: Size): Bitmap? {
        try {
            val raw = rawSize(bytes) ?: return null
            val orientation = orientation(bytes)
            val rawTarget = if (swapsAxes(orientation)) Size(target.height, target.width) else target

            var sample = 1
            while (raw.width / (sample * 2) >= rawTarget.width && raw.height / (sample * 2) >= rawTarget.height) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null

            val matrix = orientationMatrix(orientation)
            matrix.preScale(
                rawTarget.width.toFloat() / decoded.width,
                rawTarget.height.toFloat() / decoded.height
            )
            var result = if (matrix.isIdentity) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (result.width != target.width || result.height != target.height) {
                // Matrix mapping can round a pixel off; snap to the exact size.
                result = Bitmap.createScaledBitmap(result, target.width, target.height, true)
            }
            if (result !== decoded) decoded.recycle()
            return result
        } catch (e: OutOfMemoryError) {
            Timber.e(e, "Out of memory decoding %dx%d image", target.width, target.height)
            return null
        } catch (e: IllegalArgumentException) {
            Timber.e(e, "Failed to decode image")
            return null
        }
    }

    private fun rawSize(bytes: ByteArray): Size? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return if (options.outWidth > 0 && options.outHeight > 0) Size(options.outWidth, options.outHeight) else null
    }

    private fun orientation(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL // Not a format with EXIF, or unreadable metadata.
    }

    private fun swapsAxes(orientation: Int) = when (orientation) {
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270 -> true
        else -> false
    }

    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
}
