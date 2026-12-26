package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.ui.reader.SideNotePadView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class InkStrokeAspectTest {

    @Test
    fun strokeRefAspectAndMetaSurviveDatabaseJsonRoundTrip() {
        val s = InkStroke(0xFF007AFF.toInt(), 2.6f, mutableListOf(), isNormalized = true, refAspect = 1.63f)
        val old = InkStroke(0xFF1D2430.toInt(), 2.0f, mutableListOf(), isNormalized = false, refAspect = 0f)
        val json = IndexDatabase.encodeStrokes(listOf(s, old))
        assertTrue(json.contains("\"ar\""))
        val decoded = IndexDatabase.decodeStrokes(json)
        assertEquals(2, decoded.size)
        assertTrue(decoded[0].isNormalized)
        assertEquals(1.63f, decoded[0].refAspect, 0.001f)
        assertEquals(0xFF007AFF.toInt(), decoded[0].color)
        assertEquals(0f, decoded[1].refAspect, 0.001f) // 旧数据无 ar 字段向后兼容
    }

    @Test
    fun fitNormalizedCoordsPreservesCircleAspectRatioOnWideCanvas() {
        // 原画布 aspect=1.625，画一个物理圆：nx 半径 0.1，ny 半径 0.1*aspect（物理像素半径相等）
        val ar = 1.625f
        val circle = (0 until 32).map { i ->
            val a = (2.0 * Math.PI * i / 32).toFloat()
            floatArrayOf(0.5f + 0.1f * cos(a), 0.5f + (0.1f * ar) * sin(a))
        }
        val targetAspect = 3.4f
        val fitted = SideNotePadView.fitNormalizedCoords(listOf(circle), listOf(ar), targetAspect)[0]
        val wSpanPx = (fitted.maxOf { it[0] } - fitted.minOf { it[0] }) * targetAspect
        val hSpanPx = fitted.maxOf { it[1] } - fitted.minOf { it[1] }
        assertTrue("圆映射后高度应明显大于 0", hSpanPx > 0.05f)
        assertEquals("映射后物理宽度 == 物理高度（圆不变形）", wSpanPx, hSpanPx, hSpanPx * 0.02f)
        // 中心保持在画布中心 (0.5, 0.5)
        val cx = (fitted.maxOf { it[0] } + fitted.minOf { it[0] }) * 0.5f
        val cy = (fitted.maxOf { it[1] } + fitted.minOf { it[1] }) * 0.5f
        assertEquals(0.5f, cx, 0.01f)
        assertEquals(0.5f, cy, 0.01f)
    }

    @Test
    fun fitNormalizedCoordsLegacyZeroAspectUsesTargetAspectWithoutCrash() {
        val legacy = listOf(floatArrayOf(0.2f, 0.3f), floatArrayOf(0.6f, 0.8f))
        val fitted = SideNotePadView.fitNormalizedCoords(listOf(legacy), listOf(0f), targetAspect = 1.6f)[0]
        assertEquals(2, fitted.size)
        for (p in fitted) {
            assertTrue(p[0] in 0f..1f)
            assertTrue(p[1] in 0f..1f)
        }
    }
}
