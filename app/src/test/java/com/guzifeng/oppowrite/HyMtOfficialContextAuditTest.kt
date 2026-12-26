package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.qwenmt.PaperContextExtractor
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HyMtOfficialContextAuditTest {

    @Test
    fun precedingContextNeverContainsTargetSentenceAndOnlyCompleteSentences() {
        val page = "Sentence one introduces attention. Sentence two defines tokens clearly. " +
            "Sentence three is the current target sentence. Sentence four concludes the section."
        val ctx = PaperContextExtractor.extractPrecedingContext(page, "Sentence three is the current target sentence.")
        assertEquals("Sentence one introduces attention. Sentence two defines tokens clearly.", ctx)
        assertFalse(ctx.contains("current target"))
        assertFalse(ctx.contains("concludes"))
    }

    @Test
    fun precedingContextFirstSentenceOrUnknownTargetReturnsEmptyAndSkipsAbbreviations() {
        val page = "As shown in Fig. 2 the model scales well. We then apply quantization. Target phrase begins here."
        val ctx = PaperContextExtractor.extractPrecedingContext(page, "Target phrase begins here.")
        assertTrue(ctx.contains("As shown in Fig. 2 the model scales well."))
        assertTrue(ctx.endsWith("."))
        assertEquals("", PaperContextExtractor.extractPrecedingContext(page, "Completely unrelated sentence not in page"))
    }

    @Test
    fun precedingContextRespectsBudgetAndDropsOldestSentencesFirst() {
        val s1 = "Alpha " + "a".repeat(120) + "."
        val s2 = "Beta " + "b".repeat(120) + "."
        val s3 = "Gamma " + "c".repeat(120) + "."
        val page = "$s1 $s2 $s3 Target sentence is here."
        val ctx = PaperContextExtractor.extractPrecedingContext(page, "Target sentence is here.", maxChars = 280)
        assertTrue(ctx.length <= 280)
        assertTrue(ctx.endsWith("."))
        assertFalse(ctx.contains("Alpha"))
        assertTrue(ctx.contains("Gamma"))
    }

    @Test
    fun selectBestPageTextFindsAdjacentPageWhenCrossPageHighlight() {
        val map = mapOf(3 to "End of previous page text", 4 to "Start of next page text with Cross Page Phrase here")
        val (pg, txt) = PaperContextExtractor.selectBestPageText(map, 3, "cross page phrase")
        assertEquals(4, pg)
        assertTrue(txt.contains("Cross Page Phrase"))
    }

    @Test
    fun pageContextHintDefaultsPrecedingTextEmptyForBackwardCompatibility() {
        val hint = QwenMtContextStore.PageContextHint(docTitle = "Doc")
        assertEquals("", hint.precedingText)
    }
}
