package com.guzifeng.oppowrite.ink

import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode

/** 等宽圆珠笔与半透明荧光笔绘制、平滑路径和 RDP 抽稀工具。 */
object BallpointStroke {
    /** 等宽圆珠笔 Paint：STROKE 圆头圆角抗锯齿、固定宽度无压感。 */
    fun createPenPaint(color: Int, widthPx: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthPx.coerceAtLeast(0.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 荧光笔 Paint：MULTIPLY 混合 + 半透明，叠色不糊字。 */
    fun createHighlightPaint(color: Int, widthPx: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = widthPx.coerceAtLeast(0.5f)
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.ROUND
        alpha = 110
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    }

    /** 二次贝塞尔中点平滑路径（输入为屏幕 px 坐标）。 */
    fun buildSmoothPath(points: List<PointF>): Path {
        val path = Path()
        if (points.isEmpty()) return path
        val first = points[0]
        path.moveTo(first.x, first.y)
        if (points.size == 1) {
            path.lineTo(first.x + 0.01f, first.y)
            return path
        }
        for (i in 1 until points.size - 1) {
            val cur = points[i]
            val next = points[i + 1]
            path.quadTo(cur.x, cur.y, (cur.x + next.x) * 0.5f, (cur.y + next.y) * 0.5f)
        }
        val last = points.last()
        path.lineTo(last.x, last.y)
        return path
    }

    /** Ramer-Douglas-Peucker 抽稀简化（epsilon 单位与输入点一致）。 */
    fun simplifyRdp(points: List<PointF>, epsilon: Float): List<PointF> {
        if (points.size <= 2) return points.toList()
        val numeric = points.map { Pt2(it.x, it.y) }
        return simplifyNumeric(numeric, epsilon).map { PointF(it.x, it.y) }
    }

    /** 纯数值 RDP 核心，供 JVM 单测与内部算法使用。 */
    fun simplifyNumeric(points: List<Pt2>, epsilon: Float): List<Pt2> =
        StrokeGeometry.simplifyRdp(points, epsilon)

    /** 单点圆珠笔落墨时直接 drawCircle，保证只有一个点也能画出圆点。 */
    fun isSingleDot(points: List<PointF>): Boolean = points.size == 1
}
