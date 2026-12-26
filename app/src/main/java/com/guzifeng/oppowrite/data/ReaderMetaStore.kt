package com.guzifeng.oppowrite.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 阅读器扩展元数据存储（书签、自定义标签、条目-标签关联）。
 * 独立于 SQLite 主库，采用 SharedPreferences JSON 持久化（小数据量，apply() 磁盘异步写不阻塞主线程），
 * 无需 SQLite 版本迁移，老用户覆盖安装数据零风险。
 */
class ReaderMetaStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val lock = Any()
    private val bookmarksCache = HashMap<String, List<DocBookmark>>()
    private val tagsCache = HashMap<String, List<NoteTag>>()
    private val tagMapCache = HashMap<String, Map<String, String>>()

    fun getBookmarks(docHash: String): MutableList<DocBookmark> = synchronized(lock) {
        val cached = bookmarksCache[docHash]
        if (cached != null) return@synchronized cached.toMutableList()
        val decoded = decodeBookmarks(prefs.getString("bookmarks_$docHash", "[]") ?: "[]")
        bookmarksCache[docHash] = decoded
        decoded.toMutableList()
    }

    fun getTags(docHash: String): MutableList<NoteTag> = synchronized(lock) {
        val cached = tagsCache[docHash]
        if (cached != null) return@synchronized cached.toMutableList()
        val decoded = decodeTags(prefs.getString("tags_$docHash", "[]") ?: "[]")
        tagsCache[docHash] = decoded
        decoded.toMutableList()
    }

    fun getNoteTagMap(docHash: String): MutableMap<String, String> = synchronized(lock) {
        val cached = tagMapCache[docHash]
        if (cached != null) return@synchronized LinkedHashMap(cached)
        val decoded = decodeStringMap(prefs.getString("note_tags_$docHash", "{}") ?: "{}")
        tagMapCache[docHash] = decoded
        LinkedHashMap(decoded)
    }

    fun getNoteTagId(docHash: String, indexId: String): String? = synchronized(lock) {
        getNoteTagMap(docHash)[indexId]
    }

    /** 添加书签；同一页已存在书签时不重复添加而是返回已有项。 */
    fun addBookmark(docHash: String, pageIndex: Int, title: String): Pair<DocBookmark, Boolean> = synchronized(lock) {
        val list = getBookmarks(docHash)
        val existing = list.firstOrNull { it.pageIndex == pageIndex }
        if (existing != null) return@synchronized Pair(existing, false)
        val bm = DocBookmark(UUID.randomUUID().toString(), pageIndex, title.ifBlank { "第 ${pageIndex + 1} 页" })
        list.add(bm)
        list.sortBy { it.pageIndex }
        prefs.edit().putString("bookmarks_$docHash", encodeBookmarks(list)).apply()
        bookmarksCache[docHash] = list.toList()
        Pair(bm, true)
    }

    fun removeBookmark(docHash: String, bookmarkId: String) = synchronized(lock) {
        val list = getBookmarks(docHash).filterNot { it.id == bookmarkId }
        prefs.edit().putString("bookmarks_$docHash", encodeBookmarks(list)).apply()
        bookmarksCache[docHash] = list.toList()
    }

    fun isPageBookmarked(docHash: String, pageIndex: Int): Boolean =
        getBookmarks(docHash).any { it.pageIndex == pageIndex }

    fun addTag(docHash: String, name: String, color: Int): NoteTag = synchronized(lock) {
        val clean = name.trim().ifBlank { "标签" }.take(16)
        val list = getTags(docHash)
        val dup = list.firstOrNull { it.name == clean }
        if (dup != null) return@synchronized dup
        val tag = NoteTag(UUID.randomUUID().toString(), clean, color)
        list.add(tag)
        prefs.edit().putString("tags_$docHash", encodeTags(list)).apply()
        tagsCache[docHash] = list.toList()
        tag
    }

    fun removeTag(docHash: String, tagId: String) = synchronized(lock) {
        val list = getTags(docHash).filterNot { it.id == tagId }
        val map = getNoteTagMap(docHash)
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value == tagId) iter.remove()
        }
        prefs.edit()
            .putString("tags_$docHash", encodeTags(list))
            .putString("note_tags_$docHash", encodeStringMap(map))
            .apply()
        tagsCache[docHash] = list.toList()
        tagMapCache[docHash] = map.toMap()
    }

    fun setNoteTag(docHash: String, indexId: String, tagId: String?) = synchronized(lock) {
        val map = getNoteTagMap(docHash)
        if (tagId.isNullOrBlank()) map.remove(indexId) else map[indexId] = tagId
        prefs.edit().putString("note_tags_$docHash", encodeStringMap(map)).apply()
        tagMapCache[docHash] = map.toMap()
    }

    fun clearNoteTag(docHash: String, indexId: String) = setNoteTag(docHash, indexId, null)

    companion object {
        private const val PREFS_NAME = "reader_meta_prefs"

        fun encodeBookmarks(list: List<DocBookmark>): String {
            val arr = JSONArray()
            list.forEach { b ->
                arr.put(JSONObject().put("id", b.id).put("p", b.pageIndex).put("t", b.title).put("ts", b.createdAt))
            }
            return arr.toString()
        }

        fun decodeBookmarks(json: String): List<DocBookmark> {
            val out = ArrayList<DocBookmark>()
            return try {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(DocBookmark(o.getString("id"), o.getInt("p"), o.getString("t"), o.optLong("ts")))
                }
                out
            } catch (_: Throwable) { emptyList() }
        }

        fun encodeTags(list: List<NoteTag>): String {
            val arr = JSONArray()
            list.forEach { t -> arr.put(JSONObject().put("id", t.id).put("n", t.name).put("c", t.color)) }
            return arr.toString()
        }

        fun decodeTags(json: String): List<NoteTag> {
            val out = ArrayList<NoteTag>()
            return try {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(NoteTag(o.getString("id"), o.getString("n"), o.getInt("c")))
                }
                out
            } catch (_: Throwable) { emptyList() }
        }

        fun encodeStringMap(map: Map<String, String>): String {
            val o = JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            return o.toString()
        }

        fun decodeStringMap(json: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            return try {
                val o = JSONObject(json)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = o.getString(k)
                }
                out
            } catch (_: Throwable) { emptyMap() }
        }
    }
}
