package com.guzifeng.oppowrite

import android.graphics.RectF
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.NoteClassifier
import com.guzifeng.oppowrite.data.NoteFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 原生简页三栏集成契约单测：
 * - 主 Activity 接入左栏 ReaderRailView、右栏 ReaderNoteRailView 与三圆圈顶栏；
 * - 右侧独立笔记（quads 为空）不画到 PDF 页面上；
 * - 预览与书写只保留手写/富文本，不含「清空」字样。
 */
class JianyeIntegrationContractTest {

    private fun projectFile(rel: String): File {
        val a = File(rel)
        if (a.exists()) return a
        val b = File("app/$rel")
        return b
    }

    @Test
    fun mainActivityIntegratesNativeThreePane() {
        val src = projectFile("src/main/java/com/guzifeng/oppowrite/MainActivity.kt").readText()
        assertTrue(src.contains("ReaderTopBarView"))
        assertTrue(src.contains("ReaderRailView"))
        assertTrue(src.contains("ReaderNoteRailView"))
        assertTrue(src.contains("onLightClose") && src.contains("onLightMinimize") && src.contains("onLightFullscreen"))
        assertTrue(src.contains("PageThumbnailLoader"))
        assertTrue(src.contains("OutlineParser"))
        assertTrue(src.contains("it.quads.isNotEmpty()"))
        assertFalse(src.contains("☰ 文献"))
    }

    @Test
    fun independentNoteDoesNotPolluteHighlightListAndOnlyHasTwoFormats() {
        val standaloneInk = InkIndex(
            docHash = "d", seqNo = 1, pageIndex = 0,
            quads = emptyList(),
            inkStrokes = mutableListOf(InkStroke(0xFF007AFF.toInt(), 2.6f, mutableListOf(), true)),
            lastFormat = NoteFormat.INK
        )
        val hlWithRich = InkIndex(
            docHash = "d", seqNo = 2, pageIndex = 0,
            quads = listOf(RectF(10f, 10f, 50f, 20f)),
            noteRichHtml = "<b>定理</b>",
            lastFormat = NoteFormat.RICH
        )
        // 模拟 MainActivity 传给 PdfPageView 的高亮过滤条件
        val pageHighlights = listOf(standaloneInk, hlWithRich).filter { it.quads.isNotEmpty() }
        assertTrue(pageHighlights.size == 1 && pageHighlights[0].indexId == hlWithRich.indexId)

        assertTrue(NoteClassifier.isHandwriting(standaloneInk))
        assertFalse(NoteClassifier.isHandwriting(hlWithRich))
        assertTrue(NoteClassifier.hasRichNote(hlWithRich))
    }

    @Test
    fun noClearLabelOrExtraFormatsInNewPanes() {
        val files = listOf(
            "src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderNoteRailView.kt",
            "src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderRailView.kt",
            "src/main/java/com/guzifeng/oppowrite/ui/reader/SideNotePadView.kt",
            "src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderTopBarView.kt"
        )
        for (rel in files) {
            val s = projectFile(rel).readText()
            assertFalse("$rel 不得出现「清空」二字", s.contains("清空"))
            assertFalse("$rel 不得出现 emoji 文案标签", s.contains("📝") || s.contains("✏️"))
        }
    }
}
