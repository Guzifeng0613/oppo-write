package com.guzifeng.oppowrite.translate.qwenmt

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject


/** 按文档隔离的翻译记忆桶（纯 Kotlin 类，供 JVM 单测直接验证不同论文上下文互不串扰） */
class DocumentContextBucket(capacityPerDoc: Int = 30) {
    private val cap = capacityPerDoc.coerceAtLeast(1)
    private val buckets = LinkedHashMap<String, MutableList<Pair<String, String>>>(16, 0.75f, true)

    @Synchronized
    fun record(docKey: String, src: String, dst: String): Boolean {
        if (!QwenMtRequestBuilder.isMeaningfulTmPair(src, dst)) return false
        val key = docKey.trim().ifBlank { "__default__" }
        val list = buckets.getOrPut(key) { ArrayList() }
        val normSrc = src.trim().replace(Regex("\\s+"), " ")
        list.removeAll { it.first.replace(Regex("\\s+"), " ") == normSrc }
        list.add(0, src.trim() to dst.trim())
        while (list.size > cap) list.removeAt(list.size - 1)
        if (buckets.size > 20) {
            val oldest = buckets.keys.first()
            buckets.remove(oldest)
        }
        return true
    }

    @Synchronized
    fun recentFor(docKey: String, limit: Int = 12): List<Pair<String, String>> {
        val key = docKey.trim().ifBlank { "__default__" }
        return buckets[key]?.take(limit)?.toList() ?: emptyList()
    }

    @Synchronized
    fun snapshot(): Map<String, List<Pair<String, String>>> = buckets.mapValues { it.value.toList() }

    @Synchronized
    fun loadAll(data: Map<String, List<Pair<String, String>>>) {
        buckets.clear()
        data.forEach { (k, v) -> if (v.isNotEmpty()) buckets[k] = v.take(cap).toMutableList() }
    }
}

/**
 * 管理自定义论文术语表（持久化）与上下文信息收集（论文标题、邻近页文本、最近已译句对）。
 */
object QwenMtContextStore {
    private const val PREFS = "qwen_mt_terms"
    private const val KEY_CUSTOM_TERMS = "custom_terms_json"
    private const val PREFS_DOC_MEMORY = "qwen_mt_doc_memory"
    private const val KEY_MEMORY_JSON = "memory_json"

    data class PageContextHint(val docTitle: String = "", val nearbyText: String = "", val abstractSnippet: String = "", val precedingText: String = "", val documentId: String = "")

    @Volatile
    private var docMemoryLoaded = false
    private val docMemoryLock = Any()
    val docMemory = DocumentContextBucket(capacityPerDoc = 30)

