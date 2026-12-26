package com.guzifeng.oppowrite.translate.qwenmt

import android.content.Context
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.PaperField
import com.guzifeng.oppowrite.data.PdfDocInfo
import com.guzifeng.oppowrite.translate.hymt.HyMtPrompt
import com.guzifeng.oppowrite.data.savePairs
import com.guzifeng.oppowrite.data.termPairs
import com.guzifeng.oppowrite.data.transaction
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
    data class PageContextHint(
        val docTitle: String = "", val nearbyText: String = "", val abstractSnippet: String = "",
        val precedingText: String = "", val documentId: String = "",
        val reference: String = "", val terms: Map<String, String> = emptyMap()
    ) {
        fun withPaper(doc: PdfDocInfo): PageContextHint {
            require(documentId == doc.docHash)
            val meta = doc.metadata
            val selection = meta.reference
            if (!selection.enabled) return this
            fun clean(text: String, limit: Int) = text.replace(Regex("\\s+"), " ").trim().take(limit)
            val passage = buildList {
                if (selection.title) add("Title: " + clean(doc.title, 110))
                if (selection.keywords) add("Keywords: " + clean(meta[PaperField.KEYWORDS], 110))
                val topics = selection.terms.filterValues(String::isBlank).keys
                if (topics.isNotEmpty()) add("Topics: " + clean(topics.joinToString(", "), 120))
                if (selection.abstract) add("Abstract: " + clean(meta[PaperField.ABSTRACT], 330))
            }.joinToString(". ")
            // Explicit paper choices take precedence over automatic title and abstract extraction.
            return copy(docTitle = "", abstractSnippet = "", reference = passage,
                terms = selection.terms.filterValues(String::isNotBlank))
        }
    }

    fun recordTranslatedPair(context: Context, docKey: String, src: String, dst: String) {
        if (docKey.isBlank() || !QwenMtConfig.isTmEnabled(context)) return
        val db = IndexDatabase.get(context)
        db.writableDatabase.transaction {
            val memory = DocumentContextBucket()
            memory.loadAll(mapOf(docKey to db.termPairs(docKey)))
            if (memory.record(docKey, src, dst)) {
                val pairs = JSONArray()
                memory.recentFor(docKey, 30).forEach { (s, d) -> pairs.put(JSONObject().put("s", s).put("t", d)) }
                savePairs(docKey, pairs)
            }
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

    fun getCustomTerms(context: Context): List<Pair<String, String>> = IndexDatabase.get(context).termPairs("")

    fun setCustomTerms(context: Context, terms: List<Pair<String, String>>) {
        val arr = JSONArray()
        terms.filter { it.first.isNotBlank() && it.second.isNotBlank() }.take(300).forEach { (s, t) ->
            arr.put(JSONObject().put("s", s.trim()).put("t", t.trim()))
        }
        IndexDatabase.get(context).writableDatabase.savePairs("", arr)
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

    fun buildTerms(context: Context, text: String, hint: PageContextHint = PageContextHint(),
                   local: Boolean = false): List<Pair<String, String>> {
        val enabled = QwenMtConfig.isTermsEnabled(context) && (!local || QwenMtConfig.isLocalEnhanceEnabled(context))
        val limit = if (local) 6 else 12
        val preferred = QwenMtRequestBuilder.selectTerms(text, hint.terms.toList(), emptyList(), limit)
        if (!enabled || preferred.size == limit) return preferred
        val defaults = QwenMtRequestBuilder.selectTerms(text, getCustomTerms(context), maxCount = limit)
        return (preferred + defaults).distinctBy { it.first.lowercase() }.take(limit)
    }

    fun localContext(context: Context, text: String, hint: PageContextHint): HyMtPrompt.EnhancementInput? {
        val terms = buildTerms(context, text, hint, local = true)
        val preceding = if (QwenMtConfig.isLocalEnhanceEnabled(context) && QwenMtConfig.isPaperContextEnabled(context)) {
            hint.precedingText.ifBlank { HyMtPrompt.firstCompleteSentence(hint.abstractSnippet, 220) }
        } else ""
        val passage = listOf(hint.reference, preceding).filter(String::isNotBlank).joinToString("\n").take(720)
        return HyMtPrompt.EnhancementInput(terms, passage).takeIf { terms.isNotEmpty() || passage.isNotBlank() }
    }

    fun buildTmList(context: Context, docKey: String, text: String): List<Pair<String, String>> {
        if (docKey.isBlank() || !QwenMtConfig.isTmEnabled(context)) return emptyList()
        val currentDocPairs = IndexDatabase.get(context).termPairs(docKey).take(16)
        return QwenMtRequestBuilder.selectTmList(text, currentDocPairs, maxCount = 3)
    }

    fun buildDomains(context: Context, text: String, hint: PageContextHint): String {
        val automatic = automaticDomains(context, text, hint)
        if (hint.reference.isBlank()) return automatic
        return listOf("Use the following bibliographic context for this passage. " + hint.reference, automatic)
            .filter(String::isNotBlank).joinToString(" ").take(1500)
    }

    private fun automaticDomains(context: Context, text: String, hint: PageContextHint): String {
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
