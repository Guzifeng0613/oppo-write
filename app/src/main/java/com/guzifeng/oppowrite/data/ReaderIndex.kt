package com.guzifeng.oppowrite.data

import com.guzifeng.oppowrite.pdf.Chapter
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.inferChapters
import com.guzifeng.oppowrite.pdf.readOutline
import org.json.JSONArray
import java.util.BitSet

/** Persistent page text and an outline cache keyed by the PDF content hash, never by its display name. */
internal class ReaderIndex private constructor(
    private val db: IndexDatabase, private val hash: String, val bookmarks: List<Chapter>?,
    val inferred: Map<Int, List<Chapter>>, private val textPages: BitSet
) {
    companion object {
        private const val OUTLINE = "outline:1"
        private const val HEADING = "heading:1:"
        private const val TEXT = "text:"

        private fun decode(raw: String, count: Int): List<Chapter>? = runCatching {
            val data = JSONArray(raw)
            List(data.length()) { i ->
                val row = data.getJSONArray(i)
                Chapter(row.getString(0), row.getInt(1), row.getInt(2), row.getDouble(3).toFloat()).also {
                    require(it.page in 0 until count && it.depth >= 0 && it.offsetPt.isFinite())
                }
            }
        }.getOrNull()

        private fun encode(items: List<Chapter>) = JSONArray().apply {
            for (entry in items) put(JSONArray().put(entry.title).put(entry.page).put(entry.depth).put(entry.offsetPt.toDouble()))
        }.toString()

        fun cachedText(db: IndexDatabase, hash: String, page: Int) =
            runCatching { db.cached(hash, "$TEXT$page") }.getOrNull().orEmpty()

        fun load(db: IndexDatabase, hash: String, count: Int): ReaderIndex {
            val pages = BitSet(count)
            val inferred = mutableMapOf<Int, List<Chapter>>()
            var bookmarks: List<Chapter>? = null
            // Never move the full text of a book into a CursorWindow to decide which pages to index.
            db.readableDatabase.rawQuery("""SELECT cache_key, CASE WHEN cache_key LIKE 'text:%'
                THEN NULL ELSE value END FROM document_cache WHERE doc_hash=? AND
                (cache_key=? OR cache_key LIKE ? OR cache_key LIKE ?)""",
                arrayOf(hash, OUTLINE, "$HEADING%", "$TEXT%")).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    if (key == OUTLINE) {
                        bookmarks = decode(cursor.getString(1), count)
                        continue
                    }
                    val page = key.substringAfterLast(':').toIntOrNull() ?: continue
                    if (page !in 0 until count) continue
                    if (key.startsWith(TEXT)) pages.set(page)
                    if (key.startsWith(HEADING)) decode(cursor.getString(1), count)?.let { inferred[page] = it }
                }
            }
            return ReaderIndex(db, hash, bookmarks, inferred, pages)
        }
    }

    fun hasText(page: Int) = textPages[page]
    fun markText(page: Int) { textPages.set(page) }

    /** An empty list means the file really has no bookmarks. A null cache entry has not been inspected. */
    fun outline(doc: PdfDoc): List<Chapter> {
        if (bookmarks != null) return bookmarks
        val items = doc.readOutline()
        runCatching {
            val value = encode(items)
            if (value.toByteArray().size <= 1_500_000) db.cache(hash, OUTLINE, value)
        }
        return items
    }

    fun index(page: Int, model: PageTextModel, saveText: Boolean, detectHeadings: Boolean): List<Chapter> {
        val items = if (detectHeadings) inferChapters(page, model) else emptyList()
        // A cache write failure (e.g. a full disk) must never prevent reading or selecting words.
        runCatching {
            db.writableDatabase.transaction {
                if (saveText && model.text.length <= 300_000) db.cache(hash, "$TEXT$page", model.text)
                if (detectHeadings) db.cache(hash, "$HEADING$page", encode(items))
            }
        }
        return items
    }
}
