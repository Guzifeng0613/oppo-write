package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.StrokeTextCore
import com.guzifeng.oppowrite.stylus.TouchRoutingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class TouchAndSelectionFixTest {

    // ==================== 书写触摸路由与防误触策略 ====================

    @Test
    fun stylusInkDown_alwaysConsumedAndLocksParent_evenWhenFingerDrawingDisabled() {
        val stylus = 2
        assertTrue(TouchRoutingPolicy.shouldConsumeInkDown(stylus, isPalmContact = false, fingerDrawingEnabled = false))
        assertTrue(TouchRoutingPolicy.shouldLockParentForInk(stylus, fingerDrawingEnabled = false))
        // 手掌已碰屏幕冷却中也不影响手写笔本身
        assertTrue(TouchRoutingPolicy.shouldLockParentForInk(stylus, fingerDrawingEnabled = false))
    }

    @Test
    fun fingerDown_inInkMode_whenFingerDrawingOff_passesThroughToScrollView() {
        val finger = 1
        assertFalse(TouchRoutingPolicy.shouldConsumeInkDown(finger, isPalmContact = false, fingerDrawingEnabled = false))
        assertFalse(TouchRoutingPolicy.shouldLockParentForInk(finger, fingerDrawingEnabled = false))
    }

    @Test
    fun palmContact_inInkMode_isBlockedEvenWhenFingerDrawingOff() {
        val palm = 7
        assertTrue(TouchRoutingPolicy.shouldConsumeInkDown(palm, isPalmContact = true, fingerDrawingEnabled = false))
        assertTrue(TouchRoutingPolicy.shouldLockParentForInk(palm, fingerDrawingEnabled = false))
        val wideFinger = 1
        assertTrue(TouchRoutingPolicy.shouldConsumeInkDown(wideFinger, isPalmContact = true, fingerDrawingEnabled = false))
    }

    @Test
    fun fingerDrawingEnabled_allowsFingerInkAndLocksParent() {
        val finger = 1
        assertTrue(TouchRoutingPolicy.shouldConsumeInkDown(finger, isPalmContact = false, fingerDrawingEnabled = true))
        assertTrue(TouchRoutingPolicy.shouldLockParentForInk(finger, fingerDrawingEnabled = true))
    }

    @Test
    fun cancelEvent_commitsActiveStrokeUnlessFlagCanceledPalm() {
        assertTrue(TouchRoutingPolicy.shouldCommitStrokeOnCancel(hasFlagCanceled = false, hasActiveStroke = true))
        assertFalse(TouchRoutingPolicy.shouldCommitStrokeOnCancel(hasFlagCanceled = true, hasActiveStroke = true))
        assertFalse(TouchRoutingPolicy.shouldCommitStrokeOnCancel(hasFlagCanceled = false, hasActiveStroke = false))
    }

    @Test
    fun highlightMode_stylusAndMouseCanSelect_fingerOnlyScrollsOrTaps() {
        assertTrue(TouchRoutingPolicy.canTriggerHighlightOrTranslate(2)) // stylus
        assertTrue(TouchRoutingPolicy.canTriggerHighlightOrTranslate(4)) // eraser end
        assertTrue(TouchRoutingPolicy.canTriggerHighlightOrTranslate(3)) // mouse (便于模拟器/鼠标测试)
        assertFalse(TouchRoutingPolicy.canTriggerHighlightOrTranslate(1)) // finger 不触发荧光划词，只翻页/点高亮
    }

    // ==================== 新版划词「行内吸附 + 跨行合并」 ====================

    /** 构造 3 行文本字符框：每行 50 个字符，字宽 7pt、字高 8pt，行距 15pt。 */
    private fun buildThreeLineBoxes(): List<PtBox> {
        val out = ArrayList<PtBox>()
        for (row in 0 until 3) {
            val top = 100f + row * 15f
            for (col in 0 until 50) {
                val l = 50f + col * 7f
                out.add(PtBox(l, top, l + 6.5f, top + 8f))
            }
        }
        return out
    }

    @Test
    fun wavyStrokeOnSingleLine_doesNotBreakIntoFragmentsOrLoseMiddleWords() {
        val boxes = buildThreeLineBoxes()
        // 在第 1 行（y 中心约 104）画一条正弦抖动 ±4.5pt 的波浪线，划满整行 50 个字到右边缘 400
        val pts = ArrayList<FloatArray>()
        for (x in 50..400) {
            if (x % 2 == 0) {
                val y = 104f + sin(x * 0.11).toFloat() * 4.5f
                pts.add(floatArrayOf(x.toFloat(), y))
            }
        }
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)
        assertNotNull(res)
        res!!
        assertEquals(0, res.fromIndex)
        assertEquals(50, res.toIndexExclusive) // 完整覆盖第 1 行全部 50 个字符，一个不漏
        assertEquals(1, res.lineRects.size)     // 只有一个连续行矩形，没有断簇
        assertTrue(res.lineRects[0][1] < 105f && res.lineRects[0][3] >= 107f)
    }

    @Test
    fun diagonalStrokeAcrossAdjacentLines_mergesIntoContinuousBlockWithoutJumpingToFarLine() {
        val boxes = buildThreeLineBoxes()
        // 再加一行离得很远的文本（y=300），模拟页面上另一段不相干的文字
        val farBoxes = boxes + (0 until 20).map {
            val l = 50f + it * 7f
            PtBox(l, 300f, l + 6.5f, 308f)
        }
        // 从第 0 行左 1/3 斜划到第 1 行右 2/3
        val pts = listOf(floatArrayOf(110f, 104f), floatArrayOf(280f, 119f))
        val res = StrokeTextCore.recognizeCore(farBoxes, pts, brushWidthPt = 12f)
        assertNotNull(res)
        res!!
        assertEquals(8, res.fromIndex) // 50pt 起，x=110 附近是第 8~9 个字
        assertTrue(res.toIndexExclusive in 75..92) // 覆盖到第 2 行右部（50 + 42*7 ≈ 344），但未跨到 y=300 的远端段落
        assertTrue(res.toIndexExclusive <= 100)
        assertEquals(2, res.lineRects.size)
    }

    @Test
    fun strokeInPageMarginAwayFromText_stillReturnsNull() {
        val boxes = buildThreeLineBoxes()
        val pts = listOf(floatArrayOf(4f, 104f), floatArrayOf(32f, 106f))
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)
        assertNull(res)
    }
}
