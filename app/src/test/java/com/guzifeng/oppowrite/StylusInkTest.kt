package com.guzifeng.oppowrite

import android.view.MotionEvent
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.ink.BallpointStroke
import com.guzifeng.oppowrite.ink.Pt2
import com.guzifeng.oppowrite.ink.ShapeFitter
import com.guzifeng.oppowrite.ink.SnapResult
import com.guzifeng.oppowrite.ink.StrokeGeometry
import com.guzifeng.oppowrite.stylus.PalmRejectionGuard
import com.guzifeng.oppowrite.stylus.PenToolSwitcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class StylusInkTest {

    @Test
    fun palmGuardCore_rejectsPalmCooldownAndMultiFingerButAllowsPenAndCleanTouch() {
        assertFalse(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_STYLUS, 1.0f, true, now = 10_000L, pointerCount = 1
            )
        )
        assertFalse(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_ERASER, 1.0f, true, now = 10_000L, pointerCount = 1
            )
        )
        // 笔尖悬停冷却期内拒绝手指跟随
        assertTrue(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_FINGER, 5.0f, true, now = 10_000L, pointerCount = 1
            )
        )
        // 冷却期外宽触点 >= 9mm 判为手掌
        assertTrue(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_FINGER, 9.2f, false, now = 20_000L, pointerCount = 1
            )
        )
        // 模拟器 adb input 常见 widthMm=0 单指：不误杀正常手写路径
        assertFalse(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_FINGER, 0f, false, now = 20_000L, pointerCount = 1
            )
        )
        assertFalse(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_UNKNOWN, 0f, false, now = 20_000L, pointerCount = 1
            )
        )
        // 工具类型 PALM 即使 width=0 也拒绝；多指手指同时按下也拒绝
        assertTrue(
            PalmRejectionGuard.shouldRejectCore(
                PalmRejectionGuard.TOOL_TYPE_PALM, 0f, false, now = 20_000L, pointerCount = 1
            )
        )
        assertTrue(
            PalmRejectionGuard.shouldRejectCore(
                MotionEvent.TOOL_TYPE_FINGER, 4.0f, false, now = 20_000L, pointerCount = 2
            )
        )
    }

    @Test
    fun palmGuardCancelCore_onlyCancelsForRealPalmNotThinFinger() {
        assertTrue(PalmRejectionGuard.shouldCancelCore(PalmRejectionGuard.TOOL_TYPE_PALM, 0f))
        assertTrue(PalmRejectionGuard.shouldCancelCore(MotionEvent.TOOL_TYPE_FINGER, 11f))
        assertFalse(PalmRejectionGuard.shouldCancelCore(MotionEvent.TOOL_TYPE_FINGER, 6f))
        assertFalse(PalmRejectionGuard.shouldCancelCore(MotionEvent.TOOL_TYPE_STYLUS, 20f))
        // 自定义掌宽阈值在实例核心重载中生效
        assertFalse(
            PalmRejectionGuard.shouldRejectCoreWithThreshold(
                MotionEvent.TOOL_TYPE_FINGER, 10f, false, 1L, 1, thresholdMm = 12f
            )
        )
        assertTrue(
            PalmRejectionGuard.shouldRejectCoreWithThreshold(
                MotionEvent.TOOL_TYPE_FINGER, 12f, false, 1L, 1, thresholdMm = 12f
            )
        )
    }

    @Test
    fun penToolSwitcher_doubleClickTogglesPenAndEraserAndCyclesColors() {
        val changes = mutableListOf<ToolMode>()
        val switcher = PenToolSwitcher(initialMode = ToolMode.PEN) { changes.add(it) }
        assertEquals(ToolMode.PEN, switcher.currentMode)
        switcher.onDoubleClick()
        assertEquals(ToolMode.ERASER, switcher.currentMode)
        switcher.onDoubleClick()
        assertEquals(ToolMode.PEN, switcher.currentMode)
        assertEquals(listOf(ToolMode.ERASER, ToolMode.PEN), changes)

        switcher.setMode(ToolMode.HIGHLIGHT, notify = false)
        assertEquals(2, changes.size)
        switcher.onDoubleClick()
        assertEquals(ToolMode.ERASER, switcher.currentMode)

        assertTrue(switcher.cyclePenColorsIfEnabled())
        assertEquals(1, switcher.penColorIndex)
        switcher.colorCycleEnabled = false
        assertFalse(switcher.cyclePenColorsIfEnabled())
        assertEquals(1, switcher.penColorIndex)
    }

    @Test
    fun rdpSimplify_removesCollinearPointsAndKeepsCurveEndpoints() {
        val collinear = (0..20).map { Pt2(it * 5f, it * 10f) }
        val simplifiedLine = BallpointStroke.simplifyNumeric(collinear, epsilon = 0.5f)
        assertEquals(2, simplifiedLine.size)
        assertEquals(Pt2(0f, 0f), simplifiedLine.first())
        assertEquals(Pt2(100f, 200f), simplifiedLine.last())

        val curve = (0..100).map {
            val x = it.toFloat()
            Pt2(x, x * x / 100f)
        }
        val simplifiedCurve = BallpointStroke.simplifyNumeric(curve, epsilon = 1.0f)
        assertTrue(simplifiedCurve.size in 3..curve.size)
        assertEquals(curve.first(), simplifiedCurve.first())
        assertEquals(curve.last(), simplifiedCurve.last())
    }

    @Test
    fun shapeFitter_lineCurveCircleAndShortStrokeAreClassifiedProperly() {
        // 带轻微手抖的直线（跨度 90pt > 30pt）
        val noisyLine = (0..40).map { i ->
            val x = i * 2f
            Pt2(x, 50f + if (i % 2 == 0) 0.35f else -0.35f)
        }
        val lineFit = ShapeFitter.fitCore(noisyLine)
        assertNotNull(lineFit)
        assertEquals(SnapResult.Kind.STRAIGHT_LINE, lineFit!!.kind)
        assertEquals(2, lineFit.points.size)
        assertEquals(Pt2(0f, 50.35f), lineFit.points.first())

        // 抛物线弯曲线：不能被误判成直线，RDP 后仍为多控制点曲线
        val curve = (0..60).map { i ->
            val x = i * 2f
            Pt2(x, 20f + (x - 60f) * (x - 60f) / 180f)
        }
        val curveFit = ShapeFitter.fitCore(curve)
        assertNotNull(curveFit)
        assertEquals(SnapResult.Kind.CURVE, curveFit!!.kind)
        assertTrue(curveFit.points.size >= 3)

        // 非整数圆心半径闭合圆：最小二乘拟合后输出 72 段闭合采样点
        val cx = 31.7f
        val cy = -14.2f
        val radius = 42.5f
        val circle = (0 until 72).map { i ->
            val angle = (2.0 * PI * i / 72.0)
            Pt2((cx + radius * cos(angle)).toFloat(), (cy + radius * sin(angle)).toFloat())
        } + Pt2(cx + radius, cy)
        val circleFit = ShapeFitter.fitCore(circle)
        assertNotNull(circleFit)
        assertEquals(SnapResult.Kind.CIRCLE, circleFit!!.kind)
        assertEquals(73, circleFit.points.size)
        assertEquals(circleFit.points.first().x, circleFit.points.last().x, 0.01f)
        assertEquals(circleFit.points.first().y, circleFit.points.last().y, 0.01f)
        for (p in circleFit.points) {
            assertEquals(radius, StrokeGeometry.distance(Pt2(cx, cy), p), 0.5f)
        }

        // 短跨度小于 30pt 的手点不吸附成直线
        assertNull(ShapeFitter.fitCore(listOf(Pt2(0f, 0f), Pt2(10f, 0.2f), Pt2(20f, 0f))))
    }

    @Test
    fun leastSquaresCircle_fitRadiusAndCenterAccurately() {
        val points = (0 until 60).map { i ->
            val a = 2.0 * PI * i / 60.0
            Pt2((100.0 + 25.0 * cos(a)).toFloat(), (-30.0 + 25.0 * sin(a)).toFloat())
        }
        val fit = StrokeGeometry.fitCircleLeastSquares(points)
        assertNotNull(fit)
        assertEquals(100f, fit!!.first, 0.05f)
        assertEquals(-30f, fit.second, 0.05f)
        assertEquals(25f, fit.third, 0.05f)
    }

    @Test
    fun eraserGeometry_hitsOnlyWithinSwipeCapsuleRadius() {
        val stroke = listOf(Pt2(0f, 0f), Pt2(100f, 0f))
        assertTrue(StrokeGeometry.isStrokeErased(stroke, Pt2(50f, 5f), Pt2(50f, 5f), radiusPt = 8f))
        assertFalse(StrokeGeometry.isStrokeErased(stroke, Pt2(50f, 20f), Pt2(50f, 20f), radiusPt = 8f))
        // 快速移动跨过笔迹：线段间距离相交也能擦中
        assertTrue(StrokeGeometry.isStrokeErased(stroke, Pt2(40f, -40f), Pt2(60f, 40f), radiusPt = 5f))
        assertTrue(StrokeGeometry.isStrokeErased(listOf(Pt2(10f, 10f)), Pt2(10f, 10f), Pt2(10f, 10f), radiusPt = 2f))
    }
}
