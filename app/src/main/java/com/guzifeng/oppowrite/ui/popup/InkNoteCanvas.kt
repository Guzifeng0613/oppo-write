package com.guzifeng.oppowrite.ui.popup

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
 * 批注浮窗内嵌的轻量手写画布（不引用 InkPadView，避免跨组依赖）。
 * 笔画坐标按画布宽高归一化到 0..1（[InkStroke.isNormalized] = true），绘制时乘回宽高。
 */
class InkNoteCanvas @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    companion object {
        val COLOR_BLACK = Color.parseColor("#111827")
        val COLOR_RED = Color.parseColor("#DC2626")
        val COLOR_BLUE = Color.parseColor("#2563EB")
        val PALETTE = listOf(COLOR_BLACK, COLOR_RED, COLOR_BLUE)
    }

    private val strokes = mutableListOf<InkStroke>()
    private var currentPoints = mutableListOf<PointF>()
    private var currentColor = COLOR_BLACK
    private val paint = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun dp(d: Float): Float = d * resources.displayMetrics.density

    fun setColor(color: Int) {
        currentColor = color
    }

    fun currentColor(): Int = currentColor

    fun undoLast() {
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.size - 1)
            invalidate()
        }
    }

    fun clear() {
        strokes.clear()
        currentPoints.clear()
        invalidate()
    }

    fun hasInk(): Boolean = strokes.isNotEmpty()

    /** 导出归一化笔画列表（深拷贝）。 */
    fun getStrokes(): List<InkStroke> = strokes.map { it.copyDeep() }

    /** 载入归一化笔画。 */
    fun setStrokes(list: List<InkStroke>) {
        strokes.clear()
        strokes.addAll(list.map { it.copyDeep() })
        invalidate()
    }

    private fun normalize(x: Float, y: Float): PointF {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return PointF((x / w).coerceIn(0f, 1f), (y / h).coerceIn(0f, 1f))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                currentPoints = mutableListOf(normalize(event.x, event.y))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                currentPoints.add(normalize(event.x, event.y))
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (currentPoints.size >= 2) {
                    strokes.add(
                        InkStroke(
                            color = currentColor,
                            widthPt = 3f,
                            points = currentPoints.map { PointF(it.x, it.y) }.toMutableList(),
                            isNormalized = true
                        )
                    )
                }
                currentPoints.clear()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun strokePath(points: List<PointF>): Path? {
        if (points.size < 2) return null
        val w = width.toFloat()
        val h = height.toFloat()
        val path = Path()
        path.moveTo(points[0].x * w, points[0].y * h)
        for (i in 1 until points.size) {
            path.lineTo(points[i].x * w, points[i].y * h)
        }
        return path
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.strokeWidth = dp(3f)
        for (stroke in strokes) {
            paint.color = stroke.color
            strokePath(stroke.points)?.let { canvas.drawPath(it, paint) }
        }
        if (currentPoints.isNotEmpty()) {
            paint.color = currentColor
            strokePath(currentPoints)?.let { canvas.drawPath(it, paint) }
            if (currentPoints.size == 1) {
                val p = currentPoints[0]
                canvas.drawCircle(p.x * width, p.y * height, dp(1.5f), paint)
            }
        }
    }
}
