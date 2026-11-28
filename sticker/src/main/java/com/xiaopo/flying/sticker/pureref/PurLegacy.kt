package com.xiaopo.flying.sticker.pureref

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * PureRef 1.x ("legacy", version string "1.10") scenes. PureRef 2.x still opens these, and can
 * save them with "Save as > Legacy PureRef scene".
 *
 * Layout (big-endian; strings are a u32 byte count then UTF-16BE, 0xFFFFFFFF = null):
 * - 224-byte header: version, item counts, offset of the reference table, MD5 of bytes 108..EOF
 *   (as UTF-16 hex at 44), canvas rect at 112, view transform at 144.
 * - Image data: PNG files back to back. A further instance of an image is a 4-byte record
 *   holding the owning item's id; a linked (not embedded) image is 4 bytes of 0xFF.
 * - Items: GraphicsImageItem / GraphicsTextItem records, each starting with its end offset.
 *   Text items can be children of images or text; children follow their parent's record.
 * - The scene's folder path, then the reference table: per image item (id, start, end) of its
 *   image data.
 */
object PurLegacy {
    private const val HEADER_SIZE = 224
    private const val IMAGE_ITEM = "GraphicsImageItem"
    private const val TEXT_ITEM = "GraphicsTextItem"

    // ---- Reading ----------------------------------------------------------------------------

    private class RawImageItem(val id: Int, val transform: QtTransform, val z: Double, val cropPoints: List<Pair<Double, Double>>)

    /**
     * Parses a 1.x scene.
     *
     * @param sizeOf pixel size of encoded image data; defaults to reading PNG headers, which is
     *   all PureRef 1.x writes
     */
    fun read(bytes: ByteArray, sizeOf: (ByteArray) -> Pair<Int, Int>? = PureRefFiles::pngSize): PurScene {
        val version = PureRefFiles.formatVersion(bytes) ?: throw PurFormatException("Not a PureRef file")
        if (PureRefFiles.isVersion2(version)) throw PurFormatException("PureRef $version file, not legacy 1.x")
        if (bytes.size < HEADER_SIZE) throw PurFormatException("File is truncated")
        try {
            return Reader(bytes, version, sizeOf).read()
        } catch (e: IndexOutOfBoundsException) {
            throw PurFormatException("File is damaged or truncated", e)
        }
    }

    private class Reader(val bytes: ByteArray, val version: String, val sizeOf: (ByteArray) -> Pair<Int, Int>?) {
        val buf: ByteBuffer = ByteBuffer.wrap(bytes)
        val imageItems = ArrayList<RawImageItem>()
        var notes = 0

        fun read(): PurScene {
            val imageItemCount = u16(14)
            val refsOffset = buf.getLong(16).toInt()

            // Reference table: item id -> [start, end) of its image data.
            val refs = HashMap<Int, IntRange>()
            var p = refsOffset
            repeat(imageItemCount) {
                refs[buf.getInt(p)] = buf.getLong(p + 4).toInt() until buf.getLong(p + 12).toInt()
                p += 20
            }

            // Items follow the image data.
            var pos = refs.values.maxOfOrNull { it.last + 1 } ?: HEADER_SIZE
            while (pos < refsOffset && isItemAt(pos)) pos = readItem(pos, QtTransform.IDENTITY)

            var linked = 0
            var other = 0
            val images = imageItems.mapNotNull { item ->
                when (val data = resolve(item.id, refs, 0)) {
                    null -> { other++; null }
                    LINKED -> { linked++; null }
                    else -> toImage(item, data) ?: run { other++; null }
                }
            }.sortedBy { it.z }
            return PurScene(version, images, skippedNotes = notes, skippedLinked = linked, skippedOther = other)
        }

        fun toImage(item: RawImageItem, data: ByteArray): PurImage? {
            val (w, h) = sizeOf(data) ?: return null
            // Item coordinates are centered on the image.
            val pixelToWorld = item.transform.after(QtTransform.translate(-w / 2.0, -h / 2.0))
            val crop = item.cropPoints.takeIf { it.size >= 3 }
                ?.map { (x, y) -> Pair(x + w / 2.0, y + h / 2.0) }
                ?.let { PixelRect.bounding(it).intersect(PixelRect(0.0, 0.0, w.toDouble(), h.toDouble())) }
                ?.takeIf { it.width >= 1 && it.height >= 1 && !(it.left <= 0.5 && it.top <= 0.5 && it.right >= w - 0.5 && it.bottom >= h - 0.5) }
            return PurImage(data, w, h, pixelToWorld, crop, item.z)
        }

        /** Image bytes for item [id], following "same image as item N" records. */
        fun resolve(id: Int, refs: Map<Int, IntRange>, depth: Int): ByteArray? {
            val range = refs[id] ?: return null
            if (range.last + 1 - range.first == 4) {
                val owner = buf.getInt(range.first)
                if (owner == -1) return LINKED
                return if (depth < 32) resolve(owner, refs, depth + 1) else null
            }
            return bytes.copyOfRange(range.first, range.last + 1)
        }

