package com.guzifeng.oppowrite.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private fun SQLiteDatabase.recycle(
    kind: TrashKind, key: String, label: String, hash: String = "", payload: JSONObject = JSONObject()
) {
    insertOrThrow("trash", null, ContentValues().apply {
        put("kind", kind.name)
        put("item_id", key)
        put("doc_hash", hash)
        put("label", label)
        put("payload", payload.toString())
        put("deleted_at", System.currentTimeMillis())
    })
}

internal fun IndexDatabase.trashItems(): List<TrashItem> = buildList {
    readableDatabase.rawQuery("SELECT kind,item_id,doc_hash,label,deleted_at FROM trash ORDER BY deleted_at DESC", null)
        .use { c -> while (c.moveToNext()) add(TrashItem(TrashKind.valueOf(c.getString(0)), c.getString(1),
            c.getString(2), c.getString(3), c.getLong(4))) }
}

internal fun IndexDatabase.isTrashed(hash: String) = readableDatabase.rawQuery(
    "SELECT 1 FROM trash WHERE kind='PAPER' AND item_id=?", arrayOf(hash)
).use { it.moveToFirst() }

internal fun IndexDatabase.trashDocument(hash: String) {
    writableDatabase.transaction {
        val doc = getDoc(hash) ?: return@transaction
        recycle(TrashKind.PAPER, hash, doc.title, hash)
    }
}

internal fun IndexDatabase.trashNote(id: String) {
    writableDatabase.transaction {
        rawQuery("SELECT doc_hash,quoted_text,page_index FROM ink_index WHERE index_id=?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) {
                val title = "第 ${c.getInt(2) + 1} 页 · ${c.getString(1).take(90)}"
                recycle(TrashKind.NOTE, id, title, c.getString(0))
            }
        }
    }
}

internal fun IndexDatabase.trashSearch(search: SavedSearch) {
    writableDatabase.transaction {
        check(delete("saved_searches", "name=?", arrayOf(search.name)) == 1)
        recycle(TrashKind.SEARCH, UUID.randomUUID().toString(), search.name, payload = JSONObject()
            .put("query", search.query).put("tags", JSONArray(search.tags)).put("folder", search.folder))
    }
}

internal fun SQLiteDatabase.saveRemovedImages(item: InkIndex) {
    rawQuery("SELECT images_json FROM ink_index WHERE index_id=?", arrayOf(item.indexId)).use { c ->
        if (!c.moveToFirst()) return
        val before = JSONArray(c.getString(0)).strings()
        (before - item.imagePaths.toSet()).forEach { path ->
            recycle(TrashKind.IMAGE, UUID.randomUUID().toString(), "第 ${item.pageIndex + 1} 页 · ${item.quotedText.take(80)}",
                item.docHash, JSONObject().put("index", item.indexId).put("path", path))
        }
    }
}

private fun SQLiteDatabase.availableName(parent: Long, name: String): String {
    var value = name
    var suffix = 2
    while (rawQuery("SELECT 1 FROM folders WHERE parent=? AND name=?", arrayOf(parent.toString(), value)).use { it.moveToFirst() }) {
        value = name.take(110) + " (${suffix++})"
    }
    return value
}

private fun SQLiteDatabase.placeFolder(id: Long, parent: Long, name: String) {
    execSQL("UPDATE folders SET parent=?,name=? WHERE id=?", arrayOf<Any>(parent, availableName(parent, name), id))
}

private fun PdfDocInfo.membershipsInOrder() = (listOf(folderId) + otherFolders.sorted()).filter { it > 0 }

/** Hidden folders keep their ID in a private negative parent slot. No file or child is discarded. */
internal fun IndexDatabase.recycleFolder(folder: Folder, children: List<Folder>) {
    val db = writableDatabase
    val moved = JSONArray()
    val promoted = JSONArray()
    db.execSQL("UPDATE folders SET parent=-id WHERE id=?", arrayOf(folder.id))
    readDocuments(includeTrash = true).filter { folder.id in it.collections }.forEach { doc ->
        val before = doc.membershipsInOrder()
        val after = before.map { if (it == folder.id) folder.parent else it }.filter { it > 0 }.distinct()
        db.setCollections(doc.docHash, after)
        moved.put(JSONObject().put("hash", doc.docHash).put("before", JSONArray(before)).put("after", JSONArray(after)))
    }
    children.forEach { child ->
        db.placeFolder(child.id, folder.parent, child.name)
        promoted.put(JSONObject().put("id", child.id).put("name", child.name))
    }
    db.execSQL("UPDATE saved_searches SET folder_id=? WHERE folder_id=?", arrayOf(
        if (folder.parent == 0L) -1L else folder.parent, folder.id))
    db.recycle(TrashKind.FOLDER, folder.id.toString(), folder.name, payload = JSONObject()
        .put("parent", folder.parent).put("moved", moved).put("children", promoted))
}

