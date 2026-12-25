package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * 纯代码矢量工具图标（无 emoji、无文字依赖）：
 * - 荧光笔：斜切扁头 + 笔杆分割线
 * - 钢笔尖：经典笔舌轮廓 + 呼吸孔 + 中缝
 * - 橡皮：斜置双色橡皮胶体与纸套
 */
class ToolIconView(
    context: Context,
    val kind: Int
) : View(context) {

    companion object {
        const val KIND_HIGHLIGHTER = 0
        const val KIND_PEN_NIB = 1
        const val KIND_ERASER = 2
    }

    var active: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val s = width.coerceAtMost(height) / 48f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(s, s)

        val iconColor = if (active) Color.rgb(79, 70, 229) else Color.rgb(51, 65, 85)
        val accentColor = if (active) Color.rgb(79, 70, 229) else Color.rgb(71, 85, 105)
        val softFill = if (active) Color.rgb(199, 210, 254) else Color.rgb(226, 232, 240)

        strokePaint.color = iconColor
        strokePaint.strokeWidth = 2.3f
        fillPaint.color = iconColor

        when (kind) {
            KIND_HIGHLIGHTER -> drawHighlighter(canvas, iconColor, accentColor, softFill)
            KIND_PEN_NIB -> drawPenNib(canvas, iconColor)
            KIND_ERASER -> drawEraser(canvas, iconColor, softFill)
        }
        canvas.restore()
    }

    private fun drawHighlighter(canvas: Canvas, iconColor: Int, accentColor: Int, softFill: Int) {
        canvas.save()
        canvas.rotate(-35f)
        // 笔杆主体
        val body = RectF(-7f, -19f, 7f, 5f)
        fillPaint.color = softFill
        canvas.drawRoundRect(body, 2.8f, 2.8f, fillPaint)
        canvas.drawRoundRect(body, 2.8f, 2.8f, strokePaint)
        // 笔杆顶部封口线与中段环纹
        canvas.drawLine(-5f, -14f, 5f, -14f, strokePaint)
        canvas.drawLine(-7f, -4f, 7f, -4f, strokePaint)

        // 连接颈
        val neck = Path().apply {
            moveTo(-4.2f, 5f)
            lineTo(4.2f, 5f)
            lineTo(3.2f, 9.5f)
            lineTo(-3.2f, 9.5f)
            close()
        }
        fillPaint.color = iconColor
        canvas.drawPath(neck, fillPaint)

        // 斜切宽扁荧光笔头（标志性斜面）
        val tip = Path().apply {
            moveTo(-5.2f, 9.5f)
            lineTo(5.2f, 9.5f)
            lineTo(5.2f, 17.5f)
            lineTo(-1.8f, 20.5f)
            lineTo(-5.2f, 19.5f)
            close()
        }
        fillPaint.color = accentColor
        canvas.drawPath(tip, fillPaint)
        canvas.restore()
    }

    private fun drawPenNib(canvas: Canvas, iconColor: Int) {
        canvas.save()
        canvas.rotate(-40f)
        val nib = Path().apply {
            moveTo(0f, 20f)
            lineTo(-9.8f, 3f)
            quadTo(-11.2f, -4f, -8.5f, -11f)
            lineTo(-6.5f, -16f)
            lineTo(6.5f, -16f)
            lineTo(8.5f, -11f)
            quadTo(11.2f, -4f, 9.8f, 3f)
            close()
        }
        fillPaint.color = if (active) Color.rgb(224, 231, 255) else Color.WHITE
        canvas.drawPath(nib, fillPaint)
        canvas.drawPath(nib, strokePaint)

        // 笔舌尾部箍线
        canvas.drawLine(-8.2f, -10.5f, 8.2f, -10.5f, strokePaint)
        // 中缝线
        canvas.drawLine(0f, 19f, 0f, 5f, strokePaint.apply { strokeWidth = 1.7f })
        strokePaint.strokeWidth = 2.3f
        // 呼吸孔圆点
        canvas.drawCircle(0f, 2.6f, 2.3f, fillPaint)
        canvas.restore()
    }

    private fun drawEraser(canvas: Canvas, iconColor: Int, softFill: Int) {
        canvas.save()
        canvas.rotate(-35f)
        // 整体橡皮外轮廓
        val full = RectF(-10f, -17f, 10f, 17f)
        fillPaint.color = Color.WHITE
        canvas.drawRoundRect(full, 3f, 3f, fillPaint)
        // 纸套上半部分
        val sleeve = Path().apply {
            moveTo(-10f, 3f)
            lineTo(-10f, -14f)
            quadTo(-10f, -17f, -7f, -17f)
            lineTo(7f, -17f)
            quadTo(10f, -17f, 10f, -14f)
            lineTo(10f, 3f)
            close()
        }
        fillPaint.color = softFill
        canvas.drawPath(sleeve, fillPaint)
        canvas.drawRoundRect(full, 3f, 3f, strokePaint)
        // 纸套横线与标签小方块
        canvas.drawLine(-10f, 3f, 10f, 3f, strokePaint)
        fillPaint.color = iconColor
        canvas.drawRoundRect(RectF(-4.5f, -10f, 4.5f, -4f), 1.2f, 1.2f, fillPaint)
        canvas.restore()
    }
}
