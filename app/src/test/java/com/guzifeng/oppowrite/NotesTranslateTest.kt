package com.guzifeng.oppowrite

import android.graphics.RectF
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.ui.popup.MarkdownCore
import com.guzifeng.oppowrite.ui.popup.MarkdownSpanType
import com.guzifeng.oppowrite.translate.LocalLexiconEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C 组：离线词典 / Markdown 解析核心 / 批注非空判定 单元测试。 */
class NotesTranslateTest {

    //region 本地离线词典
    @Test
    fun lexicon_entryCount_atLeast450() {
        assertTrue("词典词条数应 >= 450，实际 ${LocalLexiconEngine.entryCount}", LocalLexiconEngine.entryCount >= 450)
    }

    @Test
    fun translate_neuralNetwork_containsChineseTerms() {
        val out = LocalLexiconEngine.translateText("A neural network is a deep model.")
        assertTrue(out.contains("神经"))
        assertTrue(out.contains("网络"))
    }

    @Test
    fun translate_machineLearning_phrasePriority() {
        val out = LocalLexiconEngine.translateText("Machine learning methods improve accuracy.")
        // 短语应整体命中「机器学习」，而不是拆成单字词
        assertTrue(out.contains("机器学习"))
    }

    @Test
    fun translate_differentSentencesProduceDifferentOutput() {
        val a = LocalLexiconEngine.translateText("We train a neural network with gradient descent.")
        val b = LocalLexiconEngine.translateText("The dataset contains many images for classification.")
        assertNotEquals(a, b)
        assertTrue(a.isNotBlank())
        assertTrue(b.isNotBlank())
    }

    @Test
    fun translate_emptyInput_returnsHint() {
        val out = LocalLexiconEngine.translateText("   ")
        assertTrue(out.isNotBlank())
    }
    //endregion

    //region Markdown 纯 Kotlin 解析核心
    @Test
    fun markdown_headingRange_isAccurate() {
        val md = "# Heading\n**bold** word `code`"
        val specs = MarkdownCore.computeSpans(md)
        val h1 = specs.first { it.type == MarkdownSpanType.H1 }
        assertEquals(2, h1.start)
        assertEquals(9, h1.end)
    }

    @Test
    fun markdown_boldRange_isAccurate() {
        val md = "# Heading\n**bold** word `code`"
        val specs = MarkdownCore.computeSpans(md)
        val bold = specs.first { it.type == MarkdownSpanType.BOLD }
        assertEquals(12, bold.start)
        assertEquals(16, bold.end)
    }

    @Test
    fun markdown_inlineCodeRange_isAccurate() {
        val md = "# Heading\n**bold** word `code`"
        val specs = MarkdownCore.computeSpans(md)
        val code = specs.first { it.type == MarkdownSpanType.CODE }
        assertEquals(25, code.start)
        assertEquals(29, code.end)
    }

    @Test
    fun markdown_strikeAndQuoteAreParsed() {
        val md = "~~old~~\n> quoted line"
        val specs = MarkdownCore.computeSpans(md)
        assertTrue(specs.any { it.type == MarkdownSpanType.STRIKE })
        assertTrue(specs.any { it.type == MarkdownSpanType.QUOTE })
    }
    //endregion

    //region InkIndex.hasAnyNote()
    @Test
    fun hasAnyNote_initialFalse_thenTrue_thenFalse() {
        val idx = InkIndex(docHash = "test-hash", seqNo = 1, pageIndex = 0, quads = listOf(RectF()))
        assertFalse(idx.hasAnyNote())

        idx.noteText = "some note"
        assertTrue(idx.hasAnyNote())

        idx.noteText = ""
        assertFalse(idx.hasAnyNote())
    }

    @Test
    fun hasAnyNote_imageAndInkCountAsNote() {
        val idx = InkIndex(docHash = "h", seqNo = 2, pageIndex = 1, quads = listOf(RectF()))
        assertFalse(idx.hasAnyNote())
        idx.imagePaths.add("/fake/path.jpg")
        assertTrue(idx.hasAnyNote())
    }
    //endregion
}
