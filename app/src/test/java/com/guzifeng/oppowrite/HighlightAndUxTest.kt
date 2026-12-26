package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.StrokeTextCore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HighlightAndUxTest {

    private fun loadPageBoxes(): Pair<List<PtBox>, String> {
        val stream = javaClass.classLoader!!.getResourceAsStream("fixtures/mixed_cn_math.pdf")
            ?: throw IllegalStateException("fixture pdf missing")
        val bytes = stream.use { it.readBytes() }
        PDDocument.load(bytes).use { doc ->
            val model = PdfEngine.extractSinglePageTextWithPdfBox(doc, 0, 595f, 842f)
            assertNotNull(model)
            model!!
            return model.chars.map { PtBox(it.left, it.top, it.right, it.bottom) } to model.text
        }
    }

    /** 字符框被任意高亮矩形覆盖的面积占比。 */
    private fun coverageRatio(b: PtBox, rects: List<FloatArray>): Float {
        var covered = 0f
        for (r in rects) {
            val l = maxOf(b.left, r[0])
            val t = maxOf(b.top, r[1])
            val rr = minOf(b.right, r[2])
            val bb = minOf(b.bottom, r[3])
            if (rr > l && bb > t) covered += (rr - l) * (bb - t)
        }
        return (covered / (b.height * (b.right - b.left).coerceAtLeast(0.5f))).coerceAtMost(1f)
    }

    private fun makeStroke(x0: Float, x1: Float, baseY: Float, wobblePt: Float = 2.5f): List<FloatArray> {
        val pts = ArrayList<FloatArray>()
        val steps = 40
        for (i in 0..steps) {
            val f = i.toFloat() / steps
            val x = x0 + (x1 - x0) * f
            // 模拟手写笔划横线时的平滑上下抖动
            val y = baseY + kotlin.math.sin(f * Math.PI.toFloat() * 5f) * wobblePt
            pts.add(floatArrayOf(x, y))
        }
        return pts
    }

    @Test
    fun mixedChineseItalicA_strokeNeverSkipsLettersOrA() {
        val (boxes, _) = loadPageBoxes()
        // 第一行 y 约 187~203.5，中心 ~195.2；划「一组值使 A 为 1，则称这组」对应 X 70 -> 234
        for (offsetY in listOf(-3f, 0f, 3f)) {
            val stroke = makeStroke(70f, 234f, 195f + offsetY)
            val res = StrokeTextCore.recognizeCore(boxes, stroke, brushWidthPt = 14f)
            assertNotNull(res)
            res!!
            // 区间内非空格字（包括斜体大写 A、数字 1、所有汉字）都必须在选区和高亮内
            val expected = boxes.filter {
                it.centerX in 71f..233f && kotlin.math.abs(it.centerY - 195f) < 8f && it.height > 2f
            }
            assertTrue("expected chars non-empty", expected.isNotEmpty())
            val selected = res.orderedIndices.toSet()
            for (b in expected) {
                val idx = boxes.indexOf(b)
                assertTrue("选区不应漏掉字符 idx=$idx", selected.contains(idx))
                val ratio = coverageRatio(b, res.lineRects)
                assertTrue("高亮不应跳过字符，覆盖率=$ratio，box=($b)", ratio >= 0.6f)
            }
            // 同行选区应连成连续高亮带（不为中间小字母挖洞拆成两段）
            assertEquals("同一行划过应合并为连续一条高亮矩形", 1, res.lineRects.size)
        }
    }

    @Test
    fun englishSentenceWithManyLetterA_strokeNeverSkipsAnyA() {
        val (boxes, _) = loadPageBoxes()
        // 第 3 行英文：y 中心约 264，x 从 60 划到 485，包含 10 余个字母 a/A
        for (offsetY in listOf(-4f, 0f, 4f)) {
            val stroke = makeStroke(60.5f, 484f, 264f + offsetY, wobblePt = 3f)
            val res = StrokeTextCore.recognizeCore(boxes, stroke, brushWidthPt = 14f)
            assertNotNull(res)
            res!!
            val expected = boxes.filter {
                it.centerX in 62f..482f && kotlin.math.abs(it.centerY - 264f) < 10f
            }
            val selected = res.orderedIndices.toSet()
            var checkedA = 0
            for (b in expected) {
                val idx = boxes.indexOf(b)
                assertTrue("英文选区漏字 idx=$idx", selected.contains(idx))
                assertTrue("英文高亮跳字覆盖率=${coverageRatio(b, res.lineRects)}", coverageRatio(b, res.lineRects) >= 0.6f)
            }
            // 检查覆盖的英文字母（排除字符间正常空格，因为空格也是字符流成员已被上述覆盖验证）
            assertTrue(expected.size > 60)
        }
    }

    @Test
    fun outOfOrderCharacterStream_doesNotBreakOrSkipLetterA() {
        val (boxes, _) = loadPageBoxes()
        // 模拟 PDF 字符流乱序：把第 3 行所有小写 'a' 对应的框移动到列表末尾（下标不再连续夹在单词里）
        val row3 = boxes.filter { kotlin.math.abs(it.centerY - 264f) < 10f }
        val row3A = row3.filterIndexed { i, _ -> i % 5 == 1 } // 抽出部分字母框挪到尾部
        val reordered = boxes.filterNot { row3A.contains(it) } + row3A

        val stroke = makeStroke(60.5f, 484f, 264f, wobblePt = 2f)
        val res = StrokeTextCore.recognizeCore(reordered, stroke, brushWidthPt = 14f)
        assertNotNull(res)
        res!!
        val selected = res.orderedIndices.toSet()
        for (b in row3) {
            val idx = reordered.indexOf(b)
            assertTrue("乱序字符流漏字：index=$idx", selected.contains(idx))
            assertTrue("乱序字符流高亮框漏字：coverage=${coverageRatio(b, res.lineRects)}", coverageRatio(b, res.lineRects) >= 0.5f)
        }
    }

    @Test
    fun exportRealPdfVerificationRectsForVisualCheck() {
        val (boxes, _) = loadPageBoxes()
        val s1 = StrokeTextCore.recognizeCore(boxes, makeStroke(70f, 234f, 195f, 2.5f), 14f)!!
        val s2 = StrokeTextCore.recognizeCore(boxes, makeStroke(61f, 297f, 224f, 2.5f), 14f)!!
        val s3 = StrokeTextCore.recognizeCore(boxes, makeStroke(60.5f, 484f, 264f, 3f), 14f)!!
        val sb = StringBuilder()
        sb.append("{\"r1\":[")
        s1.lineRects.forEachIndexed { i, r -> if (i > 0) sb.append(","); sb.append("[${r[0]},${r[1]},${r[2]},${r[3]}]") }
        sb.append("],\"r2\":[")
        s2.lineRects.forEachIndexed { i, r -> if (i > 0) sb.append(","); sb.append("[${r[0]},${r[1]},${r[2]},${r[3]}]") }
        sb.append("],\"r3\":[")
        s3.lineRects.forEachIndexed { i, r -> if (i > 0) sb.append(","); sb.append("[${r[0]},${r[1]},${r[2]},${r[3]}]") }
        sb.append("]}")
        File(System.getProperty("java.io.tmpdir"), "inkindex_verify_rects.json").writeText(sb.toString())
        println("Visual check rects written: ${sb}")
    }

    @Test
    fun mergeLineBoxes_randomShufflesProduceIdenticalGroupCount() {
        // 构造 60 个高矮不一（top 交错 0.5~4pt）、X 连续的字符框：旧非传递比较器下输入顺序不同会导致分组数漂移
        val base = ArrayList<FloatArray>()
        for (i in 0 until 60) {
            val top = 100f + ((i * 7) % 9) * 0.55f
            base.add(floatArrayOf(50f + i * 6.2f, top, 50f + i * 6.2f + 5.4f, top + 10f - (i % 3)))
        }
        val baselineCount = com.guzifeng.oppowrite.data.PageTextModel.mergeLineBoxesPt(base, bridgeSelectedGaps = true).size
        val rnd = java.util.Random(42)
        repeat(30) {
            val shuffled = base.shuffled(rnd)
            val c = com.guzifeng.oppowrite.data.PageTextModel.mergeLineBoxesPt(shuffled, bridgeSelectedGaps = true).size
            assertEquals("不同输入顺序下视觉行合并数量必须恒定（全序稳定）", baselineCount, c)
        }
        // bridgeSelectedGaps=true 时，间距 0.8pt 的 60 个连续字应合并为 1 整条（不挖洞）
        assertEquals(1, baselineCount)
    }
}
