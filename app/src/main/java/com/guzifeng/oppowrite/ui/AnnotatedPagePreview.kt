package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.ImageView
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.ink.PageInkDrawing

internal data class PageMarks(
    val widthPt: Float, val heightPt: Float, val highlights: List<InkIndex>,
    val strokes: List<InkStroke>, val thickness: Float
)

/** Page and overlay use one FIT_CENTER transform. Do not redraw a mounted View into a second bitmap. */
internal class AnnotatedPagePreview(context: Context) : ImageView(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawing = PageInkDrawing()
    private var marks: PageMarks? = null
    private var bitmap: Bitmap? = null
    init { scaleType = ScaleType.FIT_CENTER }

    fun bind(image: Bitmap?, overlay: PageMarks?) {
        if (bitmap !== image) {
            bitmap = image
            setImageBitmap(image)
        }
        update(overlay)
    }

    fun update(overlay: PageMarks?) {
        if (marks?.strokes !== overlay?.strokes) drawing.reset()
        marks = overlay
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (bitmap?.isRecycled != false) return
        super.onDraw(canvas)
        val image = drawable ?: return
        val page = marks ?: return
        if (page.widthPt <= 0f || page.heightPt <= 0f) return
        val state = canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        canvas.concat(imageMatrix)
        canvas.scale(image.intrinsicWidth / page.widthPt, image.intrinsicHeight / page.heightPt)
        canvas.clipRect(0f, 0f, page.widthPt, page.heightPt)
        for (item in page.highlights) {
            fill.color = item.color
            fill.alpha = 96
            for (rect in item.quads) {
                val extra = rect.height() * (page.thickness - 1f) * .5f
                canvas.drawRoundRect(rect.left, rect.top - extra, rect.right, rect.bottom + extra, 1.5f, 1.5f, fill)
            }
        }
        val scale = minOf(width / page.widthPt, height / page.heightPt)
        drawing.draw(canvas, page.strokes, .95f / scale.coerceAtLeast(.001f))
        canvas.restoreToCount(state)
    }
}
