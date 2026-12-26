package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView
import com.guzifeng.oppowrite.data.HighlightColors
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.ink.PageInkDrawing

internal data class PageMarks(
    val widthPt: Float, val heightPt: Float, val highlights: List<InkIndex>,
    val strokes: List<InkStroke>, val thickness: Float
)

/** The ImageView scales a single annotated drawable. No second page-sized bitmap is needed. */
internal class AnnotatedPagePreview(context: Context) {
    val view = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawing = PageInkDrawing()
    private var marks: PageMarks? = null
    private var bitmap: Bitmap? = null

    fun bind(image: Bitmap?, overlay: PageMarks?) {
        if (bitmap !== image) {
            bitmap = image
            view.setImageDrawable(image?.let { page ->
                object : BitmapDrawable(view.resources, page) {
                    override fun draw(canvas: Canvas) {
                        if (page.isRecycled) return
                        super.draw(canvas)
                        val state = canvas.save()
                        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                        drawMarks(canvas, bounds.width(), bounds.height())
                        canvas.restoreToCount(state)
                    }
                }
            })
        }
        update(overlay)
    }

    fun update(overlay: PageMarks?) {
        val old = marks?.strokes
        val next = overlay?.strokes
        if (old !== next && (old == null || next == null || old.size != next.size ||
                old.indices.any { old[it] !== next[it] })) drawing.reset()
        marks = overlay
        view.invalidate()
    }

    private fun drawMarks(canvas: Canvas, width: Int, height: Int) {
        val page = marks ?: return
        if (page.widthPt <= 0f || page.heightPt <= 0f) return
        canvas.scale(width / page.widthPt, height / page.heightPt)
        canvas.clipRect(0f, 0f, page.widthPt, page.heightPt)
        for (item in page.highlights) {
            fill.color = HighlightColors.fill(item.color)
            for (rect in item.quads) {
                val extra = rect.height() * (page.thickness - 1f) * .5f
                canvas.drawRoundRect(rect.left, rect.top - extra, rect.right, rect.bottom + extra, 1.5f, 1.5f, fill)
            }
        }
        val scale = minOf(view.width / page.widthPt, view.height / page.heightPt)
        drawing.draw(canvas, page.strokes, .95f / scale.coerceAtLeast(.001f))
    }
}
