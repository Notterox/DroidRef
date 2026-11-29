package xyz.ruin.droidref

import android.content.Context
import android.graphics.Bitmap
import com.xiaopo.flying.sticker.StickerViewSerializer
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The boards shown on the Boards screen. They live in app-private storage, so no storage
 * permission is needed: for each board, `<id>.ref` (the board), `<id>.json` (name, last change,
 * image count) and `<id>.png` (thumbnail). Files are written to a temporary name and then
 * renamed, so a board is never left half-written. Not thread-safe: callers serialise access.
 */
class BoardLibrary(context: Context) {
    val dir = File(context.filesDir, "boards")

    data class Entry(val id: String, val name: String, val updated: Long, val images: Int)

    fun boardFile(id: String) = File(dir, "$id.ref")
    fun thumbFile(id: String) = File(dir, "$id.png")
    private fun metaFile(id: String) = File(dir, "$id.json")

    fun newId(): String = UUID.randomUUID().toString()

    /** Every board, most recently changed first. */
    fun list(): List<Entry> {
        val files = dir.listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.mapNotNull { readMeta(it.nameWithoutExtension) }
            .filter { boardFile(it.id).exists() }
            .sortedByDescending { it.updated }
    }

    fun get(id: String): Entry? = readMeta(id)?.takeIf { boardFile(id).exists() }

    private fun readMeta(id: String): Entry? = try {
        val json = JSONObject(metaFile(id).readText())
        Entry(id, json.optString("name", "Untitled board"), json.optLong("updated"), json.optInt("images"))
    } catch (e: Exception) {
        Timber.w(e, "Unreadable board info %s", id)
        null
    }

    private fun writeMeta(entry: Entry) {
        val json = JSONObject()
            .put("name", entry.name)
            .put("updated", entry.updated)
            .put("images", entry.images)
        atomically(metaFile(entry.id)) { it.writeText(json.toString()) }
    }

    /** Saves [board] as board [id], with its thumbnail if given. */
    fun save(id: String, name: String, board: StickerViewSerializer.Board, images: Int, thumb: Bitmap?) {
        dir.mkdirs()
        atomically(boardFile(id)) { StickerViewSerializer().write(board, it) }
        if (thumb != null) atomically(thumbFile(id)) { f -> f.outputStream().buffered().use { thumb.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        writeMeta(Entry(id, name, System.currentTimeMillis(), images))
    }

    fun rename(id: String, name: String) {
        val entry = readMeta(id) ?: return
        writeMeta(entry.copy(name = name))
    }

    /** Copies board [id]; returns the copy's id. */
    fun duplicate(id: String): String? {
        val entry = get(id) ?: return null
        val copy = newId()
        boardFile(id).copyTo(boardFile(copy))
        if (thumbFile(id).exists()) thumbFile(id).copyTo(thumbFile(copy))
        writeMeta(Entry(copy, uniqueName("${entry.name} copy"), System.currentTimeMillis(), entry.images))
        return copy
    }

    fun delete(id: String) {
        listOf(boardFile(id), thumbFile(id), metaFile(id)).forEach { it.delete() }
    }

    /** [base], or "[base] 2", "[base] 3"… if a board already has that name. */
    fun uniqueName(base: String): String {
        val taken = list().map { it.name.lowercase() }.toSet()
        if (base.lowercase() !in taken) return base
        var n = 2
        while ("$base $n".lowercase() in taken) n++
        return "$base $n"
    }

    private fun atomically(target: File, write: (File) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        write(tmp)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Couldn't replace $target")
        }
    }
}
