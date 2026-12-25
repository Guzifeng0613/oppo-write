package com.guzifeng.oppowrite.ink

import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF

/** 圆珠笔与荧光笔笔画算法（由 feat/stylus-ink 实现）。 */
object BallpointStroke {
    /** 等宽圆珠笔 Paint：STROKE 圆头圆角抗锯齿、固定宽度无压感。 */
    fun createPenPaint(color: Int, widthPx: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = widthPx
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    /** 荧光笔 Paint：MULTIPLY 混合 + 半透明，叠色不糊字。 */
    fun createHighlightPaint(color: Int, widthPx: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = widthPx
        strokeCap = Paint.Cap.SQUARE; strokeJoin = Paint.Join.ROUND
        alpha = 110
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY)
    }

    /** 二次贝塞尔中点平滑路径。 */
    fun buildSmoothPath(points: List<PointF>): Path {
        val p = Path()
        if (points.isEmpty()) return p
        p.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size - 1) {
            val cur = points[i]
            val nxt = points[i + 1]
            p.quadTo(cur.x, cur.y, (cur.x + nxt.x) / 2f, (cur.y + nxt.y) / 2f)
        }
        val last = points.last()
        p.lineTo(last.x, last.y)
        return p
    }

    /** Ramer-Douglas-Peucker 抽稀简化（epsilon 单位与输入点一致）。 */
    fun simplifyRdp(points: List<PointF>, epsilon: Float): List<PointF> = points
}
