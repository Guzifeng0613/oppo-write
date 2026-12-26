package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.translate.qwenmt.DocumentContextBucket
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenMtRobustnessTest {

    @Test
    fun parseTermLinesSupportsMultipleSeparatorsWithoutEatingRightSpaces() {
        val input = """
            alignment = 对齐（角色对齐 = 目标一致）
            agent -> 智能体
            grounding: 事实依据
            manifold = 流形
            token	词元
            # 注释行忽略
        """.trimIndent()
        val out = QwenMtContextStore.parseTermLines(input).toMap()
        assertEquals("对齐（角色对齐 = 目标一致）", out["alignment"])
        assertEquals("智能体", out["agent"])
        assertEquals("事实依据", out["grounding"])
        assertEquals("词元", out["token"])
    }

    @Test
    fun tmListRejectsShortWordFragments() {
        assertFalse(QwenMtRequestBuilder.isMeaningfulTmPair("attention", "注意力"))
        assertTrue(QwenMtRequestBuilder.isMeaningfulTmPair("Attention mechanism computes context.", "注意力机制计算上下文。"))
        val picked = QwenMtRequestBuilder.selectTmList(
            "We use attention mechanism here.",
            listOf("attention" to "注意力", "We extend attention mechanism broadly." to "我们扩展注意力机制。")
        )
        assertEquals(1, picked.size)
        assertEquals("We extend attention mechanism broadly.", picked[0].first)
    }

    @Test
    fun rawResponseParserHandlesBothSseTextAndPlainJson() {
        val sse = """
            data: {"choices":[{"delta":{"content":"自"}}]}

            data: {"choices":[{"delta":{"content":"注意力"}}]}

            data: [DONE]
        """.trimIndent()
        assertEquals("自注意力", QwenMtRequestBuilder.extractTranslationFromRawResponse(sse))
        val plain = "{\"choices\":[{\"message\":{\"content\":\"普通 JSON 译文\"}}]}"
        assertEquals("普通 JSON 译文", QwenMtRequestBuilder.extractTranslationFromRawResponse(plain))
        assertEquals("", QwenMtRequestBuilder.extractTranslationFromRawResponse(""))
    }

    @Test
    fun documentContextBucketDoesNotLeakAcrossDifferentPapers() {
        val bucket = DocumentContextBucket(capacityPerDoc = 5)
        bucket.record("Paper A: Graph Neural Networks", "Graph nodes exchange messages.", "图节点交换消息。")
        bucket.record("Paper B: Protein Folding", "Protein chains fold into domains.", "蛋白质链折叠成结构域。")
        val aCtx = bucket.recentFor("Paper A: Graph Neural Networks")
        val bCtx = bucket.recentFor("Paper B: Protein Folding")
        assertEquals(1, aCtx.size)
        assertEquals("Graph nodes exchange messages.", aCtx[0].first)
        assertEquals(1, bCtx.size)
        assertTrue(bCtx.none { it.first.contains("Graph") })
        // 短碎片不进入桶
        assertFalse(bucket.record("Paper A", "attention", "注意力"))
    }
}
