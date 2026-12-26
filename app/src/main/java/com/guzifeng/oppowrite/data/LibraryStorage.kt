package com.guzifeng.oppowrite.data

import android.content.ContentValues
import android.content.Context
import org.json.JSONObject
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray

internal fun SQLiteDatabase.createLibrarySchema(context: Context) {
    execSQL("ALTER TABLE documents ADD COLUMN metadata_json TEXT NOT NULL DEFAULT '{}'")
    execSQL("ALTER TABLE documents ADD COLUMN added_at INTEGER NOT NULL DEFAULT 0")
    execSQL("UPDATE documents SET added_at=updated_at")
    // folder_id remains the primary collection for v1/v2 readers and for unfiled items.
    execSQL("""CREATE TABLE memberships(doc_hash TEXT NOT NULL, folder_id INTEGER NOT NULL,
        PRIMARY KEY(doc_hash, folder_id))""")
    execSQL("""CREATE TABLE related(first_hash TEXT NOT NULL, second_hash TEXT NOT NULL,
        PRIMARY KEY(first_hash, second_hash), CHECK(first_hash < second_hash))""")
    execSQL("CREATE INDEX idx_related_reverse ON related(second_hash)")
    execSQL("""CREATE TABLE trash(kind TEXT NOT NULL, item_id TEXT NOT NULL, doc_hash TEXT NOT NULL,
        label TEXT NOT NULL, payload TEXT NOT NULL, deleted_at INTEGER NOT NULL, PRIMARY KEY(kind,item_id))""")
    execSQL("CREATE INDEX idx_trash_document ON trash(doc_hash)")
    execSQL("""CREATE TABLE saved_searches(name TEXT COLLATE NOCASE PRIMARY KEY, query TEXT NOT NULL,
        tags_json TEXT NOT NULL, folder_id INTEGER NOT NULL)""")
    // The empty key is the user's glossary. Other keys identify per-paper translation memories.
    execSQL("CREATE TABLE term_pairs(doc_hash TEXT PRIMARY KEY, pairs_json TEXT NOT NULL)")
    fun legacy(file: String, key: String) = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        .getString(key, null)
    val glossary = runCatching { JSONArray(legacy("qwen_mt_terms", "custom_terms_json") ?: "[]") }.getOrNull()
    if (glossary != null && glossary.length() > 0) savePairs("", glossary)
    val memory = runCatching { JSONObject(legacy("qwen_mt_doc_memory", "memory_json") ?: "{}") }.getOrNull()
    memory?.keys()?.forEach { hash -> memory.optJSONArray(hash)?.let { savePairs(hash, it) } }
    // Rebuilt from a PDF on demand. Not part of the portable archive.
    execSQL("""CREATE TABLE document_cache(doc_hash TEXT NOT NULL, cache_key TEXT NOT NULL, value TEXT NOT NULL,
        PRIMARY KEY(doc_hash,cache_key))""")
}

internal fun SQLiteDatabase.savePairs(hash: String, pairs: JSONArray) {
    if (hash.isEmpty()) {
        execSQL("INSERT OR REPLACE INTO term_pairs VALUES('',?)", arrayOf(pairs.toString()))
    } else {
        execSQL("""INSERT OR REPLACE INTO term_pairs(doc_hash,pairs_json)
            SELECT doc_hash,? FROM documents WHERE doc_hash=?""", arrayOf(pairs.toString(), hash))
    }
}

internal fun IndexDatabase.termPairs(hash: String): List<Pair<String, String>> = buildList {
    readableDatabase.rawQuery("SELECT pairs_json FROM term_pairs WHERE doc_hash=?", arrayOf(hash)).use { c ->
        if (c.moveToFirst()) {
            val pairs = JSONArray(c.getString(0))
            for (i in 0 until pairs.length()) {
                val obj = pairs.optJSONObject(i) ?: continue
                val s = obj.optString("s").trim()
                val t = obj.optString("t").trim()
                if (s.isNotEmpty() && t.isNotEmpty()) add(s to t)
            }
        }
    }
}

