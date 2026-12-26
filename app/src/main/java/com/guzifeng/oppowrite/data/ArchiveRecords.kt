package com.guzifeng.oppowrite.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Versioned logical rows, independent of the SQLite file format, journal and device paths. */
internal object ArchiveRecords {
    private val tables = mapOf(
        "folders" to "id parent name",
        "documents" to "doc_hash title file_path page_count last_page last_scale zoom_factor offset_pt folder_id updated_at metadata_json added_at",
        "memberships" to "doc_hash folder_id",
        "related" to "first_hash second_hash",
        "ink_index" to "index_id doc_hash seq_no page_index color quads_json char_start char_end text_hash quoted_text prefix_text suffix_text note_text note_rich note_md images_json ink_json last_format modified_at",
        "page_ink" to "doc_hash page_index ink_json updated_at",
        "trash" to "kind item_id doc_hash label payload deleted_at",
        "saved_searches" to "name query tags_json folder_id",
        "term_pairs" to "doc_hash pairs_json"
    ).mapValues { it.value.split(' ').toTypedArray() }
    private val integer = setOf("id", "parent", "page_count", "last_page", "folder_id", "updated_at", "added_at",
        "seq_no", "page_index", "color", "char_start", "char_end", "modified_at", "deleted_at")
    private val real = setOf("last_scale", "zoom_factor", "offset_pt")
    private const val MAX_ROW = 4 * 1024 * 1024

    private fun remapFiles(table: String, row: JSONObject, path: (String, String?) -> String) {
        when (table) {
            "documents" -> {
                val file = row.getString("file_path")
                if (row.getInt("page_count") == 0) require(file.isEmpty())
                else row.put("file_path", path(file, "papers/" + row.getString("doc_hash") + ".pdf"))
                val metadata = PaperMetadata.decode(row.getString("metadata_json"))
                if (metadata.attachments.isNotEmpty()) {
                    val assets = metadata.attachments.map { asset ->
                        require(asset.digest.matches(Regex("[0-9a-f]{64}")))
                        asset.copy(path = path(asset.path, "attachments/" + asset.digest + ".bin"))
                    }
                    row.put("metadata_json", metadata.copy(attachments = assets).encode())
                }
            }
            "ink_index" -> {
                val images = JSONArray(row.getString("images_json")).strings().map { path(it, null) }
                row.put("images_json", JSONArray(images).toString())
            }
            "trash" -> if (row.getString("kind") == TrashKind.IMAGE.name) {
                val payload = JSONObject(row.getString("payload"))
                payload.put("path", path(payload.getString("path"), null))
                row.put("payload", payload.toString())
            }
        }
    }

    fun write(db: SQLiteDatabase, rows: File, files: MutableMap<String, File>): JSONObject {
        val counts = JSONObject()
        val images = mutableMapOf<String, String>()
        rows.bufferedWriter().use { writer ->
            db.transaction {
                for ((table, columns) in tables) {
                    query(table, columns, null, null, null, null, null).use { c ->
                        counts.put(table, c.count)
                        while (c.moveToNext()) {
                            val row = JSONObject().put("table", table)
                            columns.forEachIndexed { i, key ->
                                when (c.getType(i)) {
                                    Cursor.FIELD_TYPE_INTEGER -> row.put(key, c.getLong(i))
                                    Cursor.FIELD_TYPE_FLOAT -> row.put(key, c.getDouble(i))
                                    else -> row.put(key, c.getString(i))
                                }
                            }
                            remapFiles(table, row) { original, destination ->
                                val name = destination
                                    ?: images.getOrPut(original) { "images/${images.size + 1}.jpg" }
                                files[name] = File(original)
                                name
                            }
                            val line = row.toString()
                            require(line.length <= MAX_ROW) { "单条记录过大，请拆分过长的笔记" }
                            writer.append(line).append('\n')
                        }
                    }
                }
            }
        }
        return counts
    }

