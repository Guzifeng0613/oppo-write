package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.NoteClassifier
import com.guzifeng.oppowrite.data.NoteFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NoteSaveStateTest {

    private fun projectFile(rel: String): File {
        val a = File(rel)
        return if (a.exists()) a else File("app/$rel")
    }

    @Test
    fun inkAndRichFormatsAreMutuallyExclusiveAfterSaveCleanup() {
        val inkOnly = InkIndex(docHash = "d", seqNo = 1, pageIndex = 0, quads = emptyList(),
            inkStrokes = mutableListOf(InkStroke(0xFF007AFF.toInt(), 2.6f, mutableListOf(), true)), lastFormat = NoteFormat.INK)
        assertTrue(NoteClassifier.isHandwriting(inkOnly))
        assertFalse(NoteClassifier.hasRichNote(inkOnly))

        // 模拟保存为富文本时清理 inkStrokes
        inkOnly.inkStrokes.clear()
        inkOnly.noteRichHtml = "<p>新的富文本内容</p>"
        inkOnly.noteText = "新的富文本内容"
        inkOnly.lastFormat = NoteFormat.RICH
        assertFalse(NoteClassifier.isHandwriting(inkOnly))
        assertTrue(NoteClassifier.hasRichNote(inkOnly))

        // 模拟保存为手写时清理 noteRichHtml/noteText
        inkOnly.inkStrokes.add(InkStroke(0xFF007AFF.toInt(), 2.6f, mutableListOf(), true))
        inkOnly.noteRichHtml = ""
        inkOnly.noteText = ""
        inkOnly.lastFormat = NoteFormat.INK
        assertTrue(NoteClassifier.isHandwriting(inkOnly))
        assertFalse(NoteClassifier.hasRichNote(inkOnly))
    }

    @Test
    fun saveRailHasSavingGuardFailureDialogAndNoDroppedInkQueue() {
        val rail = projectFile("src/main/java/com/guzifeng/oppowrite/ui/reader/ReaderNoteRailView.kt").readText()
        assertTrue(rail.contains("private var savingNote: Boolean = false"))
        assertTrue(rail.contains("fun onSaveFailure(message: String)"))
        assertTrue(rail.contains("正在保存…"))
        assertTrue(rail.contains("AlertDialog"))

        val activity = projectFile("src/main/java/com/guzifeng/oppowrite/MainActivity.kt").readText()
        assertFalse("关闭文档/销毁绝不能 clearPending 丢弃最后一笔", activity.contains("inkSaveQueue.clearPending()"))
        assertTrue(activity.contains("inkSaveQueue.flushAllNowAsync()"))
        assertTrue(activity.contains("noteSaveMutex"))
    }
}