private fun IndexDatabase.restoreFolder(item: TrashItem, payload: JSONObject) {
    val db = writableDatabase
    val folderId = item.id.toLong()
    val active = folders().associateBy { it.id }
    val parent = payload.getLong("parent").takeIf { it in active } ?: 0L
    db.placeFolder(folderId, parent, item.label)
    val children = payload.getJSONArray("children")
    for (i in 0 until children.length()) {
        val child = children.getJSONObject(i)
        val id = child.getLong("id")
        if (active[id]?.parent == parent) db.placeFolder(id, folderId, child.getString("name"))
    }
    // Never undo a manual move made after deletion.
    val moved = payload.getJSONArray("moved")
    val docs = readDocuments(includeTrash = true).associateBy { it.docHash }
    for (i in 0 until moved.length()) {
        val row = moved.getJSONObject(i)
        val doc = docs[row.getString("hash")] ?: continue
        fun ids(key: String) = row.getJSONArray(key).let { a -> List(a.length()) { a.getLong(it) } }
        if (doc.collections == ids("after").toSet()) {
            db.setCollections(doc.docHash, ids("before").filter { it == folderId || it in active })
        }
    }
}

private fun SQLiteDatabase.payload(item: TrashItem): JSONObject =
    rawQuery("SELECT payload FROM trash WHERE kind=? AND item_id=?", arrayOf(item.kind.name, item.id)).use {
        check(it.moveToFirst()) { "回收站已更新" }
        JSONObject(it.getString(0))
    }

internal fun IndexDatabase.restoreItem(item: TrashItem) {
    writableDatabase.transaction {
        val data = payload(item)
        when (item.kind) {
            TrashKind.FOLDER -> restoreFolder(item, data)
            TrashKind.SEARCH -> {
                val parent = data.getLong("folder").takeIf { it <= 0 || folders().any { f -> f.id == it } } ?: -1L
                saveSearch(SavedSearch(item.label, data.getString("query"), data.getJSONArray("tags").strings(), parent))
            }
            TrashKind.IMAGE -> {
                val indexId = data.getString("index")
                val images = rawQuery("SELECT images_json FROM ink_index WHERE index_id=?", arrayOf(indexId)).use {
                    check(it.moveToFirst()) { "原批注已不存在" }
                    JSONArray(it.getString(0)).strings()
                }
                execSQL("UPDATE ink_index SET images_json=? WHERE index_id=?",
                    arrayOf(JSONArray((images + data.getString("path")).distinct()).toString(), indexId))
                delete("trash", "kind='NOTE' AND item_id=?", arrayOf(indexId))
            }
            TrashKind.NOTE, TrashKind.PAPER -> Unit
        }
        if (item.document.isNotBlank()) delete("trash", "kind='PAPER' AND item_id=?", arrayOf(item.document))
        delete("trash", "kind=? AND item_id=?", arrayOf(item.kind.name, item.id))
    }
}

/** Enumerate only files owned by this library. Never remove content at a user-selected URI. */
internal fun SQLiteDatabase.libraryFiles(): Set<String> = buildSet {
    rawQuery("SELECT file_path,metadata_json FROM documents", null).use { c ->
        while (c.moveToNext()) {
            c.getString(0).takeIf { it.isNotEmpty() }?.let { add(it) }
            PaperMetadata.decode(c.getString(1)).attachments.forEach { add(it.path) }
        }
    }
    rawQuery("SELECT images_json FROM ink_index", null).use { c ->
        while (c.moveToNext()) addAll(JSONArray(c.getString(0)).strings())
    }
    rawQuery("SELECT payload FROM trash WHERE kind='IMAGE'", null).use { c ->
        while (c.moveToNext()) add(JSONObject(c.getString(0)).getString("path"))
    }
}

internal fun Context.removeOrphans(paths: Set<String>) {
    val allowed = listOf("imported_pdfs", "note_images", "demo", "attachments").map { File(filesDir, it).canonicalFile }
    paths.forEach { path ->
        runCatching {
            val file = File(path).canonicalFile
            if (file.parentFile?.let { it in allowed } == true && file.isFile) file.delete()
        }
    }
}

internal fun IndexDatabase.purgeItems(context: Context, items: List<TrashItem>) {
    val obsolete = writableDatabase.transaction {
        val before = libraryFiles()
        val removed = mutableSetOf<String>()
        items.sortedBy { it.kind != TrashKind.PAPER }.forEach { item ->
            if (item.document in removed) return@forEach
            val count = delete("trash", "kind=? AND item_id=?", arrayOf(item.kind.name, item.id))
            if (count == 0) return@forEach
            val args = arrayOf(item.id)
            when (item.kind) {
                TrashKind.PAPER -> {
                    removed.add(item.id)
                    listOf("documents", "memberships", "ink_index", "page_ink", "document_cache", "term_pairs", "trash")
                        .forEach { delete(it, "doc_hash=?", args) }
                    delete("related", "first_hash=? OR second_hash=?", arrayOf(item.id, item.id))
                }
                TrashKind.NOTE -> {
                    delete("ink_index", "index_id=?", args)
                    val imageIds = buildList {
                        rawQuery("SELECT item_id,payload FROM trash WHERE kind='IMAGE' AND doc_hash=?", arrayOf(item.document)).use { c ->
                            while (c.moveToNext()) if (JSONObject(c.getString(1)).getString("index") == item.id) add(c.getString(0))
                        }
                    }
                    imageIds.forEach { delete("trash", "kind='IMAGE' AND item_id=?", arrayOf(it)) }
                }
                TrashKind.FOLDER -> delete("folders", "id=? AND parent<0", args)
                else -> Unit
            }
        }
        before - libraryFiles()
    }
    context.removeOrphans(obsolete)
}
