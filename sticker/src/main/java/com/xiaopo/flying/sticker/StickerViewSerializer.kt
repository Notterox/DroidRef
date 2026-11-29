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
import com.xiaopo.flying.sticker.ink.Brush
import com.xiaopo.flying.sticker.ink.Stroke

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

/** Strokes: brush, colour, size, opacity, then x/y/pressure as big-endian floats. */
fun MessagePacker.packStrokes(strokes: List<Stroke>) {
    this.packArrayHeader(strokes.size)
    strokes.forEach { s ->
        this.packInt(s.brush.ordinal)
        this.packInt(s.color)
        this.packFloat(s.size)
        this.packFloat(s.opacity)
        val buf = java.nio.ByteBuffer.allocate(s.points.size * 4)
        s.points.forEach { buf.putFloat(it) }
        this.packBinaryHeader(buf.capacity())
        this.addPayload(buf.array())
    }
}

fun MessageUnpacker.unpackStrokes(): List<Stroke> = (0 until this.unpackArrayHeader()).map {
    val brush = Brush.byId(this.unpackInt())
    val color = this.unpackInt()
    val size = this.unpackFloat()
    val opacity = this.unpackFloat()
    val bytes = this.readPayload(this.unpackBinaryHeader())
    val buf = java.nio.ByteBuffer.wrap(bytes)
    Stroke(FloatArray(bytes.size / 4) { buf.float }, color, size, opacity, brush)
}

/**
 * [transform] applied to every item, a few at a time on background threads; results keep the
 * input's order. For decoding a board's images, where each takes a while.
 */
fun <T, R> List<T>.parallelMap(transform: (T) -> R): List<R> {
    if (size < 2) return map(transform)
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
    try {
        return map { item -> pool.submit<R> { transform(item) } }.map { it.get() }
    } catch (e: java.util.concurrent.ExecutionException) {
        throw e.cause ?: e
    } finally {
        pool.shutdown()
    }
}

class StickerViewSerializer {
    /**
     * One placement of an image.
     *
     * @param z stacking position on the board (0 = bottom); since version 2
     * @param ink strokes drawn on this placement, in image coordinates; since version 2
     */
    data class Entry(
        val bounds: Rect,
        val matrix: Matrix,
        val cropBounds: RectF,
        val flipHorizontal: Boolean,
        val flipVertical: Boolean,
        val z: Int = 0,
        val ink: List<Stroke> = emptyList()
    )

    data class StickerMetadata(val bitmap: ByteArray, val instances: MutableList<Entry>)

    /**
     * @param boardInk strokes on the board itself, in world coordinates; since version 2
     * @param name the board's name; since version 2
     */
    data class Board(
        val version: Int,
        val date: Long,
        val canvasMatrix: Matrix,
        val stickers: Map<String, StickerMetadata>,
        val boardInk: List<Stroke> = emptyList(),
        val name: String? = null
    )

    /** A board read from a file, with its images decoded, ready for [applyBoard]. */
    class LoadedBoard(
        val canvasMatrix: Matrix,
        val stickers: List<DrawableSticker>,
        val boardInk: List<Stroke> = emptyList(),
        val name: String? = null
    )

    /**
     * Captures the board's current state. Call on the main thread; the result can then be
     * written with [write] on a background thread, since it shares no mutable state.
     */
    fun snapshot(viewModel: StickerViewModel): Board {
        val dedup: MutableMap<String, StickerMetadata> = LinkedHashMap()

        viewModel.stickers.value!!.forEachIndexed { z, it ->
            val drawableSticker = it as DrawableSticker
            val entry = Entry(
                Rect(drawableSticker.getRealBounds()),
                Matrix(drawableSticker.matrix),
                RectF(drawableSticker.croppedBounds),
                drawableSticker.isFlippedHorizontally,
                drawableSticker.isFlippedVertically,
                z,
                it.ink.toList() // strokes never change once drawn, so sharing them is safe
            )
            dedup.getOrPut(
                it.sha256!!,
                { StickerMetadata(drawableSticker.bitmapCache, mutableListOf()) }).instances.add(entry)
        }

        return Board(
            SERIAL_VERSION, System.currentTimeMillis(), Matrix(viewModel.canvasMatrix.value!!.getMatrix()), dedup,
            viewModel.boardInk.toList(), viewModel.boardName
        )
    }

    /**
     * Builds stickers for [board], reading each distinct image once (only its preview is
     * decoded; see [BoardImage]). Slow for big boards: call on a background thread.
     */
    @Suppress("UNUSED_PARAMETER")
    fun decode(board: Board, resources: Resources): LoadedBoard {
        val stickers = board.stickers.entries.toList().parallelMap { (sha, metadata) ->
            // Every instance of an image shares its size; show it at that size so the bitmap,
            // bounds and crop all agree, whatever limits were in force when it was saved.
            val bounds = metadata.instances.firstOrNull()?.bounds ?: return@parallelMap emptyList()
            val image = BoardImage.create(metadata.bitmap, sha, ImageCodec.Size(bounds.width(), bounds.height()))
                ?: return@parallelMap emptyList()
            metadata.instances.map { entry ->
                val sticker = DrawableSticker(image)
                sticker.realBounds = entry.bounds
                sticker.croppedBounds = entry.cropBounds
                sticker.setMatrix(entry.matrix)
                sticker.isFlippedHorizontally = entry.flipHorizontal
                sticker.isFlippedVertically = entry.flipVertical
                sticker.ink.addAll(entry.ink)
                entry.z to sticker
            }
        }.flatten().sortedBy { it.first }.map { it.second }
        return LoadedBoard(board.canvasMatrix, stickers, board.boardInk, board.name)
    }

    /** Replaces the board's contents with [loaded]. Call on the main thread. */
    fun applyBoard(viewModel: StickerViewModel, loaded: LoadedBoard) {
        viewModel.removeAllStickers()
        viewModel.stickers.value!!.addAll(loaded.stickers)
        viewModel.onBoardReplaced(loaded.boardInk)
        viewModel.boardName = loaded.name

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
                        p.packInt(it.z)
                        p.packStrokes(it.ink)
                    }
                }
                p.packStrokes(board.boardInk)
                if (board.name == null) p.packNil() else p.packString(board.name)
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
                var order = 0
                if (version > SERIAL_VERSION) throw IOException("Board was saved by a newer version of DroidRef")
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
                        if (version >= 2) {
                            Entry(bounds, matrix, cropBounds, flipHorizontal, flipVertical, u.unpackInt(), u.unpackStrokes())
                        } else {
                            // Version 1 kept no stacking order beyond file order.
                            Entry(bounds, matrix, cropBounds, flipHorizontal, flipVertical, order++)
                        }
                    }
                    stickers[sha] = StickerMetadata(bitmap, instances)
                }
                if (version >= 2) {
                    val boardInk = u.unpackStrokes()
                    val name = if (u.tryUnpackNil()) null else u.unpackString()
                    Board(version, date, canvasMatrix, stickers, boardInk, name)
                } else {
                    Board(version, date, canvasMatrix, stickers)
                }
            }
    }

    companion object {
        /** 1: images only. 2: adds stacking order, ink and the board name. */
        const val SERIAL_VERSION = 2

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