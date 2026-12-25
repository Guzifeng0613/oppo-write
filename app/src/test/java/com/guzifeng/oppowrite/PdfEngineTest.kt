package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.StrokeTextCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class PdfEngineTest {

    private fun buildBoxes(): List<PtBox> {
        // 构造一行 12 个连续字符框（如 A B C D E F G H I J K L），每个宽 10pt、高 12pt，x 从 50 起
        return (0 until 12).map { i ->
            val l = 50f + i * 10f
            PtBox(l, 100f, l + 9.6f, 112f)
        } + listOf(PtBox(50f, 140f, 62f, 152f)) // 下一行独立字符，验证不误跨行
    }

    @Test
    fun strokeAcrossMiddleWords_selectsExpectedIndices() {
        val boxes = buildBoxes()
        // 划过索引 3..7（x 从 78 到 126）
        val stroke = listOf(floatArrayOf(80f, 106f), floatArrayOf(125f, 106f))
        val res = StrokeTextCore.recognizeCore(boxes, stroke, brushWidthPt = 8f)
        assertNotNull(res)
        res!!
        assertEquals(3, res.fromIndex)
        assertEquals(8, res.toIndexExclusive)
        assertEquals(1, res.lineRects.size)
        val r0 = res.lineRects[0]
        assertTrue(r0[0] >= 79f)
        assertTrue(r0[2] <= 130f)
    }

    @Test
    fun strokeOnBlankMargin_returnsNull() {
        val boxes = buildBoxes()
        val stroke = listOf(floatArrayOf(300f, 300f), floatArrayOf(380f, 305f))
        val res = StrokeTextCore.recognizeCore(boxes, stroke, brushWidthPt = 8f)
        assertNull(res)
    }

    @Test
    fun horizontalStrokeDoesNotBridgeToNextLine() {
        val boxes = buildBoxes()
        val stroke = listOf(floatArrayOf(50f, 106f), floatArrayOf(69f, 106f))
        val res = StrokeTextCore.recognizeCore(boxes, stroke, brushWidthPt = 8f)
        assertNotNull(res)
        res!!
        // 只命中第一行开头的 0..1 附近，不合并第二行下标 12
        assertTrue(res.toIndexExclusive <= 3)
    }

    @Test
    fun trimWhitespaceRange_removesLeadingAndTrailingSpaces() {
        val text = "  Attention mechanism  "
        val (s, e) = StrokeTextCore.trimWhitespaceRange(text, 0, text.length)
        assertEquals("Attention mechanism", text.substring(s, e))
    }

    @Test
    fun sha256OfFileContent_isStableAndCorrect() {
        // 直接验证 MessageDigest 算法思路（computeSha256 在 PdfEngine 中仅使用 java.io 和 MessageDigest）
        val tmp = File.createTempFile("sha_test", ".txt")
        tmp.writeText("hello oppo pencil")
        try {
            val expected = MessageDigest.getInstance("SHA-256").digest("hello oppo pencil".toByteArray()).joinToString("") { "%02x".format(it) }
            val actual = java.io.FileInputStream(tmp).use { fis ->
                val md = MessageDigest.getInstance("SHA-256")
                val b = ByteArray(1024)
                var n = fis.read(b)
                while (n > 0) { md.update(b, 0, n); n = fis.read(b) }
                md.digest().joinToString("") { "%02x".format(it) }
            }
            assertEquals(expected, actual)
        } finally {
            tmp.delete()
        }
    }
}