        fun isItemAt(pos: Int): Boolean {
            if (pos + 12 > bytes.size) return false
            val n = buf.getInt(pos + 8)
            return (n == IMAGE_ITEM.length * 2 || n == TEXT_ITEM.length * 2) && pos + 12 + n <= bytes.size
        }

        /** Reads the item at [pos] and its children; returns the position after them. */
        fun readItem(pos: Int, parent: QtTransform): Int {
            val end = buf.getLong(pos).toInt()
            val typeLength = buf.getInt(pos + 8)
            val type = String(bytes, pos + 12, typeLength, Charsets.UTF_16BE)
            var p = pos + 12 + typeLength
            val children: Int
            val transform: QtTransform
            when (type) {
                IMAGE_ITEM -> {
                    val bruteForceLoaded = buf.getInt(p) == 0
                    if (bruteForceLoaded) p += 4
                    p = skipString(p) // source path
                    if (!bruteForceLoaded) p = skipString(p) // name
                    p += 8 // always 1.0
                    transform = parent.after(matrixAt(p)); p += 64
                    p += 8 // always 1.0
                    val id = buf.getInt(p); p += 4
                    val z = buf.getDouble(p); p += 8
                    p += 48 + 24 // transform before crop; crop x, y, scale
                    val pointCount = buf.getInt(p); p += 4
                    val points = (0 until pointCount).map {
                        Pair(buf.getDouble(p + 4), buf.getDouble(p + 12)).also { p += 20 }
                    }
                    children = buf.getInt(p + 21)
                    imageItems += RawImageItem(id, transform, z, points)
                }
                TEXT_ITEM -> {
                    p = skipString(p) // text
                    transform = parent.after(matrixAt(p)); p += 64
                    p += 8 + 4 + 8 // 1.0, id, z
                    p += 9 + 2 + 9 // foreground colour, 2 unknown bytes, background colour
                    children = buf.getInt(p + 2)
                    notes++
                }
                else -> throw PurFormatException("Unknown item type '$type'")
            }
            var next = end
            repeat(children) {
                if (!isItemAt(next)) throw PurFormatException("Missing child item")
                next = readItem(next, transform)
            }
            return next
        }

        /** QTransform as stored: m11 m12 (pad) m21 m22 (pad) dx dy. */
        fun matrixAt(p: Int) = QtTransform(
            m11 = buf.getDouble(p), m12 = buf.getDouble(p + 8),
            m21 = buf.getDouble(p + 24), m22 = buf.getDouble(p + 32),
            dx = buf.getDouble(p + 48), dy = buf.getDouble(p + 56)
        )

        fun skipString(p: Int): Int {
            val n = buf.getInt(p)
            return if (n == -1) p + 4 else p + 4 + n
        }

        fun u16(p: Int) = buf.getShort(p).toInt() and 0xffff
    }

    /** Marker for linked images, whose pixels live in a file on the PC that saved the scene. */
    private val LINKED = ByteArray(0)

    // ---- Writing ----------------------------------------------------------------------------

    /**
     * One image to write.
     *
     * @param png the image as PNG (PureRef 1.x stores only PNG)
     * @param width PNG width in pixels
     * @param height PNG height in pixels
     * @param pixelToWorld maps PNG pixel coordinates to scene coordinates
     * @param crop visible part in PNG pixels, or null for the whole image
     * @param key instances with equal keys share one copy of the image data
     * @param name shown in PureRef's image properties
     */
    class OutImage(
        val png: ByteArray,
        val width: Int,
        val height: Int,
        val pixelToWorld: QtTransform,
        val crop: PixelRect?,
        val key: Any,
        val name: String = "image"
    )

    /** Writes [images], bottom to top, as a 1.x scene. */
    fun write(images: List<OutImage>, out: OutputStream) {
        val w = Out()
        w.zeros(HEADER_SIZE)
        w.putInt(0, 8)
        w.putUtf16(4, "1.10") // 1.11 still writes "1.10"

        // Ids: in file order, grouped by image. z keeps the requested stacking order.
        val groups = LinkedHashMap<Any, MutableList<Int>>()
        images.forEachIndexed { i, image -> groups.getOrPut(image.key) { mutableListOf() } += i }
        val ids = IntArray(images.size)
        var nextId = 0
        groups.values.forEach { members -> members.forEach { ids[it] = nextId++ } }

        w.putShort(12, images.size)
        w.putShort(14, images.size)
        w.putInt(24, 12) // fixed fields every PureRef file has
        w.putInt(40, 64)
        w.putInt(108, nextId)
        val canvas = canvasRect(images)
        w.putDouble(112, canvas.left); w.putDouble(120, canvas.top)
        w.putDouble(128, canvas.width); w.putDouble(136, canvas.height)
        // View transform: identity (m11, m22, m33 = 1).
        w.putDouble(144, 1.0); w.putDouble(176, 1.0); w.putDouble(208, 1.0)

        // Image data: each PNG once, then a 4-byte "same as item N" record per further instance.
        val dataRange = HashMap<Any, IntArray>()
        for ((key, members) in groups) {
            val start = w.size
            w.bytes(images[members[0]].png)
            dataRange[key] = intArrayOf(start, w.size)
            repeat(members.size - 1) { w.int(ids[members[0]]) }
        }

        for ((_, members) in groups) for (i in members) writeImageItem(w, images[i], ids[i], z = i + 1.0)

        w.string("") // folder of the scene
        w.putLong(16, w.size.toLong())
        for ((key, members) in groups) {
            val (start, end) = dataRange.getValue(key).let { it[0] to it[1] }
            members.forEachIndexed { n, i ->
                w.int(ids[i])
                if (n == 0) { w.long(start.toLong()); w.long(end.toLong()) }
                else { val at = end + (n - 1) * 4; w.long(at.toLong()); w.long(at + 4L) }
            }
        }

        val md5 = MessageDigest.getInstance("MD5").digest(w.toByteArray().copyOfRange(108, w.size))
        w.putUtf16(44, md5.joinToString("") { "%02x".format(it) })
        w.writeTo(out)
    }

