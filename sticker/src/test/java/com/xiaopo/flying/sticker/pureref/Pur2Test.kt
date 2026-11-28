package com.xiaopo.flying.sticker.pureref

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.sql.DriverManager

/** JDBC-backed [Pur2.Database], standing in for Android's SQLiteDatabase in tests. */
class JdbcDatabase(file: File) : Pur2.Database, AutoCloseable {
    private val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")

    override fun query(sql: String): List<Map<String, Any?>> = connection.createStatement().use { st ->
        st.executeQuery(sql).use { rs ->
            val meta = rs.metaData
            val rows = ArrayList<Map<String, Any?>>()
            while (rs.next()) {
                rows += (1..meta.columnCount).associate { i ->
                    meta.getColumnLabel(i) to when (val v = rs.getObject(i)) {
                        is Int -> v.toLong()
                        else -> v
                    }
                }
            }
            rows
        }
    }

    override fun close() = connection.close()
}

class Pur2Test {
    private fun variant(type: Int, name: String?, payload: ByteBuffer.() -> Unit): ByteArray {
        val buf = ByteBuffer.allocate(512)
        buf.putInt(type); buf.put(0)
        if (name != null) { val n = (name + "\u0000").toByteArray(); buf.putInt(n.size); buf.put(n) }
        buf.payload()
        return buf.array().copyOf(buf.position())
    }

    @Test
    fun decodesTransform() {
        val bytes = variant(80, null) { listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 100.0, 200.0, 1.0).forEach { putDouble(it) } }
        assertEquals(QtTransform.translate(100.0, 200.0), Pur2.decodeTransform(bytes))
    }

    @Test
    fun decodesPainterPath() {
        val bytes = variant(1024, "QPainterPath") {
            putInt(3)
            listOf(0 to (1.0 to 2.0), 1 to (3.0 to 4.0), 1 to (5.0 to 6.0)).forEach { (t, p) ->
                putInt(t); putDouble(p.first); putDouble(p.second)
            }
            putInt(0); putInt(0)
        }
        assertEquals(listOf(1.0 to 2.0, 3.0 to 4.0, 5.0 to 6.0), Pur2.decodePath(bytes))
    }

    @Test
    fun latin1CellsRoundTripThroughUtf8() {
        val raw = ByteArray(256) { it.toByte() }
        val asText = String(CharArray(256) { it.toChar() })
        assertEquals(raw.toList(), Pur2.utf8ToLatin1(asText.toByteArray(Charsets.UTF_8)).toList())
    }
}

/**
 * Parses real PureRef files when PUR_FIXTURES points at a folder with v1/ and v2/ subfolders.
 * The files aren't in the repo (their sources have no license); without them this is skipped.
 */
class PureRefFixturesTest {
    private val root = System.getProperty("pur.fixtures")?.let(::File)

    private fun summary(scene: PurScene) = buildString {
        append("version=${scene.formatVersion} images=${scene.images.size} notes=${scene.skippedNotes} ")
        append("linked=${scene.skippedLinked} other=${scene.skippedOther}\n")
        scene.images.forEach { im ->
            val t = im.pixelToWorld
            append("  ${im.width}x${im.height} z=${im.z} bytes=${im.data.size} ")
            append("t=[%.3f %.3f %.3f %.3f | %.1f %.1f] ".format(t.m11, t.m12, t.m21, t.m22, t.dx, t.dy))
            append("crop=${im.crop}\n")
        }
    }

    @Test
    fun readsRealFiles() {
        assumeTrue("PUR_FIXTURES not set", root != null && root.isDirectory)
        val report = StringBuilder()
        File(root, "v1").listFiles { f -> f.extension == "pur" }!!.sorted().forEach { f ->
            val scene = PurLegacy.read(f.readBytes())
            report.append("${f.name}: ").append(summary(scene))
        }
        val tmp = File.createTempFile("pur2", ".db").apply { deleteOnExit() }
        File(root, "v2").listFiles { f -> f.extension == "pur" }!!.sorted().forEach { f ->
            val bytes = f.readBytes()
            tmp.writeBytes(Pur2.extractDatabase(bytes))
            val scene = JdbcDatabase(tmp).use { Pur2.read(it, PureRefFiles.formatVersion(bytes)!!) }
            assertNotNull(scene)
            report.append("${f.name}: ").append(summary(scene))
        }
        File(root, "report.txt").writeText(report.toString())
    }
}
