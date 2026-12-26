package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.qwenmt.PaperContextExtractor
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperContextExtractorTest {

    private val page0 = """
        Attention Is All You Need
        Ashish Vaswani, Noam Shazeer
        Abstract
        The dominant sequence transduction models are based on complex recurrent or convolutional neural networks that include an encoder and a decoder [1]. We propose a new simple network architecture, the Transformer, based solely on attention mechanisms, dispensing with recurrence and convolutions entirely.
        Keywords: transformer, attention mechanism
        1. Introduction
        Recurrent neural networks, long short-term memory [12] and gated recurrent units are models.
    """.trimIndent()

    @Test
    fun abstractIsExtractedAndStrippedOfReferencesAndKeywords() {
        val abs = PaperContextExtractor.extractAbstractSnippet(page0)
        assertTrue(abs.contains("The dominant sequence transduction models"))
        assertTrue(abs.contains("We propose a new simple network architecture"))
        assertFalse(abs.contains("[1]"))
        assertFalse(abs.contains("Keywords"))
        assertFalse(abs.contains("Introduction"))
        assertTrue(abs.length <= 360)
    }

    @Test
    fun surroundingPassageUsesFullSentenceBoundariesAroundTarget() {
        val page = "Previous context about models [5]. The Transformer relies on self-attention layers for encoding sequences. Following sentence discusses training details."
        val near = PaperContextExtractor.extractSurroundingPassage(page, "The Transformer relies on self-attention layers for encoding sequences.")
        assertTrue(near.startsWith("Previous context about models"))
        assertTrue(near.endsWith("discusses training details.") || near.contains("Following sentence discusses"))
        assertFalse(near.contains("[5]"))
    }

    @Test
    fun domainsIncludeAbstractAndPassageInPureAsciiEnglishJson() {
        val abs = PaperContextExtractor.extractAbstractSnippet(page0)
        val near = "We compare models on English-to-German translation benchmarks. Results show faster training."
        val domains = QwenMtRequestBuilder.buildDomainPrompt(
            docTitle = "Attention Is All You Need",
            text = "We propose a new network architecture.",
            nearbyText = near,
            includeContext = true,
            abstractSnippet = abs,
            includePaperAbstract = true
        )
        assertTrue(domains.contains("Paper abstract background:"))
        assertTrue(domains.contains("Paper topic title:"))
        assertTrue(domains.contains("Transformer"))
        assertTrue(domains.all { it.code in 32..126 })

        val req = JSONObject(QwenMtRequestBuilder.buildRequestJson("qwen-mt-flash", "Hello context test sentence.", emptyList(), emptyList(), domains))
        val messages = req.getJSONArray("messages")
        org.junit.Assert.assertEquals(1, messages.length())
        assertTrue(messages.getJSONObject(0).getString("content") == "Hello context test sentence.")
    }
}
