package com.xiaopo.flying.sticker.pureref

import android.content.res.Resources
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import com.xiaopo.flying.sticker.DrawableSticker
import com.xiaopo.flying.sticker.ImageCodec
import com.xiaopo.flying.sticker.StickerViewModel
import com.xiaopo.flying.sticker.StickerViewSerializer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

/** Converts between PureRef scenes and DroidRef boards. */
object PureRefBoards {
    /** Largest PNG written per image on export (PureRef 1.x only stores PNG). */
    private const val EXPORT_MAX_SIDE = 8192
    private const val EXPORT_MAX_PIXELS = 50_000_000L

    /** An imported board, plus how many PureRef items had no DroidRef equivalent. */
    class Import(val board: StickerViewSerializer.LoadedBoard, val scene: PurScene)

    // ---- Import -------------------------------------------------------------------------------

    /**
     * Reads a `.pur` file of any supported version. Slow: call on a background thread.
     *
     * @param viewWidth width of the view the board will be shown in, to fit it on screen
     * @param viewHeight height of that view
     * @param cacheDir where 2.x scenes are unpacked for SQLite to open
     */
    fun import(bytes: ByteArray, resources: Resources, viewWidth: Int, viewHeight: Int, cacheDir: File): Import {
        val version = PureRefFiles.formatVersion(bytes) ?: throw PurFormatException("Not a PureRef file")
        val scene = if (PureRefFiles.isVersion2(version)) read2(bytes, version, cacheDir)
        else PurLegacy.read(bytes) { data -> ImageCodec.readSize(data)?.let { it.width to it.height } }

        val stickers = scene.images.mapNotNull { toSticker(it, resources) }
        return Import(StickerViewSerializer.LoadedBoard(fitToView(stickers, viewWidth, viewHeight), stickers), scene)
    }

