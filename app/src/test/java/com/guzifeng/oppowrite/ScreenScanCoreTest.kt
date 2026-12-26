package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.scan.ScreenScanCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenScanCoreTest {
    private fun b(text: String, l: Int, t: Int, r: Int, bt: Int) = ScreenScanCore.ScreenBlock(text, l, t, r, bt)

    @Test
    fun normalizeRemovesShortIconNoiseAndDuplicateOverlappingNodes() {
        val raw = listOf(
            b("Attention Is All You Need", 100, 200, 800, 250),
            b("Attention Is All You Need", 102, 202, 798, 248), // 重叠重复
            b("More", 900, 200, 960, 240), // 按钮噪音（宽小）
            b("确定", 900, 300, 960, 340),
            b("We propose a new architecture.", 100, 270, 850, 310)
        )
        val out = ScreenScanCore.normalizeBlocks(raw)
        assertEquals(2, out.size)
        assertTrue(out.any { it.text.startsWith("Attention") })
    }

    @Test
    fun twoColumnPaperOrdersLeftColumnBeforeRightColumn() {
        val raw = ArrayList<ScreenScanCore.ScreenBlock>()
        // 左栏 5 行
        for (i in 0 until 5) raw.add(b("Left column line $i text", 80, 200 + i * 60, 480, 240 + i * 60))
        // 右栏 5 行
        for (i in 0 until 5) raw.add(b("Right column line $i text", 560, 200 + i * 60, 960, 240 + i * 60))
        assertNotNull(ScreenScanCore.detectColumnSplitX(raw, 1080))
        val ordered = ScreenScanCore.orderReadingFlow(raw, 1080)
        assertEquals("Left column line 4 text", ordered[4].text)
        assertEquals("Right column line 0 text", ordered[5].text)
        val merged = ScreenScanCore.mergeToTranslationText(raw, 1080)
        assertTrue(merged.contains("Left column line 4 text Right column line 0 text") || merged.contains("Left column line 4 text"))
    }

    @Test
    fun singleColumnDetectionReturnsNullAndJoinsHyphenatedEnglish() {
        val raw = listOf(
            b("Self-attention is powerful for sequence trans-", 100, 200, 900, 250),
            b("lation tasks in neural machine models.", 100, 255, 880, 300)
        )
        assertNull(ScreenScanCore.detectColumnSplitX(raw, 1080))
        val merged = ScreenScanCore.mergeToTranslationText(raw, 1080)
        assertTrue(merged.contains("translation tasks"))
    }

    @Test
    fun containerWithChildAggregatedTextIsRemovedWhenChildrenExist() {
        val raw = listOf(
            b("Introduction to Deep Learning Models", 80, 200, 500, 240),
            b("We train a model on data.", 80, 260, 460, 295),
            b("Training uses gradient descent steps.", 80, 310, 470, 345),
            // 父容器聚合文本包含上面子句
            b("We train a model on data. Training uses gradient descent steps.", 70, 250, 480, 355)
        )
        val out = ScreenScanCore.normalizeBlocks(raw)
        assertEquals(3, out.size)
        assertTrue(out.none { it.text.contains("We train") && it.text.contains("Training uses") })
    }
}
