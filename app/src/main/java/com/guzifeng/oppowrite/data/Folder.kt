package com.guzifeng.oppowrite.data

data class Folder(val id: Long, val parent: Long, val name: String)

sealed interface LibraryEdit {
    data class Name(val id: Long?, val parent: Long, val name: String) : LibraryEdit
    data class Move(val hash: String, val folder: Long) : LibraryEdit
    data class Collections(val hash: String, val ids: List<Long>) : LibraryEdit
    data class Details(val hash: String, val title: String, val metadata: PaperMetadata) : LibraryEdit
    data class Relate(val hash: String, val other: String, val connected: Boolean) : LibraryEdit
    data class Reparent(val id: Long, val parent: Long) : LibraryEdit
    data class Delete(val id: Long, val promoteChildren: Boolean = false) : LibraryEdit
}

/** Zero is unfiled. Negative one is the virtual list of every paper. */
internal class FolderTree(folders: List<Folder>) {
    data class Entry(val folder: Folder, val level: Int, val path: String)
    private val children = folders.groupBy { it.parent }
    val entries = buildList {
        val stack = ArrayDeque<Entry>()
        fun append(parent: Long, depth: Int, prefix: String) {
            children[parent].orEmpty().asReversed().forEach {
                stack.addLast(Entry(it, depth, prefix + it.name))
            }
        }
        append(0, 0, "")
        while (stack.isNotEmpty()) {
            val entry = stack.removeLast()
            add(entry)
            append(entry.folder.id, entry.level + 1, entry.path + " / ")
        }
    }

    fun select(id: Long, docs: List<PdfDocInfo>): List<PdfDocInfo> {
        if (id == -1L) return docs
        val included = mutableSetOf(id)
        if (id > 0) entries.forEach { if (it.folder.parent in included) included.add(it.folder.id) }
        return docs.filter { doc ->
            if (id == 0L) doc.collections.isEmpty() else doc.collections.any { it in included }
        }
    }
}