internal inline fun <T> SQLiteDatabase.transaction(block: SQLiteDatabase.() -> T): T {
    beginTransactionNonExclusive()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

internal fun JSONArray.strings() = List(length()) { getString(it) }

internal fun IndexDatabase.readDocuments(hash: String? = null, includeTrash: Boolean = false): List<PdfDocInfo> {
    val db = readableDatabase
    val args = hash?.let { arrayOf(it) }
    val memberships = mutableMapOf<String, MutableSet<Long>>()
    val relations = mutableMapOf<String, MutableSet<String>>()
    db.query("memberships", arrayOf("doc_hash", "folder_id"), hash?.let { "doc_hash=?" }, args,
        null, null, "folder_id").use { c ->
        while (c.moveToNext()) memberships.getOrPut(c.getString(0)) { linkedSetOf() }.add(c.getLong(1))
    }
    db.query("related", arrayOf("first_hash", "second_hash"), hash?.let { "first_hash=? OR second_hash=?" },
        hash?.let { arrayOf(it, it) }, null, null, null).use { c ->
        while (c.moveToNext()) {
            val a = c.getString(0)
            val b = c.getString(1)
            relations.getOrPut(a) { mutableSetOf() }.add(b)
            relations.getOrPut(b) { mutableSetOf() }.add(a)
        }
    }
    val conditions = buildList {
        if (hash != null) add("doc_hash=?")
        if (!includeTrash) add("doc_hash NOT IN (SELECT item_id FROM trash WHERE kind='PAPER')")
    }.joinToString(" AND ")
    return buildList {
        db.query("documents", arrayOf("doc_hash", "title", "file_path", "page_count", "last_page", "last_scale",
            "updated_at", "zoom_factor", "offset_pt", "folder_id", "metadata_json", "added_at"),
            conditions.ifEmpty { null }, args, null, null, "updated_at DESC, title").use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0)
                add(PdfDocInfo(key, c.getString(1), c.getString(2), c.getInt(3), c.getInt(4),
                    c.getFloat(5), c.getLong(6), c.getFloat(7), c.getFloat(8), c.getLong(9),
                    PaperMetadata.decode(c.getString(10)), memberships[key].orEmpty(), relations[key].orEmpty(), c.getLong(11)))
            }
        }
    }
}

internal fun IndexDatabase.libraryData(): LibraryData {
    val counts = mutableMapOf<String, Int>()
    readableDatabase.rawQuery("""SELECT doc_hash,COUNT(*) FROM ink_index
        WHERE index_id NOT IN (SELECT item_id FROM trash WHERE kind='NOTE') GROUP BY doc_hash""", null).use { c ->
        while (c.moveToNext()) counts[c.getString(0)] = c.getInt(1)
    }
    val searches = buildList {
        readableDatabase.rawQuery("SELECT name,query,tags_json,folder_id FROM saved_searches ORDER BY name", null).use { c ->
            while (c.moveToNext()) add(SavedSearch(c.getString(0), c.getString(1), JSONArray(c.getString(2)).strings(), c.getLong(3)))
        }
    }
    return LibraryData(listDocs(), folders(), trashItems(), counts, searches)
}

internal fun IndexDatabase.saveSearch(search: SavedSearch) {
    require(search.name.isNotBlank()) { "请输入搜索名称" }
    require(search.query.isNotBlank() || search.tags.isNotEmpty()) { "请先输入关键词或选择标签" }
    writableDatabase.insertOrThrow("saved_searches", null, ContentValues().apply {
        put("name", search.name.trim())
        put("query", search.query.trim())
        put("tags_json", JSONArray(search.tags).toString())
        put("folder_id", search.folder)
    })
}

internal fun IndexDatabase.cached(hash: String, key: String): String? =
    readableDatabase.rawQuery("SELECT value FROM document_cache WHERE doc_hash=? AND cache_key=?", arrayOf(hash, key))
        .use { if (it.moveToFirst()) it.getString(0) else null }

internal fun IndexDatabase.cache(hash: String, key: String, value: String) {
    writableDatabase.execSQL("""INSERT OR REPLACE INTO document_cache(doc_hash,cache_key,value)
        SELECT doc_hash,?,? FROM documents WHERE doc_hash=?""", arrayOf(key, value, hash))
}

/** SQL scans are requested explicitly and never run on the UI thread. */
internal fun IndexDatabase.searchContents(query: String): Set<String> = buildSet {
    if (query.isBlank()) return@buildSet
    readableDatabase.rawQuery("""SELECT doc_hash FROM ink_index WHERE index_id NOT IN
        (SELECT item_id FROM trash WHERE kind='NOTE') AND
        instr(lower(quoted_text || ' ' || note_text || ' ' || note_md || ' ' || note_rich),lower(?))>0
        UNION SELECT doc_hash FROM document_cache WHERE cache_key LIKE 'text:%' AND instr(lower(value),lower(?))>0""",
        arrayOf(query, query)).use { c -> while (c.moveToNext()) add(c.getString(0)) }
}

