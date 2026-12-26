package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.ReadingFlowCore
import com.guzifeng.oppowrite.pdf.StrokeTextCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingFlowCoreTest {

    private fun makeRows(n: Int, startIdx: Int, top: Float, lineH: Float = 14f, left: Float = 50f, charW: Float = 7f): List<PtBox> {
        return (0 until n).map { i ->
            val l = left + i * charW
            PtBox(l, top, l + 6.5f, top + lineH)
        }
    }

    @Test
    fun crossLineStroke_keepsBothLinesAndDoesNotLoseTailLine() {
        // 3 行，每行 40 字，行距约 20pt（第 1 行 top=100 中心 107，第 2 行 top=120 中心 127，第 3 行 top=140 中心 147）
        val boxes = makeRows(40, 0, 100f) + makeRows(40, 40, 120f) + makeRows(40, 80, 140f)
        // 从第 1 行右侧 (x=220) 划到末尾再拐到第 2 行左侧到 x=200（典型换行划法）
        val pts = listOf(floatArrayOf(220f, 107f), floatArrayOf(330f, 107f), floatArrayOf(65f, 127f), floatArrayOf(205f, 127f))
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)
        assertNotNull(res)
        res!!
        // 两行都必须被保留并生成对应行包络（旧版会丢掉某一行只留 bestGroup）
        assertEquals(2, res.lineRects.size)
        assertTrue("终点应覆盖第 2 行右侧 x≈205 附近", res.toIndexExclusive >= 40 + 18)
        assertTrue("起点应在第 1 行右段而非整行最左", res.fromIndex > 15)
        assertTrue("起点不能大于终点", res.fromIndex < res.toIndexExclusive)
    }

    @Test
    fun threeLinesSweep_keepsMiddleLineToo() {
        val boxes = makeRows(30, 0, 100f) + makeRows(30, 30, 120f) + makeRows(30, 60, 140f)
        val pts = listOf(floatArrayOf(60f, 107f), floatArrayOf(260f, 107f), floatArrayOf(60f, 127f), floatArrayOf(260f, 127f), floatArrayOf(60f, 147f), floatArrayOf(180f, 147f))
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)!!
        assertEquals(3, res.lineRects.size)
        assertTrue(res.toIndexExclusive >= 60 + 15)
    }

    @Test
    fun wrappedEnglishHyphenAndSpaceJoin() {
        assertEquals("translation memory", ReadingFlowCore.joinWrappedLines(listOf("trans-", "lation", "memory")))
        assertEquals("deep learning model", ReadingFlowCore.joinWrappedLines(listOf("deep", "learning", "model")))
    }

    @Test
    fun wrappedChineseJoinsWithoutExtraSpaces() {
        assertEquals("注意力机制是序列建模的核心方法", ReadingFlowCore.joinWrappedLines(listOf("注意力机制是", "序列建模的核心方法")))
        assertEquals("结合 deep learning 模型", ReadingFlowCore.joinWrappedLines(listOf("结合 deep", "learning 模型")))
    }

    @Test
    fun bridgeRects_connectsAdjacentLinesButNeverCrossColumn() {
        // 同栏相邻两行，中间 5pt 行距缝：应生成桥接矩形连接缝隙
        val rows = listOf(floatArrayOf(50f, 100f, 350f, 112f), floatArrayOf(50f, 117f, 280f, 129f))
        val bridged = ReadingFlowCore.bridgeRectsPure(rows, listOf(true))
        assertEquals(1, bridged.size)
        assertTrue(bridged[0][1] <= 113f && bridged[0][3] >= 116f) // 覆盖行距空隙
        assertTrue(bridged[0][0] >= 50f && bridged[0][2] <= 280f)

        // 跨栏：左栏末尾 x=50..260 与右栏起始 x=310..520（横向分离 50pt）：绝不画跨栏斜桥
        val crossCol = listOf(floatArrayOf(50f, 100f, 260f, 112f), floatArrayOf(310f, 117f, 520f, 129f))
        assertTrue(ReadingFlowCore.bridgeRectsPure(crossCol, listOf(true)).isEmpty())

        // 跳行（中间隔了一整行未选文字，gap 很大）：不桥接
        val skipRow = listOf(floatArrayOf(50f, 100f, 350f, 112f), floatArrayOf(50f, 140f, 280f, 152f))
        assertTrue(ReadingFlowCore.bridgeRectsPure(skipRow, listOf(true)).isEmpty())
    }


    @Test
    fun twoColumnPage_detectsSeam() {
        val leftRows = (0 until 10).flatMap { makeRows(28, 0, 100f + it * 22f, lineH = 14f, left = 50f, charW = 7.5f) }
        val rightRows = (0 until 10).flatMap { makeRows(28, 0, 100f + it * 22f, lineH = 14f, left = 310f, charW = 7.5f) }
        val boxes = leftRows + rightRows
        val split = StrokeTextCore.detectColumnSplitX(boxes)
        assertNotNull("应检测到双栏中缝", split)
        assertTrue(split!! > 250f && split < 320f)
    }

    @Test
    fun crossColumnBottomLeftToTopRightOrdersLeftTailBeforeRightHeadInRects() {
        val leftRows = (0 until 10).flatMap { makeRows(28, 0, 100f + it * 22f, lineH = 14f, left = 50f, charW = 7.5f) }
        val rightRows = (0 until 10).flatMap { makeRows(28, 0, 100f + it * 22f, lineH = 14f, left = 310f, charW = 7.5f) }
        val boxes = leftRows + rightRows
        val pts = listOf(floatArrayOf(120f, 305f), floatArrayOf(240f, 305f), floatArrayOf(315f, 107f), floatArrayOf(430f, 107f))
        val res = StrokeTextCore.recognizeCore(boxes, pts, brushWidthPt = 12f)!!
        assertEquals(2, res.lineRects.size)
        assertTrue("左栏末行包络应排在右栏首行之前（阅读顺序）", res.lineRects[0][1] > res.lineRects[1][1])
    }
}
