package com.guzifeng.oppowrite.ink

import com.guzifeng.oppowrite.data.InkStroke

/** One completed pen or eraser gesture is one operation. Committed strokes are never mutated. */
internal class InkHistory(private val limit: Int = 64) {
    data class State(val page: Int, val strokes: List<InkStroke>)
    private data class Change(val before: State, val after: State)

    private val undo = ArrayDeque<Change>()
    private val redo = ArrayDeque<Change>()
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun record(page: Int, before: List<InkStroke>, after: List<InkStroke>) {
        if (before.size == after.size && before.indices.all { before[it] === after[it] }) return
        undo.addLast(Change(State(page, before.toList()), State(page, after.toList())))
        if (undo.size > limit) undo.removeFirst()
        redo.clear()
    }

    fun undo(): State? {
        val change = undo.removeLastOrNull() ?: return null
        redo.addLast(change)
        return change.before
    }

    fun redo(): State? {
        val change = redo.removeLastOrNull() ?: return null
        undo.addLast(change)
        return change.after
    }

    fun reset() {
        undo.clear()
        redo.clear()
    }
}
