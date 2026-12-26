package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.hymt.HyMtPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTranslateAuditTest {

    @Test
    fun maxTokensBudgetKeepsPromptAndGenerationWellWithinNctx2048() {
        val short = HyMtPrompt.computeLocalMaxTokens("Short phrase.", "prompt", enhanced = true)
        assertTrue(short >= 64)
        val hugePrompt = "This is an English context sentence. ".repeat(60) + "参考下面的翻译"
        val huge = HyMtPrompt.computeLocalMaxTokens("This is a selected academic sentence to translate.", hugePrompt, enhanced = true)
        assertTrue(HyMtPrompt.estimatePromptTokens(hugePrompt) + huge <= 1850)
        assertTrue(huge >= 64)
        assertEquals(1024, HyMtPrompt.computeLocalMaxTokens("a".repeat(2000), "p", enhanced = false))
    }

    @Test
    fun firstCompleteSentenceNeverCutsMidSentenceAndBounded() {
        val abs = "We propose a fast tokenizer for sparse retrieval. Our second sentence is much longer than needed."
        assertEquals("We propose a fast tokenizer for sparse retrieval.", HyMtPrompt.firstCompleteSentence(abs, 220))
        val noDot = "No period text " + "x".repeat(300)
        val out = HyMtPrompt.firstCompleteSentence(noDot, 100)
        assertTrue(out.length <= 101)
        assertTrue(out.endsWith("."))
    }

    @Test
    fun truncateAtLastSentenceDropsTrailingFragment() {
        val text = "First complete sentence. Second complete sentence. Trailing unfinished fra"
        val out = HyMtPrompt.truncateAtLastSentence(text, 42)
        assertEquals("First complete sentence.", out)
    }
}