    private fun read2(bytes: ByteArray, version: String, cacheDir: File): PurScene {
        val file = File.createTempFile("pureref", ".db", cacheDir)
        try {
            file.outputStream().use { Pur2.writeDatabase(bytes, it) }
            val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                return Pur2.read(AndroidDatabase(db), version)
            } finally {
                db.close()
            }
        } finally {
            file.delete()
            File(file.path + "-journal").delete()
        }
    }

    private class AndroidDatabase(val db: SQLiteDatabase) : Pur2.Database {
        override fun query(sql: String): List<Map<String, Any?>> = db.rawQuery(sql, null).use { c ->
            val rows = ArrayList<Map<String, Any?>>()
            while (c.moveToNext()) {
                rows += (0 until c.columnCount).associate { i ->
                    c.getColumnName(i) to when (c.getType(i)) {
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> c.getString(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> null
                    }
                }
            }
            rows
        }
    }

    private fun toSticker(image: PurImage, resources: Resources): DrawableSticker? {
        val upright = ImageCodec.readSize(image.data) ?: return null
        val shown = ImageCodec.displaySize(upright)
        val bitmap = ImageCodec.decode(image.data, shown) ?: return null

        // Sticker coordinates are shown-bitmap pixels; PureRef's are the image's own pixels.
        val kx = image.width.toDouble() / shown.width
        val ky = image.height.toDouble() / shown.height
        val t = image.pixelToWorld.after(QtTransform.scale(kx, ky))

        val sticker = DrawableSticker(
            BitmapDrawable(resources, bitmap), image.data, StickerViewSerializer.sha256(image.data)
        )
        sticker.croppedBounds = image.crop?.let {
            RectF((it.left / kx).toFloat(), (it.top / ky).toFloat(), (it.right / kx).toFloat(), (it.bottom / ky).toFloat())
        } ?: RectF(sticker.realBounds)
        sticker.setMatrix(t.toAndroid())
        // A mirrored transform is a horizontal flip (plus some rotation); the flag keeps
        // DroidRef's corner handles and crop edges the right way round.
        sticker.isFlippedHorizontally = t.determinant < 0
        return sticker
    }

    /** A canvas matrix showing all of [stickers], centered, within 90% of the view. */
    private fun fitToView(stickers: List<DrawableSticker>, viewWidth: Int, viewHeight: Int): Matrix {
        if (stickers.isEmpty() || viewWidth <= 0 || viewHeight <= 0) return Matrix()
        val corners = stickers.flatMap { s ->
            val c = s.croppedBounds
            val pts = floatArrayOf(c.left, c.top, c.right, c.top, c.right, c.bottom, c.left, c.bottom)
            s.matrix.mapPoints(pts)
            pts.toList().chunked(2)
        }
        val bounds = RectF(
            corners.minOf { it[0] }, corners.minOf { it[1] }, corners.maxOf { it[0] }, corners.maxOf { it[1] }
        )
        val scale = 0.9f * min(viewWidth / max(bounds.width(), 1f), viewHeight / max(bounds.height(), 1f))
        return Matrix().apply {
            setTranslate(-bounds.centerX(), -bounds.centerY())
            postScale(scale, scale)
            postTranslate(viewWidth / 2f, viewHeight / 2f)
        }
    }

    // ---- Export -------------------------------------------------------------------------------

    /** What export needs from one sticker, copied so it can be written off the main thread. */
    class ExportItem(val data: ByteArray, val sha: String, val matrix: Matrix, val bounds: Rect, val crop: RectF)

    /** Captures the board for [write]. Call on the main thread. */
    fun snapshot(viewModel: StickerViewModel): List<ExportItem> =
        viewModel.stickers.value!!.filterIsInstance<DrawableSticker>().map {
            ExportItem(it.bitmapCache, it.sha256, Matrix(it.matrix), Rect(it.realBounds), RectF(it.croppedBounds))
        }

    /**
     * Writes [items] as a PureRef 1.x ("legacy") scene, which PureRef 1.x and 2.x both open.
     * Non-PNG images are converted to PNG, as PureRef itself does for legacy scenes. Slow:
     * call on a background thread.
     */
    fun write(items: List<ExportItem>, out: OutputStream) {
        val pngs = HashMap<String, Pair<ByteArray, ImageCodec.Size>?>()
        val images = items.mapNotNull { item ->
            val (png, size) = pngs.getOrPut(item.sha) { toPng(item.data) } ?: return@mapNotNull null
            val kx = size.width.toDouble() / item.bounds.width()
            val ky = size.height.toDouble() / item.bounds.height()
            PurLegacy.OutImage(
                png = png,
                width = size.width,
                height = size.height,
                pixelToWorld = item.matrix.toQt().after(QtTransform.scale(1 / kx, 1 / ky)),
                crop = PixelRect(item.crop.left * kx, item.crop.top * ky, item.crop.right * kx, item.crop.bottom * ky)
                    .takeIf { item.crop != RectF(item.bounds) },
                key = item.sha
            )
        }
        PurLegacy.write(images, out)
    }

    private fun toPng(data: ByteArray): Pair<ByteArray, ImageCodec.Size>? {
        val upright = ImageCodec.readSize(data) ?: return null
        // PNGs without EXIF rotation can go in as they are.
        val rawPng = PureRefFiles.pngSize(data)
        if (rawPng != null && rawPng.first == upright.width && rawPng.second == upright.height) return data to upright

        val size = ImageCodec.fitWithin(upright, EXPORT_MAX_SIDE, EXPORT_MAX_PIXELS)
        val bitmap = ImageCodec.decode(data, size) ?: return null
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        return png to size
    }

    private fun QtTransform.toAndroid() = Matrix().apply {
        setValues(floatArrayOf(m11.toFloat(), m21.toFloat(), dx.toFloat(), m12.toFloat(), m22.toFloat(), dy.toFloat(), 0f, 0f, 1f))
    }

    private fun Matrix.toQt(): QtTransform {
        val v = FloatArray(9).also(::getValues)
        return QtTransform(
            m11 = v[Matrix.MSCALE_X].toDouble(), m12 = v[Matrix.MSKEW_Y].toDouble(),
            m21 = v[Matrix.MSKEW_X].toDouble(), m22 = v[Matrix.MSCALE_Y].toDouble(),
            dx = v[Matrix.MTRANS_X].toDouble(), dy = v[Matrix.MTRANS_Y].toDouble()
        )
    }
}