    /** Bound the line before allocating a whole JSON string, including for a malformed backup. */
    private fun readRows(file: File, consume: (JSONObject) -> Unit) {
        val line = StringBuilder()
        val buffer = CharArray(8192)
        file.bufferedReader().use { reader ->
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                var start = 0
                for (i in 0 until count) if (buffer[i] == '\n') {
                    line.appendRange(buffer, start, i)
                    require(line.length <= MAX_ROW)
                    consume(JSONObject(line.toString()))
                    line.setLength(0)
                    start = i + 1
                }
                line.appendRange(buffer, start, count)
                require(line.length <= MAX_ROW)
            }
        }
        require(line.isEmpty()) { "文库记录不完整" }
    }

    fun replace(db: SQLiteDatabase, rows: File, files: Map<String, File>, counts: JSONObject): Set<String> =
        db.transaction {
            val prior = libraryFiles()
            val used = mutableSetOf<String>()
            tables.keys.forEach { delete(it, null, null) }
            delete("document_cache", null, null)
            delete("translation_cache", null, null)
            val actual = tables.keys.associateWith { 0 }.toMutableMap()
            readRows(rows) { row ->
                val table = row.getString("table")
                val columns = requireNotNull(tables[table]) { "未知的文库记录" }
                require(row.length() == columns.size + 1)
                remapFiles(table, row) { path, destination ->
                    require(if (destination == null) path.startsWith("images/") else path == destination)
                    used.add(path)
                    files.getValue(path).absolutePath
                }
                val values = ContentValues()
                for (column in columns) {
                    val value = row.get(column)
                    when (column) {
                        in integer -> {
                            require(value is Int || value is Long)
                            values.put(column, (value as Number).toLong())
                        }
                        in real -> {
                            require(value is Number && value.toFloat().isFinite())
                            values.put(column, value.toDouble())
                        }
                        else -> {
                            require(value is String)
                            values.put(column, value)
                        }
                    }
                }
                validateRow(table, row)
                insertOrThrow(table, null, values)
                actual[table] = actual.getValue(table) + 1
            }
            require(used == files.keys && actual.all { (key, value) -> counts.getInt(key) == value }) { "备份内容缺失" }
            validateLinks(this)
            prior - libraryFiles()
        }

    private fun validateRow(table: String, row: JSONObject) {
        when (table) {
            "documents" -> {
                require(row.getString("title").isNotBlank())
                val pages = row.getLong("page_count")
                require(pages in 0..Int.MAX_VALUE.toLong())
                require(row.getLong("last_page") in 0 until pages.coerceAtLeast(1))
                if (pages == 0L) require(row.getString("file_path").isEmpty() &&
                    PaperMetadata.decode(row.getString("metadata_json")).zoteroIds.isNotEmpty())
                require(row.getDouble("last_scale") > 0 && row.getDouble("zoom_factor") > 0)
                PaperMetadata.decode(row.getString("metadata_json"))
            }
            "folders" -> {
                val id = row.getLong("id")
                require(id in 1 until Long.MAX_VALUE && row.getString("name").isNotBlank())
                require(row.getLong("parent") >= 0 || row.getLong("parent") == -id)
            }
            "saved_searches" -> JSONArray(row.getString("tags_json")).strings()
            "ink_index", "page_ink" -> {
                if (table == "ink_index") {
                    require(NoteFormat.entries.any { it.key == row.getString("last_format") })
                    IndexDatabase.decodeQuads(row.getString("quads_json")).forEach {
                        require(it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite())
                    }
                }
                IndexDatabase.decodeStrokes(row.getString("ink_json")).forEach { stroke ->
                    require(stroke.widthPt.isFinite() && stroke.refAspect.isFinite())
                    require(stroke.points.all { it.x.isFinite() && it.y.isFinite() })
                }
            }
            "term_pairs" -> {
                val pairs = JSONArray(row.getString("pairs_json"))
                for (i in 0 until pairs.length()) {
                    val pair = pairs.getJSONObject(i)
                    require(pair.get("s") is String && pair.get("t") is String)
                }
            }
            "trash" -> {
                val data = JSONObject(row.getString("payload"))
                when (TrashKind.valueOf(row.getString("kind"))) {
                    TrashKind.SEARCH -> {
                        data.getLong("folder")
                        data.getString("query")
                        data.getJSONArray("tags").strings()
                    }
                    TrashKind.FOLDER -> {
                        data.getLong("parent")
                        val children = data.getJSONArray("children")
                        for (i in 0 until children.length()) {
                            children.getJSONObject(i).getLong("id")
                            children.getJSONObject(i).getString("name")
                        }
                        val moved = data.getJSONArray("moved")
                        for (i in 0 until moved.length()) {
                            val movement = moved.getJSONObject(i)
                            movement.getString("hash")
                            for (key in listOf("before", "after")) {
                                val ids = movement.getJSONArray(key)
                                for (j in 0 until ids.length()) ids.getLong(j)
                            }
                        }
                    }
                    TrashKind.IMAGE -> data.getString("index")
                    else -> Unit
                }
            }
        }
    }

    private fun validateLinks(db: SQLiteDatabase) {
        fun checkEmpty(query: String) {
            db.rawQuery("$query LIMIT 1", null).use { require(!it.moveToFirst()) { "备份内的文库关联已损坏" } }
        }
        val papers = "(SELECT doc_hash FROM documents)"
        val folders = "(SELECT id FROM folders WHERE parent >= 0)"
        checkEmpty("SELECT 1 FROM documents WHERE folder_id != 0 AND folder_id NOT IN $folders")
        checkEmpty("SELECT 1 FROM memberships WHERE doc_hash NOT IN $papers OR folder_id NOT IN $folders")
        checkEmpty("SELECT 1 FROM related WHERE first_hash NOT IN $papers OR second_hash NOT IN $papers")
        checkEmpty("SELECT 1 FROM term_pairs WHERE doc_hash != '' AND doc_hash NOT IN $papers")
        checkEmpty("SELECT 1 FROM saved_searches WHERE folder_id > 0 AND folder_id NOT IN $folders")
        for (table in listOf("ink_index", "page_ink")) {
            checkEmpty("""SELECT 1 FROM $table a LEFT JOIN documents d ON a.doc_hash=d.doc_hash
                WHERE d.doc_hash IS NULL OR a.page_index < 0 OR a.page_index >= ${if (table == "ink_index") "MAX(d.page_count,1)" else "d.page_count"}""")
        }
        checkEmpty("SELECT 1 FROM trash WHERE kind='PAPER' AND (doc_hash!=item_id OR doc_hash NOT IN $papers)")
        checkEmpty("""SELECT 1 FROM trash t WHERE kind='NOTE' AND NOT EXISTS
            (SELECT 1 FROM ink_index i WHERE i.index_id=t.item_id AND i.doc_hash=t.doc_hash)""")
        db.rawQuery("SELECT doc_hash,payload FROM trash WHERE kind='IMAGE'", null).use { c ->
            while (c.moveToNext()) {
                val index = JSONObject(c.getString(1)).getString("index")
                db.rawQuery("SELECT 1 FROM ink_index WHERE doc_hash=? AND index_id=?", arrayOf(c.getString(0), index))
                    .use { require(it.moveToFirst()) }
            }
        }
        checkEmpty("""SELECT 1 FROM folders WHERE parent<0 AND CAST(id AS TEXT) NOT IN
            (SELECT item_id FROM trash WHERE kind='FOLDER')""")
        checkEmpty("""SELECT 1 FROM trash WHERE kind='FOLDER' AND item_id NOT IN
            (SELECT CAST(id AS TEXT) FROM folders WHERE parent<0)""")
        // UNION visits each folder at most once. Any cycle or missing parent is unreachable.
        checkEmpty("""WITH RECURSIVE visible(id) AS (
            SELECT id FROM folders WHERE parent=0 UNION SELECT f.id FROM folders f JOIN visible v ON f.parent=v.id
            ) SELECT 1 FROM folders WHERE parent>=0 AND id NOT IN (SELECT id FROM visible)""")
    }
}
