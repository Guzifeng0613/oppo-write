package com.guzifeng.oppowrite.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.guzifeng.oppowrite.data.InkStroke

/**
 * 右栏「书写」横线纸手写板：
 * - 支持钢笔（多颜色、可调笔粗）与橡皮（擦除命中笔画）；
 * - 归一化坐标存储（0..1），保存后可无损缩放到预览小卡；
 * - 白底 + #F1F5FA 淡横线纸纹；
 * - 书写时禁止外层 ScrollView 拦截触摸，保证连笔不中断。
 */
class SideNotePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    companion object {
        /** 纯 Kotlin 点到线段距离检测（JVM 单测可直接验证橡皮命中）。 */
        fun segmentHit(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float, radius: Float): Boolean {
            val dx = x2 - x1
            val dy = y2 - y1
            val lenSq = dx * dx + dy * dy
            if (lenSq < 1e-6f) {
                val ddx = px - x1
                val ddy = py - y1
                return ddx * ddx + ddy * ddy <= radius * radius
            }
            val t = ((px - x1) * dx + (py - y1) * dy) / lenSq
            val clamped = t.coerceIn(0f, 1f)
            val projX = x1 + clamped * dx
            val projY = y1 + clamped * dy
            val ex = px - projX
            val ey = py - projY
            return ex * ex + ey * ey <= radius * radius
        }
    }

    var isEraser: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var penColor: Int = ReaderTheme.PEN_COLORS[0]

    var strokeWidth: Float = 2.6f

    var onInkChanged: (() -> Unit)? = null

    private val strokes = ArrayList<InkStroke>()
    private var currentPoints: MutableList<PointF>? = null
    private var currentColor: Int = penColor
    private var currentWidth: Float = strokeWidth
    private var eraseDirty: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ReaderTheme.PAPER_LINE
        strokeWidth = 1f
    }

    fun getStrokes(): List<InkStroke> = synchronized(strokes) { strokes.map { it.copyDeep() } }

    fun setStrokes(list: List<InkStroke>) {
        synchronized(strokes) {
            strokes.clear()
            strokes.addAll(list.map { InkStroke(it.color, it.widthPt, it.points.map { p -> PointF(p.x, p.y) }.toMutableList(), true) })
        }
        currentPoints = null
        invalidate()
    }

    fun undo() {
        synchronized(strokes) {
            if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1)
        }
        invalidate()
        onInkChanged?.invoke()
    }

    fun clearAll() {
        synchronized(strokes) { strokes.clear() }
        currentPoints = null
        invalidate()
        onInkChanged?.invoke()
    }

    fun hasInk(): Boolean = synchronized(strokes) { strokes.isNotEmpty() }

    private fun normalize(x: Float, y: Float): PointF {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return PointF((x / w).coerceIn(0f, 1f), (y / h).coerceIn(0f, 1f))
    }

    private fun eraseAt(rawX: Float, rawY: Float) {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val x = (rawX / w).coerceIn(0f, 1f)
        val y = (rawY / h).coerceIn(0f, 1f)
        val radiusPx = 12f * resources.displayMetrics.density
        val rx = radiusPx / w
        val ry = radiusPx / h
        val rNorm = maxOf(rx, ry)

        synchronized(strokes) {
            val iter = strokes.iterator()
            while (iter.hasNext()) {
                val s = iter.next()
                val pts = s.points
                var hit = false
                if (pts.size == 1) {
                    val dx = (pts[0].x - x) * w
                    val dy = (pts[0].y - y) * h
                    hit = dx * dx + dy * dy <= radiusPx * radiusPx
                } else {
                    for (i in 0 until pts.size - 1) {
                        val p1 = pts[i]
                        val p2 = pts[i + 1]
                        if (segmentHit(x * w, y * h, p1.x * w, p1.y * h, p2.x * w, p2.y * h, radiusPx)) {
                            hit = true
                            break
                        }
                    }
                }
                if (hit) {
                    iter.remove()
                    eraseDirty = true
                }
            }
        }
        @Suppress("UNUSED_VARIABLE") val ur = rNorm
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (isEraser) {
                    eraseDirty = false
                    eraseAt(event.x, event.y)
                    invalidate()
                } else {
                    currentColor = penColor
                    currentWidth = strokeWidth
                    currentPoints = mutableListOf(normalize(event.x, event.y))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isEraser) {
                    eraseAt(event.x, event.y)
                    invalidate()
                } else {
                    currentPoints?.add(normalize(event.x, event.y))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isEraser) {
                    if (eraseDirty) onInkChanged?.invoke()
                    eraseDirty = false
                } else {
                    val pts = currentPoints
                    if (pts != null && pts.isNotEmpty()) {
                        val copy = pts.map { PointF(it.x, it.y) }.toMutableList()
                        synchronized(strokes) {
                            strokes.add(InkStroke(currentColor, currentWidth, copy, isNormalized = true))
                        }
                        onInkChanged?.invoke()
                    }
                    currentPoints = null
                }
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 横线纸纹
        val step = 28f * resources.displayMetrics.density
        var y = step
        while (y < h) {
            canvas.drawLine(0f, y, w, y, linePaint)
            y += step
        }

        val density = resources.displayMetrics.density
        synchronized(strokes) {
            for (s in strokes) {
                paint.color = s.color
                paint.strokeWidth = (s.widthPt * density * 0.9f).coerceAtLeast(1.2f)
                drawStroke(canvas, s.points, w, h)
            }
        }
        currentPoints?.let { pts ->
            paint.color = currentColor
            paint.strokeWidth = (currentWidth * density * 0.9f).coerceAtLeast(1.2f)
            drawStroke(canvas, pts, w, h)
        }
    }

    private fun drawStroke(canvas: Canvas, pts: List<PointF>, w: Float, h: Float) {
        if (pts.isEmpty()) return
        if (pts.size == 1) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(pts[0].x * w, pts[0].y * h, paint.strokeWidth * 0.5f, paint)
            paint.style = Paint.Style.STROKE
            return
        }
        val path = Path()
        path.moveTo(pts[0].x * w, pts[0].y * h)
        for (i in 1 until pts.size) {
            val prev = pts[i - 1]
            val cur = pts[i]
            val mx = (prev.x + cur.x) * 0.5f * w
            val my = (prev.y + cur.y) * 0.5f * h
            path.quadTo(prev.x * w, prev.y * h, mx, my)
        }
        val last = pts.last()
        path.lineTo(last.x * w, last.y * h)
        canvas.drawPath(path, paint)
    }
}
