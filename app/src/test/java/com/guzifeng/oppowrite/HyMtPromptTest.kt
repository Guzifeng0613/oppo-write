package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.hymt.HyMtPrompt
import org.junit.Assert.*
import org.junit.Test

class HyMtPromptTest {

    @Test
    fun promptTemplateMatchesOfficialModelCard() {
        val en = HyMtPrompt.languageByCode("en")
        val zh = HyMtPrompt.languageByCode("zh")
        val p = HyMtPrompt.buildPrompt("Propositional variables take values 1 or 0.", en, zh)
        assertEquals(
            "Translate the following segment into Chinese, without additional explanation.\nPropositional variables take values 1 or 0.",
            p
        )
        val pZh = HyMtPrompt.buildPrompt("命题变元取值真或假。", zh, en)
        assertEquals(
            "Translate the following segment into English, without additional explanation.\n命题变元取值真或假。",
            pZh
        )
    }

    @Test
    fun autoDirectionRoutesAcademicScenariosCorrectly() {
        val (s1, t1) = HyMtPrompt.autoDirection("A well-formed formula is formed by connectives.")
        assertEquals("en", s1.code)
        assertEquals("zh", t1.code)

        val (s2, t2) = HyMtPrompt.autoDirection("命题变元：取值 1（真）或 0（假）的变元。")
        assertEquals("zh", s2.code)
        assertEquals("en", t2.code)

        val (s3, t3) = HyMtPrompt.autoDirection("これは命題の真偽値です。")
        assertEquals("ja", s3.code)
        assertEquals("zh", t3.code)

        val (s4, t4) = HyMtPrompt.autoDirection("이것은 명제의 진리값입니다.")
        assertEquals("ko", s4.code)
        assertEquals("zh", t4.code)
    }

    @Test
    fun autoDiscoverFiltersIncompatibleAndUnrelatedFiles() {
        val officialBytes = 461860800L
        assertTrue(HyMtPrompt.isAutoDiscoverCandidate("Hy-MT1.5-1.8B-1.25bit.gguf", officialBytes))
        assertTrue(HyMtPrompt.isAutoDiscoverCandidate("HY1.8B-MT-1.25bit.gguf", officialBytes))
        // STQ1_0 重编号版本与内置 STQ_0(type=40) 内核不兼容，必须排除自动匹配
        assertFalse(HyMtPrompt.isAutoDiscoverCandidate("Hy-MT1.5-1.8B-STQ1_0.gguf", 461860704L))
        assertTrue(HyMtPrompt.isIncompatibleNamedFile("Hy-MT1.5-1.8B-STQ1_0.gguf"))
        assertFalse(HyMtPrompt.isIncompatibleNamedFile("Hy-MT1.5-1.8B-1.25bit.gguf"))
        // 非 gguf 或其他大模型文件不自动误扫
        assertFalse(HyMtPrompt.isAutoDiscoverCandidate("Hy-MT1.5.zip", officialBytes))
        assertFalse(HyMtPrompt.isAutoDiscoverCandidate("llama-3-8b.gguf", 4_800_000_000L))
        assertFalse(HyMtPrompt.isAutoDiscoverCandidate("random-hymt-test.gguf", 1000L))
    }

    @Test
    fun cleanOutputRemovesSpecialTokensAndEstimatePredictLengthBounded() {
        val raw = "<｜hy_Assistant｜>命题变量取值为真或假。<｜hy_end▁of▁sentence｜>"
        assertEquals("命题变量取值为真或假。", HyMtPrompt.cleanOutput(raw))
        assertTrue(HyMtPrompt.estimatePredictLength("hi") >= 64)
        assertTrue(HyMtPrompt.estimatePredictLength("a".repeat(2000)) <= 1024)
    }
}
