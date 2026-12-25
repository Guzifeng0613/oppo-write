package com.guzifeng.oppowrite.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.view.View
import com.guzifeng.oppowrite.data.InkStroke

/**
 * 只读手写笔迹预览缩略图（用于右栏手写笔记预览图、左栏标签小卡预览）。
 * 同时兼容归一化坐标（isNormalized=true，0..1）与 PDF 页 pt 坐标（isNormalized=false，自动包围盒等比缩放居中）。
 */
class InkStrokePreviewView(context: Context) : View(context) {

    var strokes: List<InkStroke> = emptyList()
        set(value) {
            field = value.map { it.copyDeep() }
            invalidate()
        }

    var paperLines: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var innerPaddingDp: Float = 10f
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ReaderTheme.PAPER_LINE
        strokeWidth = 1f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (paperLines) {
            val step = ReaderTheme.dp(context, 18f).coerceAtLeast(10).toFloat()
            var y = step
            while (y < h) {
                canvas.drawLine(0f, y, w, y, linePaint)
                y += step
            }
        }

        val valid = strokes.filter { it.points.isNotEmpty() }
        if (valid.isEmpty()) return

        val pad = ReaderTheme.dp(context, innerPaddingDp).toFloat()
        val availW = (w - pad * 2f).coerceAtLeast(1f)
        val availH = (h - pad * 2f).coerceAtLeast(1f)
        val density = resources.displayMetrics.density

        if (valid.all { it.isNormalized }) {
            for (s in valid) {
                paint.color = s.color
                paint.strokeWidth = (s.widthPt * density * 0.62f).coerceIn(1.4f, dpMax(7f))
                drawPolyline(canvas, s.points.map { PointF(pad + it.x * availW, pad + it.y * availH) })
            }
        } else {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (s in valid) {
                for (p in s.points) {
                    if (p.x < minX) minX = p.x
                    if (p.y < minY) minY = p.y
                    if (p.x > maxX) maxX = p.x
                    if (p.y > maxY) maxY = p.y
                }
            }
            val spanX = (maxX - minX).coerceAtLeast(12f)
            val spanY = (maxY - minY).coerceAtLeast(12f)
            val scale = minOf(availW / spanX, availH / spanY)
            val offsetX = pad + (availW - spanX * scale) * 0.5f
            val offsetY = pad + (availH - spanY * scale) * 0.5f
            for (s in valid) {
                paint.color = s.color
                paint.strokeWidth = (s.widthPt * scale).coerceIn(1.5f, dpMax(7f))
                drawPolyline(canvas, s.points.map { PointF(offsetX + (it.x - minX) * scale, offsetY + (it.y - minY) * scale) })
            }
        }
    }

    private fun dpMax(v: Float): Float = v * resources.displayMetrics.density

    private fun drawPolyline(canvas: Canvas, pts: List<PointF>) {
        if (pts.isEmpty()) return
        if (pts.size == 1) {
            canvas.drawPoint(pts[0].x, pts[0].y, paint)
            // drawPoint 使用 strokeWidth 直径
            canvas.drawCircle(pts[0].x, pts[0].y, paint.strokeWidth * 0.45f, Paint(paint).apply { style = Paint.Style.FILL })
            return
        }
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
        canvas.drawPath(path, paint)
    }
}
