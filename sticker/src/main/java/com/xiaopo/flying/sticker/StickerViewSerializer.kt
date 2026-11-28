package com.xiaopo.flying.sticker

import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import org.msgpack.core.MessagePack
import org.msgpack.core.MessagePacker
import org.msgpack.core.MessageUnpacker
import java.io.*
import java.security.MessageDigest

fun MessagePacker.packMatrix(matrix: Matrix) {
    val temp = FloatArray(9)
    matrix.getValues(temp)
    temp.forEach { this.packFloat(it) }
}

fun MessageUnpacker.unpackMatrix(): Matrix {
    val temp = FloatArray(9)
    (0..8).forEach { temp[it] = this.unpackFloat() }
    val matrix = Matrix()
    matrix.setValues(temp)
    return matrix
}

fun MessagePacker.packRect(rect: Rect) {
    this.packInt(rect.left)
    this.packInt(rect.top)
    this.packInt(rect.right)
    this.packInt(rect.bottom)
}

fun MessageUnpacker.unpackRect(): Rect {
    val left = this.unpackInt()
    val top = this.unpackInt()
    val right = this.unpackInt()
    val bottom = this.unpackInt()
    return Rect(left, top, right, bottom)
}

fun MessagePacker.packRectF(rectF: RectF) {
    this.packFloat(rectF.left)
    this.packFloat(rectF.top)
    this.packFloat(rectF.right)
    this.packFloat(rectF.bottom)
}

fun MessageUnpacker.unpackRectF(): RectF {
    val left = this.unpackFloat()
    val top = this.unpackFloat()
    val right = this.unpackFloat()
    val bottom = this.unpackFloat()
    return RectF(left, top, right, bottom)
}

class StickerViewSerializer {
    data class Entry(
        val bounds: Rect,
        val matrix: Matrix,
        val cropBounds: RectF,
        val flipHorizontal: Boolean,
        val flipVertical: Boolean
    )

    data class StickerMetadata(val bitmap: ByteArray, val instances: MutableList<Entry>)
    data class Board(val version: Int, val date: Long, val canvasMatrix: Matrix, val stickers: Map<String, StickerMetadata>)

    /** A board read from a file, with its images decoded, ready for [applyBoard]. */
    class LoadedBoard(val canvasMatrix: Matrix, val stickers: List<DrawableSticker>)

    /**
     * Captures the board's current state. Call on the main thread; the result can then be
     * written with [write] on a background thread, since it shares no mutable state.
     */
    fun snapshot(viewModel: StickerViewModel): Board {
        val dedup: MutableMap<String, StickerMetadata> = LinkedHashMap()

        viewModel.stickers.value!!.forEach {
            val drawableSticker = it as DrawableSticker
            val entry = Entry(
                Rect(drawableSticker.getRealBounds()),
                Matrix(drawableSticker.matrix),
                RectF(drawableSticker.croppedBounds),
                drawableSticker.isFlippedHorizontally,
                drawableSticker.isFlippedVertically
            )
            dedup.getOrPut(
                it.sha256!!,
                { StickerMetadata(drawableSticker.bitmapCache, mutableListOf()) }).instances.add(entry)
        }

        return Board(SERIAL_VERSION, System.currentTimeMillis(), Matrix(viewModel.canvasMatrix.value!!.getMatrix()), dedup)
    }

    /**
     * Builds stickers for [board], decoding each distinct image once. Slow for big boards:
     * call on a background thread.
     */
    fun decode(board: Board, resources: Resources): LoadedBoard {
        val stickers = board.stickers.flatMap { (sha, metadata) ->
            // Every instance of an image shares its size; decode at that size so the drawable,
            // bounds and crop all agree, whatever limits were in force when it was saved.
            val bounds = metadata.instances.firstOrNull()?.bounds ?: return@flatMap emptyList()
            val bitmap = ImageCodec.decode(metadata.bitmap, ImageCodec.Size(bounds.width(), bounds.height()))
                ?: return@flatMap emptyList()
            metadata.instances.map { entry ->
                val sticker = DrawableSticker(BitmapDrawable(resources, bitmap), metadata.bitmap, sha)
                sticker.realBounds = entry.bounds
                sticker.croppedBounds = entry.cropBounds
                sticker.setMatrix(entry.matrix)
                sticker.isFlippedHorizontally = entry.flipHorizontal
                sticker.isFlippedVertically = entry.flipVertical
                sticker
            }
        }
        return LoadedBoard(board.canvasMatrix, stickers)
    }