    private fun docPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_DOC_MEMORY, Context.MODE_PRIVATE)

    private fun ensureDocMemoryLoaded(context: Context) {
        synchronized(docMemoryLock) {
            if (docMemoryLoaded) return
            val raw = docPrefs(context).getString(KEY_MEMORY_JSON, "{}") ?: "{}"
            runCatching {
                val root = JSONObject(raw)
                val map = HashMap<String, MutableList<Pair<String, String>>>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val arr = root.optJSONArray(k) ?: continue
                    val list = ArrayList<Pair<String, String>>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        list.add(o.optString("s", "") to o.optString("t", ""))
                    }
                    map[k] = list
                }
                docMemory.loadAll(map)
            }
            docMemoryLoaded = true
        }
    }

    fun recordTranslatedPair(context: Context, docKey: String, src: String, dst: String) {
        if (docKey.isBlank()) return
        if (!QwenMtConfig.isTmEnabled(context)) return
        ensureDocMemoryLoaded(context)
        val changed = docMemory.record(docKey, src, dst)
        if (changed) {
            val root = JSONObject()
            docMemory.snapshot().forEach { (k, pairs) ->
                val arr = JSONArray()
                pairs.forEach { (s, d) -> arr.put(JSONObject().put("s", s).put("t", d)) }
                root.put(k, arr)
            }
            docPrefs(context).edit().putString(KEY_MEMORY_JSON, root.toString()).apply()
        }
    }

    fun parseTermLines(input: String): List<Pair<String, String>> {
        val sep = Regex("\\s*(?:=|＝|->|\\t|：|:)\\s*")
        val map = LinkedHashMap<String, Pair<String, String>>()
        input.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(sep, limit = 2)
            if (parts.size < 2) return@forEach
            val s = parts[0].trim()
            val t = parts[1].trim()
            if (s.isNotEmpty() && t.isNotEmpty() && s.length <= 80 && t.length <= 120) {
                map[s.lowercase()] = s to t
            }
        }
        return map.values.toList()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getCustomTerms(context: Context): List<Pair<String, String>> {
        val raw = prefs(context).getString(KEY_CUSTOM_TERMS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val s = o.optString("s", "").trim()
            val t = o.optString("t", "").trim()
            if (s.isNotEmpty() && t.isNotEmpty()) out.add(s to t)
        }
        return out
    }

    fun setCustomTerms(context: Context, terms: List<Pair<String, String>>) {
        val arr = JSONArray()
        terms.filter { it.first.isNotBlank() && it.second.isNotBlank() }.take(300).forEach { (s, t) ->
            arr.put(JSONObject().put("s", s.trim()).put("t", t.trim()))
        }
        prefs(context).edit().putString(KEY_CUSTOM_TERMS, arr.toString()).apply()
    }

    /** 支持一次粘贴多行 `英文 = 中文` 批量导入；同名术语覆盖更新 */
    fun addOrUpdateTerms(context: Context, incoming: List<Pair<String, String>>): Int {
        val map = LinkedHashMap<String, Pair<String, String>>()
        getCustomTerms(context).forEach { map[it.first.lowercase()] = it }
        var added = 0
        incoming.forEach { (s, t) ->
            if (s.isNotBlank() && t.isNotBlank()) {
                map[s.trim().lowercase()] = s.trim() to t.trim()
                added++
            }
        }
        setCustomTerms(context, map.values.toList())
        return added
    }

    fun removeTerm(context: Context, source: String) {
        setCustomTerms(context, getCustomTerms(context).filterNot { it.first.equals(source, ignoreCase = true) })
    }

    fun clearTerms(context: Context) {
        setCustomTerms(context, emptyList())
    }

    fun buildTerms(context: Context, text: String): List<Pair<String, String>> {
        if (!QwenMtConfig.isTermsEnabled(context)) return emptyList()
        return QwenMtRequestBuilder.selectTerms(text, getCustomTerms(context), QwenMtRequestBuilder.BUILTIN_TERMS)
    }

    fun buildTmList(context: Context, docKey: String, text: String): List<Pair<String, String>> {
        if (docKey.isBlank() || !QwenMtConfig.isTmEnabled(context)) return emptyList()
        ensureDocMemoryLoaded(context)
        val currentDocPairs = docMemory.recentFor(docKey, 16)
        return QwenMtRequestBuilder.selectTmList(text, currentDocPairs, maxCount = 3)
    }

    fun buildDomains(context: Context, text: String, hint: PageContextHint): String {
        val domainOn = QwenMtConfig.isDomainEnabled(context)
        val paperCtxOn = QwenMtConfig.isPaperContextEnabled(context)
        if (!domainOn && !paperCtxOn) return ""
        if (!domainOn && paperCtxOn) {
            // 只开论文全文语境、不开学科领域时的纯语境组装
            val near = hint.nearbyText.filter { it.code in 32..126 }.replace(Regex("\\s+"), " ").trim().take(480)
            val abs = hint.abstractSnippet.filter { it.code in 32..126 }.replace(Regex("\\s+"), " ").trim().take(360)
            val sb = StringBuilder("Translate as formal academic English-to-Chinese prose with precise terminology.")
            if (abs.isNotEmpty()) sb.append(" Paper abstract background: \"").append(abs).append("\".")
            if (near.isNotEmpty()) sb.append(" Adjacent passage: \"").append(near).append("\".")
            return sb.toString().take(1200)
        }
        // 领域开启时：将清洗后的前后完整句子与摘要一起放进 domains（摘要独立受 paperContextEnabled 控制）
        return QwenMtRequestBuilder.buildDomainPrompt(
            docTitle = if (paperCtxOn) hint.docTitle else "",
            text = text,
            nearbyText = if (paperCtxOn) hint.nearbyText else "",
            includeContext = paperCtxOn,
            abstractSnippet = if (paperCtxOn) hint.abstractSnippet else "",
            includePaperAbstract = paperCtxOn
        )
    }
}
