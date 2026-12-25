package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.data.PageTextModel
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreLogicTest {
    @Test
    fun lineMerge_mergesAdjacentCharsOnSameLine() {
        val boxes = listOf(
            floatArrayOf(10f, 10f, 15f, 20f),
            floatArrayOf(15.5f, 10.2f, 20.5f, 20.2f),
            floatArrayOf(100f, 10f, 110f, 20f)
        )
        val merged = PageTextModel.mergeLineBoxesPt(boxes)
        assertEquals(2, merged.size)
    }
}