    /** Replaces the board's contents with [loaded]. Call on the main thread. */
    fun applyBoard(viewModel: StickerViewModel, loaded: LoadedBoard) {
        viewModel.removeAllStickers()
        viewModel.stickers.value!!.addAll(loaded.stickers)

        viewModel.canvasMatrix.value!!.setMatrix(loaded.canvasMatrix)
        viewModel.canvasMatrix.value!!.notifyChange()
        viewModel.updateCanvasMatrix()
    }

    /** Saves the board. Main-thread convenience for [snapshot] + [write]. */
    fun serialize(viewModel: StickerViewModel, file: File) = write(snapshot(viewModel), file)

    /** Writes [board] to [file]. Safe to call on a background thread. */
    fun write(board: Board, file: File) {
        // Why isn't there a maintained binary serialization library for Android? MoshiPack is
        // several Kotlin versions out of date, and Moshi is way too slow because it's JSON.
        MessagePack.newDefaultPacker(BufferedOutputStream(FileOutputStream(file)))
            .use { p ->
                p.packInt(board.version)
                p.packLong(board.date)
                p.packMatrix(board.canvasMatrix)
                p.packArrayHeader(board.stickers.size)
                board.stickers.forEach { (sha, sticker) ->
                    p.packString(sha)
                    p.packBinaryHeader(sticker.bitmap.size)
                    p.addPayload(sticker.bitmap)
                    p.packArrayHeader(sticker.instances.size)
                    sticker.instances.forEach {
                        p.packRect(it.bounds)
                        p.packMatrix(it.matrix)
                        p.packRectF(it.cropBounds)
                        p.packBoolean(it.flipHorizontal)
                        p.packBoolean(it.flipVertical)
                    }
                }
            }
    }

    /** Loads a board. Main-thread convenience for [read] + [decode] + [applyBoard]. */
    fun deserialize(viewModel: StickerViewModel, inputStream: InputStream, resources: Resources) =
        applyBoard(viewModel, decode(read(inputStream), resources))

    /** Parses a board file. Safe to call on a background thread. */
    fun read(inputStream: InputStream): Board {
        return MessagePack.newDefaultUnpacker(inputStream)
            .use { u ->
                val version = u.unpackInt()
                val date = u.unpackLong()
                val canvasMatrix = u.unpackMatrix()
                val stickerCount = u.unpackArrayHeader()
                // Keep file order: it's the stacking order the board was saved with.
                val stickers: LinkedHashMap<String, StickerMetadata> = LinkedHashMap()
                (0 until stickerCount).forEach{
                    val sha = u.unpackString()
                    val bitmapSize = u.unpackBinaryHeader()
                    val bitmap = u.readPayload(bitmapSize)
                    val instanceCount = u.unpackArrayHeader()
                    val instances: ArrayList<Entry> = ArrayList()
                    (0 until instanceCount).mapTo(instances) {
                        val bounds = u.unpackRect()
                        val matrix = u.unpackMatrix()
                        val cropBounds = u.unpackRectF()
                        val flipHorizontal = u.unpackBoolean()
                        val flipVertical = u.unpackBoolean()
                        Entry(bounds, matrix, cropBounds, flipHorizontal, flipVertical)
                    }
                    stickers[sha] = StickerMetadata(bitmap, instances)
                }
                Board(version, date, canvasMatrix, stickers)
            }
    }

    companion object {
        const val SERIAL_VERSION = 1

        fun drawableToBitmap(drawable: Drawable): Bitmap {
            if (drawable is BitmapDrawable) {
                val bitmapDrawable = drawable
                if (bitmapDrawable.bitmap != null) {
                    return bitmapDrawable.bitmap
                }
            }
            var bitmap: Bitmap = if (drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) {
                Bitmap.createBitmap(
                    1,
                    1,
                    Bitmap.Config.ARGB_8888
                ) // Single color bitmap will be created of 1x1 pixel
            } else {
                Bitmap.createBitmap(
                    drawable.intrinsicWidth,
                    drawable.intrinsicHeight,
                    Bitmap.Config.ARGB_8888
                )
            }
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            return bitmap
        }

        fun sha256(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(bytes)
            return digest.fold("", { str, it -> str + "%02x".format(it) })
        }
    }
}