package com.guzifeng.oppowrite

import android.graphics.RectF
import com.guzifeng.oppowrite.data.CharBox
import com.guzifeng.oppowrite.pdf.ReadingFlowCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingFlowBugfixTest {

    private fun rowChars(text: String, left: Float, top: Float, charW: Float = 7f, lineH: Float = 12f, startIdx: Int = 0): List<CharBox> {
        return text.mapIndexed { i, ch ->
            val l = left + i * charW
            CharBox(startIdx + i, ch, l, top, l + charW, top + lineH)
        }
    }

    @Test
    fun pureRightColumnSelectionDoesNotMisorderShortLastLineToTheEnd() {
        // 只选右栏：3 行长句 + 1 个短末行（宽度 < 42%，旧版会被误判为第二栏排到最末尾）
        val chars = mutableListOf<CharBox>()
        var idx = 0
        for (r in 0 until 3) {
            val line = "Line number $r with several words here"
            val cs = rowChars(line, 310f, 100f + r * 20f, startIdx = idx)
            chars.addAll(cs); idx += cs.size
        }
        val shortLine = "End."
        chars.addAll(rowChars(shortLine, 310f, 160f, startIdx = idx))
        val lines = ReadingFlowCore.buildVisualLinesText(chars, emptyList(), 0, chars.size)
        assertEquals(4, lines.size)
        assertEquals("End.", lines.last())
        assertTrue(lines[0].startsWith("Line number 0"))
    }

    @Test
    fun crossColumnGutterStillOrdersLeftColumnBeforeRightColumn() {
        val chars = mutableListOf<CharBox>()
        var idx = 0
        for (r in 0 until 4) {
            val cs = rowChars("Left column line $r text content", 40f, 200f + r * 20f, startIdx = idx)
            chars.addAll(cs); idx += cs.size
        }
        for (r in 0 until 3) {
            val cs = rowChars("Right column line $r text", 320f, 100f + r * 20f, startIdx = idx)
            chars.addAll(cs); idx += cs.size
        }
        val lines = ReadingFlowCore.buildVisualLinesText(chars, emptyList(), 0, chars.size)
        assertEquals(7, lines.size)
        assertTrue(lines[0].startsWith("Left column"))
        assertTrue(lines[3].startsWith("Left column"))
        assertTrue(lines[4].startsWith("Right column"))
    }

    @Test
    fun bridgeRectsKeepsInputReadingOrderAndNeverBridgesNarrowColumnGutter() {
        // 窄栏间距：左栏行 x=40..292，右栏行 x=310..560（间隙 18pt），Y 差仅 17pt
        val left = floatArrayOf(40f, 100f, 292f, 112f)
        val rightSameY = floatArrayOf(310f, 117f, 560f, 129f)
        assertTrue(ReadingFlowCore.bridgeRectsForRowBoxes(listOf(left, rightSameY), emptyList()).isEmpty())

        // 纯按 Y 顺序输入颠倒的右栏多行（阅读顺序 [y144, y122, y100] 必须保持原输入阅读顺序，不倒序配对）
        val rTop = floatArrayOf(310f, 100f, 520f, 112f)
        val rMid = floatArrayOf(310f, 117f, 520f, 129f)
        val rBot = floatArrayOf(310f, 134f, 520f, 146f)
        assertEquals(2, ReadingFlowCore.bridgeRectsForRowBoxes(listOf(rTop, rMid, rBot), emptyList()).size)
        assertEquals(0, ReadingFlowCore.bridgeRectsForRowBoxes(listOf(rBot, rMid, rTop), emptyList()).size)

        // 同栏连续两行正常桥接
        val nextLeft = floatArrayOf(40f, 117f, 200f, 129f)
        assertEquals(1, ReadingFlowCore.bridgeRectsForRowBoxes(listOf(left, nextLeft), emptyList()).size)
    }

    @Test fun wrappedTailThenHeadOnSingleColumnStaysInReadingOrder() {
        val chars = (0..5).flatMap { row ->
            rowChars("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ", 32f, 50f + row * 18f, startIdx = row * 52)
        }
        val selection = (45..56).toList()
        val lines = ReadingFlowCore.buildVisualLinesText(chars, selection, 45, 57)
        assertEquals(listOf("TUVWXYZ", "abcde"), lines)
        assertEquals("Results. Next step", ReadingFlowCore.joinWrappedLines(listOf("Results.", "Next step")))
    }

    @Test fun alignedColumnsNeverInterleaveOrPaintOverTheGutter() {
        val rows = (0..3).flatMap { row ->
            val y = 40f + row * 20f
            rowChars("first column", 40f, y, startIdx = row * 25) +
                rowChars("second column", 260f, y, startIdx = row * 25 + 12)
        }
        val lines = ReadingFlowCore.buildVisualLinesText(rows, emptyList(), 0, rows.size)
        assertEquals(List(4) { "first column" } + List(4) { "second column" }, lines)
        val boxes = rows.map { com.guzifeng.oppowrite.pdf.PtBox(it.left, it.top, it.right, it.bottom) }
        val result = com.guzifeng.oppowrite.pdf.StrokeTextCore.recognizeCore(boxes,
            listOf(floatArrayOf(42f, 46f), floatArrayOf(349f, 46f)), 10f)!!
        assertEquals(2, result.lineRects.size)
        assertTrue(result.lineRects[0][2] < result.lineRects[1][0])
    }
}
