package com.guzifeng.oppowrite.data

internal enum class PaperOrder(val label: String) {
    RECENT("最近阅读"), ADDED("最近添加"), TITLE("标题"), AUTHOR("作者"), DATE("出版日期"), NOTES("批注数")
}

/** Derived once per library revision, never computed per row or on a search keystroke. */
internal class LibraryCatalog(val data: LibraryData) {
    val tree = FolderTree(data.folders)
    val entries = tree.entries.associateBy { it.folder.id }
    val branchIds = data.folders.map { it.parent }.toSet()
    val documents = data.documents.associateBy { it.docHash }
    val counts = mutableMapOf<Long, Int>()
    val tags = sortedMapOf<String, Int>(String.CASE_INSENSITIVE_ORDER)
    private val fields = mutableMapOf<String, String>()

    init {
        for (doc in data.documents) {
            val folders = mutableSetOf<Long>()
            if (doc.collections.isEmpty()) folders.add(0)
            for (folder in doc.collections) {
                var id = folder
                while (id > 0 && folders.add(id)) id = entries[id]?.folder?.parent ?: 0L
            }
            folders.forEach { counts[it] = counts.getOrDefault(it, 0) + 1 }
            val labels = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
            for (path in doc.metadata.tags) {
                var label = ""
                for (part in path.split('/')) {
                    label = if (label.isEmpty()) part else "$label/$part"
                    labels.add(label)
                }
            }
            labels.forEach { tags[it] = (tags[it] ?: 0) + 1 }
            fields[doc.docHash] = (listOf(doc.title) + doc.metadata.fields.values + doc.metadata.tags).joinToString("\n")
        }
    }

    fun search(folder: Long, labels: Set<String>, query: String, textHits: Set<String>, order: PaperOrder): List<PdfDocInfo> {
        val filtered = tree.select(folder, data.documents).filter { doc ->
            labels.all(doc.metadata::matchesTag) && (query.isBlank() || doc.docHash in textHits ||
                fields.getValue(doc.docHash).contains(query, ignoreCase = true))
        }
        return when (order) {
            PaperOrder.RECENT -> filtered
            PaperOrder.ADDED -> filtered.sortedByDescending { it.addedAt }
            PaperOrder.TITLE -> filtered.sortedBy { it.title.lowercase() }
            PaperOrder.AUTHOR -> filtered.sortedWith(compareBy({ it.metadata[PaperField.AUTHOR].isBlank() },
                { it.metadata[PaperField.AUTHOR].lowercase() }))
            PaperOrder.DATE -> filtered.sortedByDescending { it.metadata[PaperField.DATE] }
            PaperOrder.NOTES -> filtered.sortedByDescending { data.notes[it.docHash] ?: 0 }
        }
    }

    companion object {
        const val ALL = -1L
        const val TRASH = -2L
        fun empty() = LibraryCatalog(LibraryData(emptyList(), emptyList(), emptyList(), emptyMap(), emptyList()))
    }
}
