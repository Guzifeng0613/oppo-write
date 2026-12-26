package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.StrokeTextCore
import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.ReadingFlowCore
import org.junit.Assert.*
import org.junit.Test

class WrapCalibrationTest {
    private fun makeLine(count: Int, startIdx: Int, top: Float, left: Float = 40f, charW: Float = 8f, h: Float = 12f): List<PtBox> =
        (0 until count).map { PtBox(left + it * charW, top, left + (it + 1) * charW, top + h) }

    @Test
    fun wrapFoldBackRightTailToNextLeftHeadProducesContinuousConnector() {
        // 第 1 行选右段 [380..480]，第 2 行选左段 [40..200]：正常跨行阅读折返
        val a = floatArrayOf(380f, 100f, 480f, 112f)
        val b = floatArrayOf(40f, 117f, 200f, 129f)
        val polys = ReadingFlowCore.flowBridgePolysForRowBoxes(listOf(a, b), emptyList())
        assertEquals("折返错位也必须生成行间连接带（旧版因水平错位拒绝桥接）", 1, polys.size)
        val p = polys[0]
        val topMidX = (p[0] + p[2]) * 0.5f
        val botMidX = (p[4] + p[6]) * 0.5f
        assertTrue("桥接上端应接上一行右端附近: $topMidX", topMidX > 420f)
        assertTrue("桥接下端应接下一行行首附近: $botMidX", botMidX < 110f)
        assertTrue("连接带纵向应覆盖行间隙", p[1] <= 112f && p[5] >= 117f)
        assertEquals(1, ReadingFlowCore.bridgeRectsForRowBoxes(listOf(a, b), emptyList()).size)
    }

    @Test
    fun crossColumnGutterNeverGetsDiagonalConnector() {
        val left = floatArrayOf(40f, 100f, 292f, 112f)
        val rightSameY = floatArrayOf(310f, 117f, 560f, 129f)
        assertTrue(ReadingFlowCore.flowBridgePolysForRowBoxes(listOf(left, rightSameY), emptyList()).isEmpty())
        assertTrue(ReadingFlowCore.bridgeRectsForRowBoxes(listOf(left, rightSameY), emptyList()).isEmpty())

        // 双栏整页字符下同样不得跨中缝连接左栏尾与右栏头
        val leftChars = (0 until 10).flatMap { r -> (0 until 25).map { c -> floatArrayOf(40f + c * 9f, 100f + r * 20f, 48f + c * 9f, 112f + r * 20f, (r * 25 + c).toFloat()) } }
        val rightChars = (0 until 10).flatMap { r -> (0 until 25).map { c -> floatArrayOf(310f + c * 9f, 100f + r * 20f, 318f + c * 9f, 112f + r * 20f, (250 + r * 25 + c).toFloat()) } }
        val leftTail = floatArrayOf(200f, 280f, 265f, 292f)
        val rightHead = floatArrayOf(310f, 100f, 420f, 112f)
        assertTrue(ReadingFlowCore.flowBridgePolysForRowBoxes(listOf(leftTail, rightHead), leftChars + rightChars).isEmpty())
    }

    @Test
    fun returnStrokeAcrossThreeLinesKeepsMiddleLineAndDoesNotStretchItOut() {
        val row1 = makeLine(40, 0, 100f)
        val row2 = makeLine(40, 40, 120f)
        val row3 = makeLine(40, 80, 140f)
        val boxes = row1 + row2 + row3
        // 从第 1 行 x≈240 划到 x≈320，再斜拉回第 3 行 x≈56 并划到 x≈150（长斜线贯穿中间第 2 行带）
        val pts = listOf(floatArrayOf(240f, 106f), floatArrayOf(320f, 106f), floatArrayOf(56f, 146f), floatArrayOf(150f, 146f))
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)
        assertNotNull(res)
        assertEquals("跨三行时中间第 2 行必须保留不能断行", 3, res!!.lineRects.size)
        // 中间行矩形 X 范围应来自中间行本身的字符边界，而非斜线任意插值溢出到负值
        val midRect = res.lineRects[1]
        assertTrue(midRect[0] >= 35f)
        assertTrue(midRect[2] <= 370f)
        assertTrue("第 1 行起点应从用户起划处右段开始", res.fromIndex > 15)
        assertTrue("终点应落在第 3 行右段", res.toIndexExclusive >= 80 + 10)
    }
}