internal fun SQLiteDatabase.setCollections(hash: String, folders: List<Long>) {
    val ids = folders.filter { it > 0 }.distinct()
    check(update("documents", ContentValues().apply { put("folder_id", ids.firstOrNull() ?: 0L) },
        "doc_hash=?", arrayOf(hash)) == 1) { "文献已变更" }
    delete("memberships", "doc_hash=?", arrayOf(hash))
    ids.drop(1).forEach { execSQL("INSERT INTO memberships VALUES(?,?)", arrayOf<Any>(hash, it)) }
}

internal fun IndexDatabase.applyLibraryEdit(edit: LibraryEdit) {
    writableDatabase.transaction {
        val folders = folders()
        fun checkParent(id: Long) = require(id == 0L || folders.any { it.id == id }) { "目录已变更" }
        fun checkName(id: Long?, parent: Long, name: String) {
            require(name.isNotBlank()) { "请输入目录名称" }
            require(name.length <= 120) { "目录名称最多 120 字" }
            checkParent(parent)
            require(folders.none { it.id != id && it.parent == parent && it.name.equals(name, true) }) {
                "同级目录名称重复"
            }
        }
        when (edit) {
            is LibraryEdit.Name -> {
                val name = edit.name.trim()
                checkName(edit.id, edit.parent, name)
                val values = ContentValues().apply { put("name", name) }
                if (edit.id == null) {
                    values.put("parent", edit.parent)
                    insertOrThrow("folders", null, values)
                } else {
                    check(update("folders", values, "id=? AND parent=?", arrayOf(edit.id.toString(), edit.parent.toString())) == 1) { "目录已变更" }
                }
            }
            is LibraryEdit.Reparent -> {
                val folder = folders.single { it.id == edit.id }
                checkName(folder.id, edit.parent, folder.name)
                val parents = folders.associate { it.id to it.parent }
                var parent = edit.parent
                while (parent > 0) {
                    require(parent != folder.id) { "不能移动到自身或子目录" }
                    parent = parents.getValue(parent)
                }
                execSQL("UPDATE folders SET parent=? WHERE id=?", arrayOf(edit.parent, folder.id))
            }
            is LibraryEdit.Move -> {
                checkParent(edit.folder)
                setCollections(edit.hash, listOf(edit.folder))
            }
            is LibraryEdit.Collections -> {
                edit.ids.forEach(::checkParent)
                setCollections(edit.hash, edit.ids)
            }
            is LibraryEdit.Details -> {
                require(edit.title.isNotBlank()) { "请输入文献标题" }
                // An editor may have opened before a file import completed. Only the
                // visible bibliography and reference options belong to that form.
                val current = requireNotNull(getDoc(edit.hash)) { "文献已变更" }.metadata
                val updated = current.copy(fields = edit.metadata.fields, tags = edit.metadata.tags,
                    reference = edit.metadata.reference, extracted = current.extracted || edit.metadata.extracted)
                val values = ContentValues().apply {
                    put("metadata_json", updated.encode())
                    put("title", edit.title.trim())
                }
                check(update("documents", values, "doc_hash=?", arrayOf(edit.hash)) == 1) { "文献已变更" }
            }
            is LibraryEdit.Relate -> {
                require(edit.hash != edit.other) { "不能关联自身" }
                val pair = arrayOf(minOf(edit.hash, edit.other), maxOf(edit.hash, edit.other))
                if (edit.connected) {
                    require(getDoc(edit.hash) != null && getDoc(edit.other) != null) { "文献已变更" }
                    execSQL("INSERT OR IGNORE INTO related VALUES(?,?)", pair)
                } else delete("related", "first_hash=? AND second_hash=?", pair)
            }
            is LibraryEdit.Delete -> {
                val folder = folders.single { it.id == edit.id }
                require(edit.promoteChildren || folders.none { it.parent == folder.id }) { "请先整理子目录" }
                recycleFolder(folder, folders.filter { it.parent == folder.id })
            }
        }
    }
}
