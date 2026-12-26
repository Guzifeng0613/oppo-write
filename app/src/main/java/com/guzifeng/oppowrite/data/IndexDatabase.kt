package com.guzifeng.oppowrite.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.PointF
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地持久化存储（Room 等价的原生 SQLiteOpenHelper 实现，零注解处理器，构建快）。
 * 所有荧光索引、多格式批注、页面手写笔画、翻译缓存都落在这里，重启不丢。
 */
class IndexDatabase private constructor(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "oppo_write.db"
        private const val DB_VERSION = 1

        @Volatile
        private var INSTANCE: IndexDatabase? = null

        fun get(context: Context): IndexDatabase =
            INSTANCE ?: synchronized(this) { INSTANCE ?: IndexDatabase(context).also { INSTANCE = it } }

        fun encodeQuads(quads: List<RectF>): String {
            val arr = JSONArray()
            quads.forEach { q -> arr.put(JSONArray().put(q.left.toDouble()).put(q.top.toDouble()).put(q.right.toDouble()).put(q.bottom.toDouble())) }
            return arr.toString()
        }

        fun decodeQuads(json: String): List<RectF> {
            val arr = JSONArray(json)
            val out = ArrayList<RectF>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.getJSONArray(i)
                out.add(RectF(r.getDouble(0).toFloat(), r.getDouble(1).toFloat(), r.getDouble(2).toFloat(), r.getDouble(3).toFloat()))
            }
            return out
        }

        fun encodeStrokes(strokes: List<InkStroke>): String {
            val arr = JSONArray()
            strokes.forEach { s ->
                val o = JSONObject()
                o.put("c", s.color)
                o.put("w", s.widthPt.toDouble())
                o.put("n", s.isNormalized)
                o.put("ar", s.refAspect.toDouble())
                val pa = JSONArray()
                s.points.forEach { p -> pa.put(JSONArray().put(p.x.toDouble()).put(p.y.toDouble())) }
                o.put("pts", pa)
                arr.put(o)
            }
            return arr.toString()
        }

        fun decodeStrokes(json: String): List<InkStroke> {
            if (json.isBlank()) return emptyList()
            val arr = JSONArray(json)
            val out = ArrayList<InkStroke>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pa = o.getJSONArray("pts")
                val pts = ArrayList<PointF>(pa.length())
                for (j in 0 until pa.length()) {
                    val p = pa.getJSONArray(j)
                    pts.add(PointF(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()))
                }
                out.add(InkStroke(o.getInt("c"), o.getDouble("w").toFloat(), pts, o.optBoolean("n", false), o.optDouble("ar", 0.0).toFloat()))
            }
            return out
        }

        private fun decodeStringList(json: String): List<String> {
            val arr = JSONArray(json)
            return (0 until arr.length()).map { arr.getString(it) }
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // 开启 WAL 预写日志：后台线程写索引/笔画时不阻塞其它后台查询，彻底避免 SQLite 锁竞争拖慢页面
        try { db.enableWriteAheadLogging() } catch (_: Throwable) {}
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE documents (
                doc_hash TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                file_path TEXT NOT NULL,
                page_count INTEGER NOT NULL,
                last_page INTEGER NOT NULL DEFAULT 0,
                last_scale REAL NOT NULL DEFAULT 1.0,
                updated_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE ink_index (
                index_id TEXT PRIMARY KEY,
                doc_hash TEXT NOT NULL,
                seq_no INTEGER NOT NULL,
                page_index INTEGER NOT NULL,
                color INTEGER NOT NULL,
                quads_json TEXT NOT NULL,
                char_start INTEGER NOT NULL,
                char_end INTEGER NOT NULL,
                text_hash TEXT NOT NULL,
                quoted_text TEXT NOT NULL,
                prefix_text TEXT NOT NULL,
                suffix_text TEXT NOT NULL,
                note_text TEXT NOT NULL,
                note_rich TEXT NOT NULL,
                note_md TEXT NOT NULL,
                images_json TEXT NOT NULL,
                ink_json TEXT NOT NULL,
                last_format TEXT NOT NULL,
                modified_at INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_index_doc ON ink_index(doc_hash)")
        db.execSQL("""
            CREATE TABLE page_ink (
                doc_hash TEXT NOT NULL,
                page_index INTEGER NOT NULL,
                ink_json TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(doc_hash, page_index)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE translation_cache (
                cache_key TEXT PRIMARY KEY,
                src_text TEXT NOT NULL,
                dst_text TEXT NOT NULL,
                engine TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 首版保留升级空实现
    }

    fun upsertDoc(doc: PdfDocInfo) {
        val cv = ContentValues().apply {
            put("doc_hash", doc.docHash)
            put("title", doc.title)
            put("file_path", doc.filePath)
            put("page_count", doc.pageCount)
            put("last_page", doc.lastPage)
            put("last_scale", doc.lastScale)
            put("updated_at", doc.updatedAt)
        }
        writableDatabase.insertWithOnConflict("documents", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listDocs(): List<PdfDocInfo> {
        val out = ArrayList<PdfDocInfo>()
        readableDatabase.rawQuery("SELECT doc_hash, title, file_path, page_count, last_page, last_scale, updated_at FROM documents ORDER BY updated_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out.add(PdfDocInfo(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getInt(4), c.getFloat(5), c.getLong(6)))
            }
        }
        return out
    }

    fun getDoc(docHash: String): PdfDocInfo? {
        readableDatabase.rawQuery("SELECT doc_hash, title, file_path, page_count, last_page, last_scale, updated_at FROM documents WHERE doc_hash = ?", arrayOf(docHash)).use { c ->
            return if (c.moveToFirst()) PdfDocInfo(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getInt(4), c.getFloat(5), c.getLong(6)) else null
        }
    }

    fun updateDocPosition(docHash: String, lastPage: Int, scale: Float) {
        val cv = ContentValues().apply {
            put("last_page", lastPage)
            put("last_scale", scale)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update("documents", cv, "doc_hash = ?", arrayOf(docHash))
    }

    fun deleteDoc(docHash: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("ink_index", "doc_hash = ?", arrayOf(docHash))
            db.delete("page_ink", "doc_hash = ?", arrayOf(docHash))
            db.delete("documents", "doc_hash = ?", arrayOf(docHash))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun nextSeqNo(docHash: String): Int {
        readableDatabase.rawQuery("SELECT COALESCE(MAX(seq_no), 0) + 1 FROM ink_index WHERE doc_hash = ?", arrayOf(docHash)).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 1
        }
    }

    fun upsertIndex(item: InkIndex) {
        val cv = ContentValues().apply {
            put("index_id", item.indexId)
            put("doc_hash", item.docHash)
            put("seq_no", item.seqNo)
            put("page_index", item.pageIndex)
            put("color", item.color)
            put("quads_json", encodeQuads(item.quads))
            put("char_start", item.charStart)
            put("char_end", item.charEnd)
            put("text_hash", item.textHash)
            put("quoted_text", item.quotedText)
            put("prefix_text", item.prefix)
            put("suffix_text", item.suffix)
            put("note_text", item.noteText)
            put("note_rich", item.noteRichHtml)
            put("note_md", item.noteMarkdown)
            put("images_json", JSONArray(item.imagePaths).toString())
            put("ink_json", encodeStrokes(item.inkStrokes))
            put("last_format", item.lastFormat.key)
            put("modified_at", System.currentTimeMillis())
        }
        item.modifiedAt = cv.getAsLong("modified_at") ?: System.currentTimeMillis()
        writableDatabase.insertWithOnConflict("ink_index", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteIndex(indexId: String) {
        writableDatabase.delete("ink_index", "index_id = ?", arrayOf(indexId))
    }

    fun getIndexes(docHash: String): MutableList<InkIndex> {
        val out = ArrayList<InkIndex>()
        readableDatabase.rawQuery("SELECT * FROM ink_index WHERE doc_hash = ?", arrayOf(docHash)).use { c ->
            while (c.moveToNext()) {
                out.add(InkIndex(
                    indexId = c.getString(c.getColumnIndexOrThrow("index_id")),
                    docHash = c.getString(c.getColumnIndexOrThrow("doc_hash")),
                    seqNo = c.getInt(c.getColumnIndexOrThrow("seq_no")),
                    pageIndex = c.getInt(c.getColumnIndexOrThrow("page_index")),
                    color = c.getInt(c.getColumnIndexOrThrow("color")),
                    quads = decodeQuads(c.getString(c.getColumnIndexOrThrow("quads_json"))),
                    charStart = c.getInt(c.getColumnIndexOrThrow("char_start")),
                    charEnd = c.getInt(c.getColumnIndexOrThrow("char_end")),
                    textHash = c.getString(c.getColumnIndexOrThrow("text_hash")),
                    quotedText = c.getString(c.getColumnIndexOrThrow("quoted_text")),
                    prefix = c.getString(c.getColumnIndexOrThrow("prefix_text")),
                    suffix = c.getString(c.getColumnIndexOrThrow("suffix_text")),
                    noteText = c.getString(c.getColumnIndexOrThrow("note_text")),
                    noteRichHtml = c.getString(c.getColumnIndexOrThrow("note_rich")),
                    noteMarkdown = c.getString(c.getColumnIndexOrThrow("note_md")),
                    imagePaths = decodeStringList(c.getString(c.getColumnIndexOrThrow("images_json"))).toMutableList(),
                    inkStrokes = decodeStrokes(c.getString(c.getColumnIndexOrThrow("ink_json"))).toMutableList(),
                    lastFormat = NoteFormat.fromKey(c.getString(c.getColumnIndexOrThrow("last_format"))),
                    modifiedAt = c.getLong(c.getColumnIndexOrThrow("modified_at"))
                ))
            }
        }
        return out.sortedWith(compareBy<InkIndex> { it.pageIndex }.thenBy { it.quads.firstOrNull()?.top ?: 0f }).toMutableList()
    }

    fun getPageInk(docHash: String, pageIndex: Int): MutableList<InkStroke> {
        readableDatabase.rawQuery("SELECT ink_json FROM page_ink WHERE doc_hash = ? AND page_index = ?", arrayOf(docHash, pageIndex.toString())).use { c ->
            return if (c.moveToFirst()) decodeStrokes(c.getString(0)).toMutableList() else ArrayList()
        }
    }

    fun savePageInk(docHash: String, pageIndex: Int, strokes: List<InkStroke>) {
        val cv = ContentValues().apply {
            put("doc_hash", docHash)
            put("page_index", pageIndex)
            put("ink_json", encodeStrokes(strokes))
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("page_ink", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** 读取最近的机器翻译缓存句对（原文, 译文, engine），供 Qwen-MT tm_list 上下文记忆参考 */
    fun getRecentTranslations(limit: Int = 80): List<Triple<String, String, String>> {
        val out = ArrayList<Triple<String, String, String>>()
        val c = readableDatabase.rawQuery(
            "SELECT src_text, dst_text, engine FROM translation_cache ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        )
        c.use {
            while (it.moveToNext()) {
                out.add(Triple(it.getString(0) ?: "", it.getString(1) ?: "", it.getString(2) ?: ""))
            }
        }
        return out
    }

    fun getCachedTranslation(key: String): String? {
        readableDatabase.rawQuery("SELECT dst_text FROM translation_cache WHERE cache_key = ?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun putCachedTranslation(key: String, src: String, dst: String, engine: String) {
        val cv = ContentValues().apply {
            put("cache_key", key)
            put("src_text", src)
            put("dst_text", dst)
            put("engine", engine)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("translation_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
}
