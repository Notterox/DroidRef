package com.xiaopo.flying.sticker

import androidx.lifecycle.MutableLiveData

/** A change on the board that can be taken back and done again. */
interface BoardCommand {
    fun undo()
    fun redo()
}

/** Undo/redo history, capped at [limit] steps. Commands are pushed after they've been done. */
class UndoStack(private val limit: Int = 100) {
    private val done = ArrayDeque<BoardCommand>()
    private val undone = ArrayDeque<BoardCommand>()

    val canUndo = MutableLiveData(false)
    val canRedo = MutableLiveData(false)

    /** Goes up on every change, undo and redo, so "unsaved changes" = revision != the saved one. */
    val revision = MutableLiveData(0)

    fun push(command: BoardCommand) {
        done.addLast(command)
        if (done.size > limit) done.removeFirst()
        undone.clear()
        update()
    }

    fun undo(): Boolean {
        val c = done.removeLastOrNull() ?: return false
        c.undo()
        undone.addLast(c)
        update()
        return true
    }

    fun redo(): Boolean {
        val c = undone.removeLastOrNull() ?: return false
        c.redo()
        done.addLast(c)
        update()
        return true
    }

    fun clear() {
        done.clear()
        undone.clear()
        update()
    }

    private fun update() {
        revision.value = (revision.value ?: 0) + 1
        canUndo.value = done.isNotEmpty()
        canRedo.value = undone.isNotEmpty()
    }
}