    private fun writeImageItem(w: Out, image: OutImage, id: Int, z: Double) {
        val start = w.size
        w.long(0) // end offset, patched below
        w.int(IMAGE_ITEM.length * 2); w.utf16(IMAGE_ITEM)
        // A non-empty source keeps readers from mistaking it for the "brute force loaded" marker.
        w.string("DroidRef/${image.name}")
        w.string(image.name)
        w.double(1.0)
        // Item coordinates are centered on the image.
        writeMatrix(w, image.pixelToWorld.after(QtTransform.translate(image.width / 2.0, image.height / 2.0)))
        w.double(1.0)
        w.int(id)
        w.double(z)

        val cx = image.width / 2.0
        val cy = image.height / 2.0
        val crop = image.crop ?: PixelRect(0.0, 0.0, image.width.toDouble(), image.height.toDouble())
        val l = crop.left - cx
        val t = crop.top - cy
        val r = crop.right - cx
        val b = crop.bottom - cy
        writeMatrix(w, QtTransform.IDENTITY, withTranslation = false) // transform before crop
        w.double(l); w.double(t); w.double(1.0) // crop position and scale
        val points = listOf(l to t, r to t, r to b, l to b, l to t)
        w.int(points.size)
        points.forEachIndexed { n, (x, y) -> w.int(if (n == 0) 0 else 1); w.double(x); w.double(y) }
        w.double(0.0); w.int(1); w.byte(0); w.long(-1) // constant in every known file
        w.int(0) // children
        w.putLong(start, w.size.toLong())
    }

    private fun writeMatrix(w: Out, m: QtTransform, withTranslation: Boolean = true) {
        w.double(m.m11); w.double(m.m12); w.double(0.0)
        w.double(m.m21); w.double(m.m22); w.double(0.0)
        if (withTranslation) { w.double(m.dx); w.double(m.dy) }
    }

    /** Scene rectangle (x, y, width, height) around all images, with a margin. */
    private fun canvasRect(images: List<OutImage>): PixelRect {
        if (images.isEmpty()) return PixelRect(-1000.0, -1000.0, 1000.0, 1000.0)
        val corners = images.flatMap { im ->
            val c = im.crop ?: PixelRect(0.0, 0.0, im.width.toDouble(), im.height.toDouble())
            listOf(c.left to c.top, c.right to c.top, c.right to c.bottom, c.left to c.bottom)
                .map { (x, y) -> im.pixelToWorld.map(x, y) }
        }
        val r = PixelRect.bounding(corners)
        return PixelRect(r.left - 50, r.top - 50, r.right + 50, r.bottom + 50)
    }

    private class Out {
        private val stream = object : ByteArrayOutputStream(1 shl 20) {
            fun array(): ByteArray = buf
        }
        private val scratch = ByteBuffer.allocate(8)
        val size get() = stream.size()

        fun bytes(b: ByteArray) = stream.write(b)
        fun zeros(n: Int) = stream.write(ByteArray(n))
        fun byte(v: Int) = stream.write(v)
        fun int(v: Int) { scratch.clear(); scratch.putInt(v); stream.write(scratch.array(), 0, 4) }
        fun long(v: Long) { scratch.clear(); scratch.putLong(v); stream.write(scratch.array(), 0, 8) }
        fun double(v: Double) = long(java.lang.Double.doubleToRawLongBits(v))
        fun utf16(s: String) = bytes(s.toByteArray(Charsets.UTF_16BE))
        fun string(s: String) { val b = s.toByteArray(Charsets.UTF_16BE); int(b.size); bytes(b) }

        private fun at(p: Int) = ByteBuffer.wrap(stream.array(), 0, stream.size())
        fun putShort(p: Int, v: Int) { at(p).putShort(p, v.toShort()) }
        fun putInt(p: Int, v: Int) { at(p).putInt(p, v) }
        fun putLong(p: Int, v: Long) { at(p).putLong(p, v) }
        fun putDouble(p: Int, v: Double) { at(p).putDouble(p, v) }
        fun putUtf16(p: Int, s: String) = s.toByteArray(Charsets.UTF_16BE).copyInto(stream.array(), p)

        fun toByteArray(): ByteArray = stream.toByteArray()
        fun writeTo(out: OutputStream) = stream.writeTo(out)
    }
}
