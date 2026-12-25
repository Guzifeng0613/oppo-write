package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.reader.SideNotePadView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoteRailLogicTest {
    @Test
    fun eraserSegmentHitTestWorks() {
        assertTrue(SideNotePadView.segmentHit(5f, 6f, 0f, 0f, 10f, 10f, 2f))
        assertFalse(SideNotePadView.segmentHit(20f, 20f, 0f, 0f, 10f, 10f, 2f))
        assertTrue(SideNotePadView.segmentHit(0f, 0f, 0f, 0f, 0f, 0f, 1f))
    }

    @Test
    fun noteRailKeepsOnlyRichAndInkWithoutClearLabel() {
        val f = listOf(
            File("app/src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderNoteRailView.kt"),
            File("src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderNoteRailView.kt")
        ).firstOrNull { it.exists() } ?: return
        val src = f.readText()
        assertTrue(src.contains("手写") && src.contains("富文本"))
        assertTrue(src.contains("全部") && src.contains("橡皮"))
        assertFalse("预览和书写 UI 文案中不得出现「清空」二字", src.contains("清空"))
        assertFalse(src.contains("纯荧光标注"))
    }
}
