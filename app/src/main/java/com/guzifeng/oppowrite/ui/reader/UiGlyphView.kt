package com.guzifeng.oppowrite.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Phosphor 风格细线矢量图标（24 网格坐标，圆头圆角描边，无 emoji 无位图依赖）。
 */
class UiGlyphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    companion object {
        const val SIDEBAR = 1
        const val CURSOR = 2
        const val PEN = 3
        const val HIGHLIGHTER = 4
        const val ERASER = 5
        const val TRANSLATE = 6
        const val GEAR = 7
        const val CHEV_LEFT = 8
        const val CHEV_RIGHT = 9
        const val CHEV_DOWN = 10
        const val BOOKMARK = 11
        const val NOTE_PENCIL = 12
        const val EXPAND = 13
        const val SHRINK = 14
        const val CLOSE = 15
        const val PLUS = 16
        const val UNDO = 17
        const val EDIT = 18
        const val CARET = 19
    }

    var glyph: Int = SIDEBAR
        set(value) {
            field = value
            invalidate()
        }

    var tint: Int = ReaderTheme.INK_2
        set(value) {
            field = value
            invalidate()
        }

    var filled: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = minOf(w, h) / 24f
        canvas.save()
        canvas.translate((w - 24f * s) / 2f, (h - 24f * s) / 2f)
        canvas.scale(s, s)

        stroke.color = tint
        stroke.strokeWidth = 1.75f
        fill.color = tint

        when (glyph) {
            SIDEBAR -> {
                val r = RectF(3f, 4.5f, 21f, 19.5f)
                canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                canvas.drawLine(9.5f, 4.5f, 9.5f, 19.5f, stroke)
            }
            CURSOR -> {
                val p = Path().apply {
                    moveTo(5f, 3f)
                    lineTo(5f, 19.5f)
                    lineTo(9.2f, 15.6f)
                    lineTo(12.3f, 20.8f)
                    lineTo(14.8f, 19.6f)
                    lineTo(11.7f, 14.4f)
                    lineTo(18.4f, 14.4f)
                    close()
                }
                canvas.drawPath(p, stroke)
            }
            PEN -> {
                canvas.save()
                canvas.rotate(-40f, 12f, 12f)
                val nib = Path().apply {
                    moveTo(12f, 21f)
                    lineTo(7.6f, 13.2f)
                    quadTo(7f, 9f, 8.5f, 5f)
                    lineTo(15.5f, 5f)
                    quadTo(17f, 9f, 16.4f, 13.2f)
                    close()
                }
                canvas.drawPath(nib, stroke)
                canvas.drawLine(12f, 13f, 12f, 20.5f, stroke)
                canvas.drawCircle(12f, 11.6f, 1.2f, fill)
                canvas.restore()
            }
            HIGHLIGHTER -> {
                canvas.save()
                canvas.rotate(38f, 12f, 12f)
                val body = RectF(8f, 3f, 16f, 14f)
                canvas.drawRoundRect(body, 2f, 2f, stroke)
                canvas.drawLine(8f, 10f, 16f, 10f, stroke)
                val tip = Path().apply {
                    moveTo(8.8f, 14f)
                    lineTo(15.2f, 14f)
                    lineTo(15.2f, 18.5f)
                    lineTo(10f, 20.5f)
                    lineTo(8.8f, 20f)
                    close()
                }
                canvas.drawPath(tip, stroke)
                canvas.restore()
            }
            ERASER -> {
                canvas.save()
                canvas.rotate(-35f, 12f, 12f)
                val r = RectF(6.5f, 4f, 17.5f, 20f)
                canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                canvas.drawLine(6.5f, 13f, 17.5f, 13f, stroke)
                canvas.drawLine(4f, 20f, 20f, 20f, stroke)
                canvas.restore()
            }
            TRANSLATE -> {
                canvas.drawLine(2.5f, 6f, 12f, 6f, stroke)
                canvas.drawLine(7.2f, 3.8f, 7.2f, 6f, stroke)
                val curve = Path().apply {
                    moveTo(9.5f, 6f)
                    cubicTo(9.5f, 11f, 6f, 14.5f, 3f, 15.5f)
                }
                canvas.drawPath(curve, stroke)
                val curve2 = Path().apply {
                    moveTo(5f, 10.2f)
                    cubicTo(6.2f, 12.8f, 8.5f, 14.2f, 10.8f, 14.6f)
                }
                canvas.drawPath(curve2, stroke)
                val a = Path().apply {
                    moveTo(11.8f, 20f)
                    lineTo(15.6f, 11.2f)
                    lineTo(19.4f, 20f)
                    moveTo(13.1f, 17.4f)
                    lineTo(18.1f, 17.4f)
                }
                canvas.drawPath(a, stroke)
            }
            GEAR -> {
                canvas.drawCircle(12f, 12f, 4.2f, stroke)
                canvas.drawCircle(12f, 12f, 8.2f, stroke)
                for (i in 0 until 8) {
                    canvas.save()
                    canvas.rotate(i * 45f, 12f, 12f)
                    canvas.drawLine(12f, 2.6f, 12f, 4.8f, stroke.apply { strokeWidth = 2.6f })
                    stroke.strokeWidth = 1.75f
                    canvas.restore()
                }
            }
            CHEV_LEFT -> {
                val p = Path().apply { moveTo(14.5f, 5.5f); lineTo(8f, 12f); lineTo(14.5f, 18.5f) }
                canvas.drawPath(p, stroke)
            }
            CHEV_RIGHT -> {
                val p = Path().apply { moveTo(9.5f, 5.5f); lineTo(16f, 12f); lineTo(9.5f, 18.5f) }
                canvas.drawPath(p, stroke)
            }
            CHEV_DOWN -> {
                val p = Path().apply { moveTo(5.5f, 9.5f); lineTo(12f, 16f); lineTo(18.5f, 9.5f) }
                canvas.drawPath(p, stroke)
            }
            BOOKMARK -> {
                val p = Path().apply {
                    moveTo(6f, 3.5f)
                    lineTo(18f, 3.5f)
                    lineTo(18f, 20.5f)
                    lineTo(12f, 15.8f)
                    lineTo(6f, 20.5f)
                    close()
                }
                if (filled) canvas.drawPath(p, fill) else canvas.drawPath(p, stroke)
            }
            NOTE_PENCIL -> {
                val r = RectF(4.5f, 3.5f, 16f, 20.5f)
                canvas.drawRoundRect(r, 2f, 2f, stroke)
                canvas.drawLine(8f, 8f, 12.5f, 8f, stroke)
                canvas.drawLine(8f, 11.5f, 11f, 11.5f, stroke)
                val pen = Path().apply {
                    moveTo(12f, 19.5f)
                    lineTo(19.5f, 12f)
                    lineTo(21.5f, 14f)
                    lineTo(14f, 21.5f)
                    lineTo(11.5f, 21.5f)
                    close()
                }
                canvas.drawPath(pen, stroke)
            }
            EXPAND -> {
                canvas.drawPath(Path().apply { moveTo(3.5f, 9f); lineTo(3.5f, 3.5f); lineTo(9f, 3.5f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(15f, 3.5f); lineTo(20.5f, 3.5f); lineTo(20.5f, 9f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(20.5f, 15f); lineTo(20.5f, 20.5f); lineTo(15f, 20.5f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(9f, 20.5f); lineTo(3.5f, 20.5f); lineTo(3.5f, 15f) }, stroke)
            }
            SHRINK -> {
                canvas.drawPath(Path().apply { moveTo(9f, 3.5f); lineTo(9f, 9f); lineTo(3.5f, 9f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(20.5f, 9f); lineTo(15f, 9f); lineTo(15f, 3.5f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(15f, 20.5f); lineTo(15f, 15f); lineTo(20.5f, 15f) }, stroke)
                canvas.drawPath(Path().apply { moveTo(3.5f, 15f); lineTo(9f, 15f); lineTo(9f, 20.5f) }, stroke)
            }
            CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
            PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
            }
            UNDO -> {
                canvas.drawPath(Path().apply { moveTo(9f, 4.5f); lineTo(4.5f, 9f); lineTo(9f, 13.5f) }, stroke)
                val p = Path().apply {
                    moveTo(4.5f, 9f)
                    lineTo(14f, 9f)
                    cubicTo(18f, 9f, 20f, 11f, 20f, 14f)
                    cubicTo(20f, 17f, 18f, 19f, 14f, 19f)
                    lineTo(10f, 19f)
                }
                canvas.drawPath(p, stroke)
            }
            EDIT -> {
                canvas.drawLine(4f, 20f, 20f, 20f, stroke)
                val p = Path().apply {
                    moveTo(4.5f, 15.5f)
                    lineTo(14.5f, 5.5f)
                    lineTo(18.5f, 9.5f)
                    lineTo(8.5f, 19.5f)
                    lineTo(4f, 20f)
                    close()
                }
                canvas.drawPath(p, stroke)
            }
            CARET -> {
                val p = Path().apply { moveTo(6.5f, 9f); lineTo(17.5f, 9f); lineTo(12f, 15.5f); close() }
                canvas.drawPath(p, fill)
            }
        }
        canvas.restore()
    }
}
