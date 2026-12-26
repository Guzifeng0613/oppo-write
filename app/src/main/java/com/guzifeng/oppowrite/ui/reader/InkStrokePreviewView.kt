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
 * 等比例缩放居中绘制：有 refAspect 的归一化笔迹先还原物理宽高比再映射，绝不被预览框横向拉扁。
 */
class InkStrokePreviewView(context: Context) : View(context) {

    var strokes: List<InkStroke> = emptyList()
        set(value) {
            field = value.map { it.copyDeep() }
            rebuildCache()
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
            rebuildCache()
            invalidate()
        }

    private class PreviewLine(val path: Path, val color: Int, val widthPx: Float, val isDot: Boolean, val dotX: Float, val dotY: Float, val dotR: Float)

    private val cacheLines = ArrayList<PreviewLine>()
    private var lastW: Int = -1
    private var lastH: Int = -1
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ReaderTheme.PAPER_LINE
        strokeWidth = 1f
    }
    private val linesPath = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != lastW || h != lastH) {
            lastW = w; lastH = h
            rebuildLines()
            rebuildCache()
        }
    }

    private fun rebuildLines() {
        linesPath.reset()
        val h = height.toFloat()
        if (h <= 0f) return
        val step = ReaderTheme.dp(context, 18f).coerceAtLeast(10).toFloat()
        var y = step
        while (y < h) {
            linesPath.moveTo(0f, y)
            linesPath.lineTo(width.toFloat(), y)
            y += step
        }
    }

    private fun rebuildCache() {
        cacheLines.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val valid = strokes.filter { it.points.isNotEmpty() }
        if (valid.isEmpty()) return
        val pad = ReaderTheme.dp(context, innerPaddingDp).toFloat()
        val availW = (w - pad * 2f).coerceAtLeast(1f)
        val availH = (h - pad * 2f).coerceAtLeast(1f)
        val density = resources.displayMetrics.density

        val mappedList = ArrayList<Array<FloatArray>>(valid.size)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE

        for (idx in valid.indices) {
            val s = valid[idx]
            val coords: FloatArray
            if (s.isNormalized) {
                val ar = if (s.refAspect > 0f) s.refAspect else (w / h).coerceAtLeast(0.5f)
                // 等比空间：ux = nx * ar, uy = ny
                coords = FloatArray(s.points.size * 2)
                for (pi in s.points.indices) {
                    val ux = s.points[pi].x * ar
                    val uy = s.points[pi].y
                    coords[pi * 2] = ux
                    coords[pi * 2 + 1] = uy
                }
            } else {
                coords = FloatArray(s.points.size * 2)
                for (pi in s.points.indices) {
                    coords[pi * 2] = s.points[pi].x
                    coords[pi * 2 + 1] = s.points[pi].y
                }
            }
            for (pi in 0 until s.points.size) {
                val px = coords[pi * 2]; val py = coords[pi * 2 + 1]
                if (px < minX) minX = px
                if (py < minY) minY = py
                if (px > maxX) maxX = px
                if (py > maxY) maxY = py
            }
            mappedList.add(coords)
        }

        val spanX = (maxX - minX).coerceAtLeast(if (valid.all { it.isNormalized }) 0.15f else 12f)
        val spanY = (maxY - minY).coerceAtLeast(if (valid.all { it.isNormalized }) 0.15f else 12f)
        val scale = minOf(availW / spanX, availH / spanY)
        val offsetX = pad + (availW - spanX * scale) * 0.5f
        val offsetY = pad + (availH - spanY * scale) * 0.5f

        for (idx in valid.indices) {
            val s = valid[idx]
            val coords = mappedList[idx]
            val color = s.color
            val strokeW = if (s.isNormalized) (s.widthPt * density * 0.62f).coerceIn(1.4f, 7f * density) else (s.widthPt * scale).coerceIn(1.5f, 7f * density)
            if (s.points.size == 1) {
                val dx = offsetX + (coords[0] - minX) * scale
                val dy = offsetY + (coords[1] - minY) * scale
                cacheLines.add(PreviewLine(Path(), color, strokeW, true, dx, dy, strokeW * 0.45f))
            } else {
                val path = Path()
                path.moveTo(offsetX + (coords[0] - minX) * scale, offsetY + (coords[1] - minY) * scale)
                for (pi in 1 until s.points.size) {
                    path.lineTo(offsetX + (coords[pi * 2] - minX) * scale, offsetY + (coords[pi * 2 + 1] - minY) * scale)
                }
                cacheLines.add(PreviewLine(path, color, strokeW, false, 0f, 0f, 0f))
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        if (paperLines) canvas.drawPath(linesPath, linePaint)
        for (l in cacheLines) {
            if (l.isDot) {
                dotPaint.color = l.color
                canvas.drawCircle(l.dotX, l.dotY, l.dotR, dotPaint)
            } else {
                paint.color = l.color
                paint.strokeWidth = l.widthPx
                canvas.drawPath(l.path, paint)
            }
        }
    }
}
