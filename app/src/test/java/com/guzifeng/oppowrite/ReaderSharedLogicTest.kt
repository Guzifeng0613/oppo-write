package com.guzifeng.oppowrite

import android.graphics.RectF
import com.guzifeng.oppowrite.data.DocBookmark
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.NoteClassifier
import com.guzifeng.oppowrite.data.NoteFormat
import com.guzifeng.oppowrite.data.NoteTag
import com.guzifeng.oppowrite.data.OutlineLogic
import com.guzifeng.oppowrite.data.OutlineNode
import com.guzifeng.oppowrite.data.ReaderMetaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSharedLogicTest {

    private fun sampleOutline() = listOf(
        OutlineNode("k1", "第 1 章", 0, 0, listOf(
            OutlineNode("k1-1", "1.1 定义", 2, 1),
            OutlineNode("k1-2", "1.2 性质", 5, 1)
        )),
        OutlineNode("k2", "第 2 章", 8, 0, listOf(
            OutlineNode("k2-1", "2.1 定理", 9, 1)
        ))
    )

    @Test
    fun outlineFlattenRespectsExpandedKeys() {
        val nodes = sampleOutline()
        assertEquals(2, OutlineLogic.flatten(nodes, emptySet()).size)
        val oneOpen = OutlineLogic.flatten(nodes, setOf("k1"))
        assertEquals(4, oneOpen.size)
        assertEquals(5, OutlineLogic.allKeys(nodes).size)
        assertEquals(setOf("k1", "k2"), OutlineLogic.topLevelKeys(nodes))
    }

    @Test
    fun outlineActiveKeyTracksCurrentPage() {
        val nodes = sampleOutline()
        assertEquals("k1", OutlineLogic.activeKeyForPage(nodes, 1))
        assertEquals("k1-1", OutlineLogic.activeKeyForPage(nodes, 3))
        assertEquals("k2-1", OutlineLogic.activeKeyForPage(nodes, 12))
    }

    private fun item(
        id: String,
        page: Int,
        ink: Boolean = false,
        rich: String = "",
        text: String = ""
    ) = InkIndex(
        indexId = id,
        docHash = "doc",
        seqNo = 1,
        pageIndex = page,
        quads = listOf(RectF(10f, 10f, 50f, 20f)),
        inkStrokes = if (ink) mutableListOf(InkStroke(0xFF000000.toInt(), 2.5f, mutableListOf())) else mutableListOf(),
        noteRichHtml = rich,
        noteText = text,
        lastFormat = if (ink) NoteFormat.INK else if (rich.isNotBlank()) NoteFormat.RICH else NoteFormat.TEXT
    )

    @Test
    fun noteClassifierOnlyKeepsInkAndRichFormats() {
        val inkItem = item("a", 1, ink = true)
        val richItem = item("b", 1, rich = "<p>你好 <b>世界</b></p>")
        val textItem = item("c", 2, text = "旧文本笔记兼容")
        val pureHl = item("d", 2)
        val all = listOf(inkItem, richItem, textItem, pureHl)

        assertEquals("手写", NoteClassifier.badgeLabel(inkItem))
        assertEquals("富文本", NoteClassifier.badgeLabel(richItem))
        assertEquals("富文本", NoteClassifier.badgeLabel(textItem))

        val allRes = NoteClassifier.filter(all, NoteClassifier.NoteFilter.ALL)
        assertEquals(4, allRes.size)

        val inkRes = NoteClassifier.filter(all, NoteClassifier.NoteFilter.INK)
        assertEquals(listOf("a"), inkRes.map { it.indexId })

        val richRes = NoteClassifier.filter(all, NoteClassifier.NoteFilter.RICH)
        assertEquals(setOf("b", "c"), richRes.map { it.indexId }.toSet())

        assertEquals(listOf("c"), NoteClassifier.filter(all, NoteClassifier.NoteFilter.RICH, pageIndex = 2, tagId = "t1") { if (it.indexId == "c") "t1" else null }.map { it.indexId })
        assertEquals("你好 世界", NoteClassifier.stripHtml("<p>你好 <b>世界</b></p>"))
    }

    @Test
    fun metaStoreJsonRoundTripIsLossless() {
        val bms = listOf(DocBookmark("b1", 0, "第一章 命题", 100L), DocBookmark("b2", 4, "习题", 200L))
        val decoded = ReaderMetaStore.decodeBookmarks(ReaderMetaStore.encodeBookmarks(bms))
        assertEquals(bms, decoded)

        val tags = listOf(NoteTag("t1", "重点", 0xFF007AFF.toInt()), NoteTag("t2", "错题", 0xFFE5484D.toInt()))
        assertEquals(tags, ReaderMetaStore.decodeTags(ReaderMetaStore.encodeTags(tags)))

        val map = mapOf("idx1" to "t1", "idx2" to "t2")
        assertEquals(map, ReaderMetaStore.decodeStringMap(ReaderMetaStore.encodeStringMap(map)))
        assertFalse(NoteClassifier.stripHtml("  ").isNotEmpty())
        assertNull(OutlineLogic.activeKeyForPage(sampleOutline(), -1))
        assertTrue(true)
    }
}
