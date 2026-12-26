package com.guzifeng.oppowrite

import android.graphics.PointF
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.ui.reader.SideNotePadView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class InkStrokeAspectTest {

    @Test
    fun strokeRefAspectSurvivesDatabaseJsonRoundTrip() {
        val s = InkStroke(0xFF007AFF.toInt(), 2.6f, mutableListOf(PointF(0.1f, 0.2f), PointF(0.5f, 0.6f)), true, 1.63f)
        val old = InkStroke(0xFF1D2430.toInt(), 2.0f, mutableListOf(PointF(10f, 20f), PointF(30f, 40f)), false, 0f)
        val json = IndexDatabase.encodeStrokes(listOf(s, old))
        val decoded = IndexDatabase.decodeStrokes(json)
        assertEquals(2, decoded.size)
        assertTrue(decoded[0].isNormalized)
        assertEquals(1.63f, decoded[0].refAspect, 0.001f)
        assertEquals(0f, decoded[1].refAspect, 0.001f) // 旧数据无 ar 字段兼容
        assertEquals(0.5f, decoded[0].points[1].x, 1e-5f)
    }

    @Test
    fun fitStrokesIntoBoardPreservesCircleAspectRatioOnWideCanvas() {
        // 原画布 260x160 (aspect=1.625)，写一个物理上宽高相等的圆（半径归一化后 rx=0.1, ry=0.1*aspect）
        val ar = 1.625f
        val cx = 0.5f; val cy = 0.5f
        val rx = 0.1f; val ry = 0.1f * ar
        val circlePts = (0 until 32).map { i ->
            val a = (2 * Math.PI * i / 32).toFloat()
            PointF(cx + rx * kotlin.math.cos(a), cy + ry * kotlin.math.sin(a))
        }.toMutableList()
        val circle = InkStroke(0xFF000000.toInt(), 2.6f, circlePts, true, ar)

        // 拖宽右栏后目标宽高比变为 3.4（或预览框 3.0）
        val fitted = SideNotePadView.fitStrokesIntoBoard(listOf(circle), targetAspect = 3.4f)
        val pts = fitted[0].points
        val wSpanPx = (pts.maxOf { it.x } - pts.minOf { it.x }) * 3.4f
        val hSpanPx = pts.maxOf { it.y } - pts.minOf { it.y }
        assertEquals(wSpanPx, hSpanPx, hSpanPx * 0.02f) // 物理宽度==物理高度，圆不被拉成椭圆
        assertEquals(3.4f, fitted[0].refAspect, 1e-4f)
    }
}
