package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenMtRequestBuilderTest {

    @Test
    fun requestHasExactlyOneUserMessageAndNoSystemRole() {
        val json = QwenMtRequestBuilder.buildRequestJson(
            model = "qwen-mt-flash",
            text = "The self-attention mechanism improves representation learning.",
            terms = listOf("self-attention" to "自注意力"),
            tmList = listOf("Previous sentence." to "前一句。"),
            domains = "The sentence is from an academic paper in computer science."
        )
        val root = JSONObject(json)
        val messages = root.getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertFalse(json.contains("system"))

        val opts = root.getJSONObject("translation_options")
        assertEquals("English", opts.getString("source_lang"))
        assertEquals("Chinese", opts.getString("target_lang"))
        assertEquals("自注意力", opts.getJSONArray("terms").getJSONObject(0).getString("target"))
        assertEquals("前一句。", opts.getJSONArray("tm_list").getJSONObject(0).getString("target"))
        assertTrue(opts.getString("domains").startsWith("The sentence"))
        assertTrue(root.getBoolean("stream"))
    }

    @Test
    fun plusModelUsesNonStreamingAndOmitsEmptyOptions() {
        val json = QwenMtRequestBuilder.buildRequestJson("qwen-mt-plus", "Simple sentence.", emptyList(), emptyList(), "")
        val root = JSONObject(json)
        assertFalse(root.getBoolean("stream"))
        val opts = root.getJSONObject("translation_options")
        assertFalse(opts.has("terms"))
        assertFalse(opts.has("tm_list"))
        assertFalse(opts.has("domains"))
    }

    @Test
    fun termsOnlyIncludeBoundaryMatchedAndRespectCustomPriority() {
        val text = "We study multi-head attention and alignment. The word fingerprinting should not match print."
        val custom = listOf("alignment" to "对齐（自定义）")
        val builtin = QwenMtRequestBuilder.BUILTIN_TERMS
        val picked = QwenMtRequestBuilder.selectTerms(text, custom, builtin)
        val map = picked.toMap()
        assertEquals("对齐（自定义）", map["alignment"])
        assertTrue(map.containsKey("multi-head attention"))
        // 词边界保护：未单独划词 print 时不应命中 print 相关词
        assertFalse(termHit(picked, "print"))
        // 未在文中出现的短语不注入
        assertFalse(map.containsKey("Turing machine"))
    }

    private fun termHit(picked: List<Pair<String, String>>, term: String) =
        picked.any { it.first.equals(term, ignoreCase = true) }

    @Test
    fun tmListExcludesCurrentSentenceAndPrefersRelevantContext() {
        val current = "The attention mechanism computes weighted sums."
        val recent = listOf(
            TripleIdx(0, "The attention mechanism computes weighted sums." to "注意力机制计算加权和。"),
            TripleIdx(1, "Graph coloring uses vertices and edges." to "图着色使用顶点和边。"),
            TripleIdx(2, "We extend the attention mechanism to vision tasks." to "我们将注意力机制扩展到视觉任务。"),
            TripleIdx(3, "Attention mechanism variants reduce memory cost." to "注意力机制变体降低显存开销。")
        ).map { it.second }
        val picked = QwenMtRequestBuilder.selectTmList(current, recent, maxCount = 2)
        assertEquals(2, picked.size)
        assertTrue(picked.none { it.first == current })
        assertTrue(picked.all { it.first.contains("attention", ignoreCase = true) })
    }

    private data class TripleIdx(val i: Int, val second: Pair<String, String>)

    @Test
    fun domainPromptIsPureAsciiEnglishAndContainsTitle() {
        val d = QwenMtRequestBuilder.buildDomainPrompt(
            docTitle = "Attention Is All You Need — 注意力机制",
            text = "We propose a transformer architecture for translation.",
            nearbyText = "The encoder maps an input sequence to hidden representations.",
            includeContext = true
        )
        assertTrue(d.all { it.code in 32..126 })
        assertTrue(d.contains("computer science and machine learning"))
        assertTrue(d.contains("Attention Is All You Need"))
        assertTrue(d.length <= 720)
    }

    @Test
    fun ssePayloadParserExtractsDeltaContent() {
        assertEquals("自注意力", QwenMtRequestBuilder.extractContentFromJsonPayload("{\"choices\":[{\"delta\":{\"content\":\"自注意力\"}}]}"))
        assertEquals("", QwenMtRequestBuilder.extractContentFromJsonPayload("{\"choices\":[{\"delta\":{}}]}"))
        assertEquals("全文结果", QwenMtRequestBuilder.extractContentFromJsonPayload("{\"choices\":[{\"message\":{\"content\":\"全文结果\"}}]}"))
    }
}
