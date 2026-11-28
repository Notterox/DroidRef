package com.xiaopo.flying.sticker.pureref

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * PureRef 2.x scenes (version strings "2.0" - "2.2"), read-only.
 *
 * A 2.x file is an SQLite database whose first H bytes were replaced by a PureRef header and
 * appended at the end: `file = header(H) + db[H:N] + db[0:H]`. Qt values (transforms, paths) are
 * stored in TEXT cells as QVariant streams, each byte mapped to the code point U+0000..U+00FF.
 */
object Pur2 {
    /** The scene's SQLite database, reassembled from a 2.x file. */
    fun extractDatabase(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream(bytes.size).also { writeDatabase(bytes, it) }.toByteArray()

    /** Writes the scene's SQLite database, reassembled from a 2.x file, to [out]. */
    fun writeDatabase(bytes: ByteArray, out: OutputStream) {
        val version = PureRefFiles.formatVersion(bytes) ?: throw PurFormatException("Not a PureRef file")
        if (!PureRefFiles.isVersion2(version)) throw PurFormatException("PureRef $version file, not 2.x")
        if (version.substringBefore('.') != "2") throw PurFormatException("PureRef $version files aren't supported yet")
        val headerLength: Int
        val n: Int
        try {
            val buf = ByteBuffer.wrap(bytes)
            var p = 4 + buf.getInt(0) // format version
            p += 4 // reserved
            val dbLength = buf.getLong(p); p += 8
            p = skipQString(buf, p) // application version
            p = skipQString(buf, p) // checksum
            if (version != "2.0") p = skipQString(buf, p) // thumbnail (QByteArray, same framing)
            headerLength = p
            if (dbLength <= headerLength || dbLength + headerLength != bytes.size.toLong()) {
                throw PurFormatException("File is damaged or truncated")
            }
            n = dbLength.toInt()
        } catch (e: IndexOutOfBoundsException) {
            throw PurFormatException("File is damaged or truncated", e)
        }
        // The database's first bytes were displaced to the end of the file.
        if (String(bytes, n, min(15, headerLength), Charsets.US_ASCII) != "SQLite format 3".take(headerLength)) {
            throw PurFormatException("File is damaged")
        }
        out.write(bytes, n, headerLength)
        out.write(bytes, headerLength, n - headerLength)
    }

    private fun skipQString(buf: ByteBuffer, p: Int): Int {
        val n = buf.getInt(p)
        return if (n == -1) p + 4 else p + 4 + n
    }

    /** Minimal read access to the scene database, so the same code runs on Android and JVM. */
    interface Database {
        /** Rows of [sql]; values are Long, Double, String, ByteArray or null. */
        fun query(sql: String): List<Map<String, Any?>>
    }

    /** Builds the scene from its database. */
    fun read(db: Database, formatVersion: String = "2.x"): PurScene {
        val items = db.query("SELECT id, parent, CAST(transform AS BLOB) AS transform, z FROM items")
            .associateBy { (it["id"] as Number).toInt() }
        val notes = count(db, "items_notes")
        val drawings = count(db, "items_drawings")

        // World transform of an item: its transform applied after its ancestors'.
        val world = HashMap<Int, QtTransform>()
        fun worldOf(id: Int, depth: Int = 0): QtTransform = world.getOrPut(id) {
            val row = items[id] ?: return@getOrPut QtTransform.IDENTITY
            val local = (row["transform"] as? ByteArray)?.let { decodeTransform(utf8ToLatin1(it)) } ?: QtTransform.IDENTITY
            val parent = (row["parent"] as? Number)?.toInt() ?: -1
            if (parent < 0 || parent == id || depth > 64) local else worldOf(parent, depth + 1).after(local)
        }

        val resources = HashMap<Int, Map<String, Any?>>()
        db.query("SELECT id, source_type, data, width, height FROM images").forEach {
            resources[(it["id"] as Number).toInt()] = it
        }

        var linked = 0
        var other = drawings
        val images = ArrayList<PurImage>()
        val rows = db.query(
            "SELECT id, image, CAST(image_transform AS BLOB) AS image_transform, " +
                "CAST(image_bounds AS BLOB) AS image_bounds FROM items_images"
        )
        for (row in rows) {
            val id = (row["id"] as Number).toInt()
            val resource = resources[(row["image"] as? Number)?.toInt() ?: -1]
            val data = resource?.get("data") as? ByteArray
            if (resource == null || data == null || data.isEmpty()) {
                if (resource != null && (resource["source_type"] as? Number)?.toInt() == 2) linked++ else other++
                continue
            }
            val width = (resource["width"] as? Number)?.toInt() ?: 0
            val height = (resource["height"] as? Number)?.toInt() ?: 0
            if (width <= 0 || height <= 0) { other++; continue }

            // Pixels -> item coordinates -> scene.
            val imageTransform = (row["image_transform"] as? ByteArray)?.let { decodeTransform(utf8ToLatin1(it)) }
                ?: QtTransform.translate(-width / 2.0, -height / 2.0)
            val pixelToWorld = worldOf(id).after(imageTransform)

            // The clip path is in item coordinates; take its bounding box in pixels.
            val crop = (row["image_bounds"] as? ByteArray)?.let { decodePath(utf8ToLatin1(it)) }
                ?.takeIf { it.size >= 3 }
                ?.let { points ->
                    val toPixels = imageTransform.inverse()
                    PixelRect.bounding(points.map { (x, y) -> toPixels.map(x, y) })
                        .intersect(PixelRect(0.0, 0.0, width.toDouble(), height.toDouble()))
                }
                ?.takeIf { it.width >= 1 && it.height >= 1 && !(it.left <= 0.5 && it.top <= 0.5 && it.right >= width - 0.5 && it.bottom >= height - 0.5) }

            val z = (items[id]?.get("z") as? Number)?.toDouble() ?: 0.0
            images += PurImage(data, width, height, pixelToWorld, crop, z)
        }
        return PurScene(formatVersion, images.sortedBy { it.z }, skippedNotes = notes, skippedLinked = linked, skippedOther = other)
    }

    private fun count(db: Database, table: String) = try {
        (db.query("SELECT COUNT(*) AS n FROM $table").firstOrNull()?.get("n") as? Number)?.toInt() ?: 0
    } catch (e: Exception) {
        0 // Table missing in this file version.
    }

    /**
     * Qt-value cells are TEXT whose characters stand for bytes (U+0000..U+00FF). Read as UTF-8
     * bytes via `CAST(... AS BLOB)`, they decode back to those characters.
     */
    fun utf8ToLatin1(utf8: ByteArray): ByteArray {
        val text = String(utf8, Charsets.UTF_8)
        return ByteArray(text.length) { text[it].code.toByte() }
    }

    /** A QVariant holding a QTransform (type 80: nine doubles, m11 .. m33). */
    fun decodeTransform(variant: ByteArray): QtTransform? {
        val buf = ByteBuffer.wrap(variant)
        if (variant.size < 5 + 9 * 8 || buf.getInt(0) != 80) return null
        val v = DoubleArray(9) { buf.getDouble(5 + it * 8) }
        // m13/m23 are 0 and m33 is 1 for the affine transforms PureRef uses.
        return QtTransform(m11 = v[0], m12 = v[1], m21 = v[3], m22 = v[4], dx = v[6], dy = v[7])
    }

    /**
     * A QVariant holding a QPainterPath (user type 1024 named "QPainterPath"): its points, in
     * order. Curve control points are included, which is fine for a bounding box.
     */
    fun decodePath(variant: ByteArray): List<Pair<Double, Double>>? {
        val buf = ByteBuffer.wrap(variant)
        if (variant.size < 9 || buf.getInt(0) != 1024) return null
        var p = 5
        val nameLength = buf.getInt(p); p += 4
        if (nameLength < 0 || p + nameLength > variant.size) return null
        val name = String(variant, p, nameLength, Charsets.US_ASCII).trimEnd('\u0000')
        if (name != "QPainterPath") return null
        p += nameLength
        val count = buf.getInt(p); p += 4
        if (count < 0 || p + count * 20L > variant.size) return null
        return (0 until count).map { Pair(buf.getDouble(p + 4), buf.getDouble(p + 12)).also { p += 20 } }
    }
}
