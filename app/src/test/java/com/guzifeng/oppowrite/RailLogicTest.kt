package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.reader.OutlineParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RailLogicTest {
    @Test
    fun headingRecognitionMatchesLectureHeadings() {
        assertEquals(0, OutlineParser.headingLevelOf("3. 命题公式及其赋值"))
        assertEquals(1, OutlineParser.headingLevelOf("3.2 等值式与等价变换"))
        assertEquals(0, OutlineParser.headingLevelOf("第一章 离散数学基础"))
        assertEquals(0, OutlineParser.headingLevelOf("考点 3 逻辑联结词"))
        assertNull(OutlineParser.headingLevelOf("这是一个很长的普通正文句子，用来解释命题公式的定义和性质，不应该被识别成标题。"))
        assertNull(OutlineParser.headingLevelOf("3.14"))
    }

    @Test
    fun smartOutlineBuildsHierarchyFromPageFirstLines() {
        val pages = listOf(
            0 to "第一章 命题逻辑",
            1 to "1.1 命题与联结词",
            3 to "1.2 真值表",
            5 to "第二章 谓词逻辑",
            6 to "2.1 谓词与量词"
        )
        val tree = OutlineParser.buildSmartOutline(pages)
        assertEquals(2, tree.size)
        assertEquals("第一章 命题逻辑", tree[0].title)
        assertEquals(2, tree[0].children.size)
        assertEquals("1.2 真值表", tree[0].children[1].title)
        assertEquals(5, tree[1].pageIndex)
        assertTrue(tree[1].children.isNotEmpty())
    }
}
