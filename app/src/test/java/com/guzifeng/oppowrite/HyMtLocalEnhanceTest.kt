package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.hymt.HyMtPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HyMtLocalEnhanceTest {

    private val en = HyMtPrompt.languageByCode("en")
    private val zh = HyMtPrompt.languageByCode("zh")

    @Test
    fun termsOnlyPromptMatchesOfficialTerminologyTemplate() {
        val p = HyMtPrompt.buildEnhancedPrompt(
            "We study self-attention.", en, zh,
            HyMtPrompt.EnhancementInput(terms = listOf("self-attention" to "自注意力"))
        )
        assertEquals(
            "参考下面的翻译：\nself-attention 翻译成 自注意力\n\n将以下文本翻译为中文，注意只需要输出翻译后的结果，不要额外解释：\nWe study self-attention.",
            p
        )
    }

    @Test
    fun contextOnlyPromptMatchesOfficialContextTemplateAndProtectsContextFromTranslation() {
        val p = HyMtPrompt.buildEnhancedPrompt(
            "It improves accuracy.", en, zh,
            HyMtPrompt.EnhancementInput(contextText = "The Transformer uses self-attention layers.")
        )
        assertEquals(
            "The Transformer uses self-attention layers.\n参考上面的信息，把下面的文本翻译成中文，注意不需要翻译上文，也不要额外解释：\nIt improves accuracy.",
            p
        )
    }

    @Test
    fun combinedPromptUsesContextTailInstructionSoTermsAreNotTranslated() {
        val p = HyMtPrompt.buildEnhancedPrompt(
            "This method reduces latency.", en, zh,
            HyMtPrompt.EnhancementInput(
                terms = listOf("latency" to "延迟"),
                contextText = "We evaluate inference speed on mobile devices."
            )
        )
        assertTrue(p.startsWith("参考下面的翻译：\nlatency 翻译成 延迟\n\nWe evaluate inference speed on mobile devices.\n"))
        assertTrue(p.contains("注意不需要翻译上文"))
        assertTrue(p.endsWith("\nThis method reduces latency."))
    }

    @Test
    fun emptyEnhancementFallsBackToBaseAndCompactContextStaysWithinBudget() {
        val e = HyMtPrompt.EnhancementInput()
        assertEquals(HyMtPrompt.buildPrompt("Test.", en, zh), HyMtPrompt.buildEnhancedPrompt("Test.", en, zh, e))
        val abs = "First sentence is long. Second sentence follows here. Third sentence is outside range."
        val near = "Nearby ".repeat(200) + "[12]"
        val ctx = HyMtPrompt.compactContextForLocal(abs, near, maxChars = 600)
        assertTrue(ctx.length <= 600)
        assertFalse(ctx.contains("[12]"))
        assertTrue(ctx.startsWith("First sentence is long."))
    }
}
