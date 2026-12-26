package com.guzifeng.oppowrite.pdf

import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary

/** Android draws from the visible top left. PDF annotations use unrotated user space. */
private class Coordinates(page: PDPage, count: Int) {
    private val box = page.cropBox
    private val rotation = (page.rotation % 360 + 360) % 360
    val points = FloatArray(count * 2)
    private var index = 0
    private var left = Float.POSITIVE_INFINITY
    private var bottom = Float.POSITIVE_INFINITY
    private var right = Float.NEGATIVE_INFINITY
    private var top = Float.NEGATIVE_INFINITY

    fun add(x: Float, y: Float) {
        val u = when (rotation) {
            90 -> box.lowerLeftX + y
            180 -> box.upperRightX - x
            270 -> box.upperRightX - y
            else -> box.lowerLeftX + x
        }
        val v = when (rotation) {
            90 -> box.lowerLeftY + x
            180 -> box.lowerLeftY + y
            270 -> box.upperRightY - x
            else -> box.upperRightY - y
        }
        points[index++] = u
        points[index++] = v
        left = minOf(left, u)
        right = maxOf(right, u)
        bottom = minOf(bottom, v)
        top = maxOf(top, v)
    }

    fun bounds(padding: Float = 0f) = PDRectangle(left - padding, bottom - padding,
        (right - left + 2 * padding).coerceAtLeast(1f), (top - bottom + 2 * padding).coerceAtLeast(1f))
}

private fun rgb(color: Int) = PDColor(
    floatArrayOf((color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f),
    PDDeviceRGB.INSTANCE
)

internal fun PDDocument.appendAnnotations(indexes: List<InkIndex>, pageInks: Map<Int, List<InkStroke>>) {
    val byPage = indexes.groupBy { it.pageIndex }
    val inkPages = pageInks.filterValues { it.isNotEmpty() }
    for (number in byPage.keys + inkPages.keys) {
        if (number !in 0 until numberOfPages) continue
        val page = getPage(number)
        val annotations = page.annotations.toMutableList()
        var notes = 0
        for (item in byPage[number].orEmpty()) {
            val content = listOf(item.noteText, item.richText(),
                item.noteMarkdown, if (item.imagePaths.isEmpty()) "" else "图片批注（${item.imagePaths.size} 张）",
                if (item.inkStrokes.isEmpty()) "" else "手写批注（${item.inkStrokes.size} 笔）")
                .filter { it.isNotBlank() }.distinct().joinToString("\n\n")
            if (item.quads.isEmpty()) {
                // A standalone library note has no text selection to anchor. Export a standard PDF comment.
                if (content.isNotEmpty()) {
                    val box = page.cropBox
                    val size = minOf(16f, box.width, box.height)
                    val rows = (box.height / (size + 4)).toInt().coerceAtLeast(1)
                    val left = (box.lowerLeftX + (notes / rows) * (size + 4)).coerceAtMost(box.upperRightX - size)
                    val top = box.upperRightY - (notes % rows) * (size + 4)
                    notes++
                    annotations.add(PDAnnotationText().apply {
                        this.page = page
                        rectangle = PDRectangle(left, top - size, size, size)
                        color = rgb(item.color)
                        titlePopup = "InkIndex #${item.seqNo}"
                        contents = content
                        annotationName = item.indexId
                    })
                }
                continue
            }
            val xy = Coordinates(page, item.quads.size * 4)
            for (rect in item.quads) {
                xy.add(rect.left, rect.top)
                xy.add(rect.right, rect.top)
                xy.add(rect.left, rect.bottom)
                xy.add(rect.right, rect.bottom)
            }
            val annotation = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
            annotation.page = page
            annotation.quadPoints = xy.points
            annotation.rectangle = xy.bounds()
            annotation.color = rgb(item.color)
            annotation.isPrinted = true
            annotation.titlePopup = "InkIndex #${item.seqNo}"
            annotation.annotationName = item.indexId
            annotation.contents = "[InkIndex #${item.seqNo}] " + content.ifBlank { "（纯荧光标记）" }
            annotation.constructAppearances(this)
            annotations.add(annotation)
        }
        // Keep each page stroke editable and preserve its pen colour and weight.
        // Normalized strokes are local to the note editor and never belong on the page.
        for (stroke in inkPages[number].orEmpty()) {
            if (stroke.points.isEmpty() || stroke.isNormalized) continue
            val xy = Coordinates(page, maxOf(2, stroke.points.size))
            stroke.points.forEach { xy.add(it.x, it.y) }
            if (stroke.points.size == 1) xy.add(stroke.points[0].x + 0.01f, stroke.points[0].y)
            val width = stroke.widthPt.coerceAtLeast(0.1f)
            val annotation = PDAnnotationMarkup()
            annotation.cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
            annotation.page = page
            annotation.rectangle = xy.bounds(width)
            annotation.inkList = arrayOf(xy.points)
            annotation.borderStyle = PDBorderStyleDictionary().apply { setWidth(width) }
            annotation.color = rgb(stroke.color)
            annotation.isPrinted = true
            annotation.constructAppearances(this)
            annotations.add(annotation)
        }
        page.annotations = annotations
    }
}
