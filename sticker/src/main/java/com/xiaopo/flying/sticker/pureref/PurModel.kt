package com.xiaopo.flying.sticker.pureref

import kotlin.math.max
import kotlin.math.min

/**
 * PureRef `.pur` support: plain-JVM model shared by the readers and writer.
 *
 * Format knowledge comes from the community reverse-engineering of PureRef files:
 * - 1.x ("legacy"): FyorDev/PureRef-format (MIT), and its Kotlin port in Iurika-N-T-R/DroRef (MIT).
 * - 2.x: the format description in Vacyyyy/pur-2-file-format (FORMAT.md); implemented from
 *   that description only, no code was taken from it.
 * PureRef is a trademark of Idyllic Pixel AB; DroidRef is not affiliated with it.
 */

/** Thrown for files that aren't PureRef scenes, or use a version we can't read. */
class PurFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * A 2D affine transform in Qt's QTransform convention (row vectors):
 * `x' = m11*x + m21*y + dx`, `y' = m12*x + m22*y + dy`.
 */
data class QtTransform(
    val m11: Double, val m12: Double,
    val m21: Double, val m22: Double,
    val dx: Double, val dy: Double
) {
    fun map(x: Double, y: Double) = Pair(m11 * x + m21 * y + dx, m12 * x + m22 * y + dy)

    /** The transform that applies [inner] first, then this one. */
    fun after(inner: QtTransform) = QtTransform(
        m11 = m11 * inner.m11 + m21 * inner.m12,
        m12 = m12 * inner.m11 + m22 * inner.m12,
        m21 = m11 * inner.m21 + m21 * inner.m22,
        m22 = m12 * inner.m21 + m22 * inner.m22,
        dx = m11 * inner.dx + m21 * inner.dy + dx,
        dy = m12 * inner.dx + m22 * inner.dy + dy
    )

    val determinant get() = m11 * m22 - m12 * m21

    fun inverse(): QtTransform {
        val d = determinant
        require(d != 0.0) { "Transform is not invertible" }
        val i11 = m22 / d
        val i12 = -m12 / d
        val i21 = -m21 / d
        val i22 = m11 / d
        return QtTransform(i11, i12, i21, i22, -(i11 * dx + i21 * dy), -(i12 * dx + i22 * dy))
    }

    companion object {
        val IDENTITY = QtTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
        fun translate(x: Double, y: Double) = QtTransform(1.0, 0.0, 0.0, 1.0, x, y)
        fun scale(sx: Double, sy: Double) = QtTransform(sx, 0.0, 0.0, sy, 0.0, 0.0)
    }
}

/** An axis-aligned rectangle in image pixels. */
data class PixelRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top

    companion object {
        /** Bounding box of a polygon given as (x, y) pairs. */
        fun bounding(points: List<Pair<Double, Double>>) = PixelRect(
            points.minOf { it.first }, points.minOf { it.second },
            points.maxOf { it.first }, points.maxOf { it.second }
        )
    }

    fun intersect(other: PixelRect) = PixelRect(
        max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom)
    )
}

/**
 * One image on a PureRef board.
 *
 * @param data the encoded image file (PNG, JPEG, ...); shared between instances of one image
 * @param width image width in pixels
 * @param height image height in pixels
 * @param pixelToWorld maps image pixel coordinates to scene coordinates
 * @param crop visible part of the image in pixels; PureRef allows any polygon, this is its
 *   bounding box (so rotated, non-rectangular crops come out as rectangles), or null if uncropped
 * @param z stacking value; higher is on top
 */
class PurImage(
    val data: ByteArray,
    val width: Int,
    val height: Int,
    val pixelToWorld: QtTransform,
    val crop: PixelRect?,
    val z: Double
)

/**
 * A PureRef board, reduced to what DroidRef can show.
 *
 * @param formatVersion version string from the file, e.g. "1.10" or "2.1"
 * @param skippedNotes text notes, which DroidRef has no equivalent for
 * @param skippedLinked images stored as links to files on the PC that saved the board
 * @param skippedOther drawings, and images whose data couldn't be read
 */
class PurScene(
    val formatVersion: String,
    val images: List<PurImage>,
    val skippedNotes: Int = 0,
    val skippedLinked: Int = 0,
    val skippedOther: Int = 0
) {
    val skippedCount get() = skippedNotes + skippedLinked + skippedOther
}

/** Reads any supported `.pur` version. */
object PureRefFiles {
    /** The format version string at the start of [bytes], or null if it isn't a PureRef file. */
    fun formatVersion(bytes: ByteArray): String? {
        if (bytes.size < 8) return null
        val len = ((bytes[0].toInt() and 0xff) shl 24) or ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)
        if (len !in 2..32 || len % 2 != 0 || 4 + len > bytes.size) return null
        val version = String(bytes, 4, len, Charsets.UTF_16BE)
        return version.takeIf { Regex("""\d+\.\d+""").matches(it) }
    }

    /** True for files written in the 2.x format (SQLite-based), false for 1.x. */
    fun isVersion2(version: String) = (version.substringBefore('.').toIntOrNull() ?: 0) >= 2

    /** Pixel size of PNG data, from its IHDR chunk, or null if [data] isn't a PNG. */
    fun pngSize(data: ByteArray): Pair<Int, Int>? {
        if (data.size < 24 || !isPng(data)) return null
        fun int(at: Int) = ((data[at].toInt() and 0xff) shl 24) or ((data[at + 1].toInt() and 0xff) shl 16) or
            ((data[at + 2].toInt() and 0xff) shl 8) or (data[at + 3].toInt() and 0xff)
        return Pair(int(16), int(20))
    }

    fun isPng(data: ByteArray) = data.size >= 8 && PNG_SIGNATURE.indices.all { data[it] == PNG_SIGNATURE[it] }

    private val PNG_SIGNATURE = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
}
