package com.guzifeng.oppowrite.zotero

import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import com.guzifeng.oppowrite.data.HighlightColors
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class PositionedMark(
    val key: String, val page: Int, val quads: List<RectF>, val color: Int, val quote: String, val comment: String
)

internal data class ImportedPdf(
    val file: File, val pages: Int, val highlights: List<PositionedMark>,
    val ink: Map<Int, List<InkStroke>>, val unplaced: List<ZoteroMark>
)

/** Inverse of the reader's PDF export transform. A crop box need not start at (0, 0). */
private class DisplayPage(page: PDPage) {
    private val box = page.cropBox
    private val turn = (page.rotation % 360 + 360) % 360
    val width = if (turn == 90 || turn == 270) box.height else box.width
    val height = if (turn == 90 || turn == 270) box.width else box.height

    fun point(x: Float, y: Float): PointF = when (turn) {
        90 -> PointF(y - box.lowerLeftY, x - box.lowerLeftX)
        180 -> PointF(box.upperRightX - x, y - box.lowerLeftY)
        270 -> PointF(box.upperRightY - y, box.upperRightX - x)
        else -> PointF(x - box.lowerLeftX, box.upperRightY - y)
    }

    fun rect(values: List<Float>): RectF? {
        if (values.size !in setOf(4, 8) || values.any { !it.isFinite() }) return null
        val points = values.chunked(2).map { point(it[0], it[1]) }
        val rect = RectF(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        return rect.takeIf { !it.isEmpty && it.intersect(0f, 0f, width, height) }
    }
}

private fun PDAnnotation.rgb(): Int {
    val c = color?.components ?: return HighlightColors.yellow
    fun channel(value: Float) = (value.coerceIn(0f, 1f) * 255).roundToInt()
    return when (c.size) {
        1 -> channel(c[0]).let { Color.rgb(it, it, it) }
        3 -> Color.rgb(channel(c[0]), channel(c[1]), channel(c[2]))
        4 -> Color.rgb(channel((1 - c[0]) * (1 - c[3])), channel((1 - c[1]) * (1 - c[3])),
            channel((1 - c[2]) * (1 - c[3])))
        else -> HighlightColors.yellow
    }
}

private fun PageTextModel.selected(rects: List<RectF>): String = buildString {
    for (c in chars) {
        if (rects.any { it.contains((c.left + c.right) / 2, (c.top + c.bottom) / 2) }) append(c.ch)
        else if (isNotEmpty() && last() != ' ' && c.ch.isWhitespace()) append(' ')
    }
}.replace(Regex("\\s+"), " ").trim()

private fun Char.indexable() = !isWhitespace() && this != '\u00ad' && this != '\u200b'

private class QuoteSearch(val model: PageTextModel) {
    private val positions = model.chars.indices.filter { model.chars[it].ch.indexable() }
    private val text = buildString { positions.forEach { append(model.chars[it].ch) } }
    fun find(quote: String): List<RectF>? {
        val key = quote.filter { it.indexable() }
        if (key.isEmpty()) return null
        val first = text.indexOf(key)
        if (first < 0) return null
        if (text.indexOf(key, first + 1) >= 0) return emptyList() // repeated on this page
        return model.quadsForRange(positions[first], positions[first + key.length - 1] + 1)
    }
}

private fun List<RectF>.near(other: List<RectF>) = isNotEmpty() && size == other.size && indices.all { i ->
    val a = this[i]
    val b = other[i]
    abs(a.left - b.left) <= 1.5f && abs(a.right - b.right) <= 1.5f &&
        abs(a.top - b.top) <= 1.5f && abs(a.bottom - b.bottom) <= 1.5f
}

/** Only detach annotations we can represent. The source file is never modified. */
internal object ZoteroPdf {
    fun read(source: File, output: () -> File, input: List<ZoteroMark>): ImportedPdf = PDDocument.load(source).use { pdf ->
        val pages = pdf.numberOfPages
        require(pages > 0) { "PDF 没有可阅读的页面" }
        val marks = mutableListOf<PositionedMark>()
        val annotationIds = hashSetOf<String>()
        val strokes = mutableMapOf<Int, MutableList<InkStroke>>()
        val pending = input.distinctBy { it.key }.associateBy { it.key }.toMutableMap()
        val found = mutableMapOf<String, PositionedMark>()
        val ambiguous = mutableSetOf<String>()
        // A printed page label (e.g. "iv" or "365") is not a PDF page number. Use an actual
        // PDF label mapping when it is unambiguous and otherwise locate the quote in the text.
        val labels by lazy {
            runCatching {
                pdf.documentCatalog.pageLabels?.labelsByPageIndices?.withIndex()
                    ?.groupBy({ it.value }, { it.index })?.mapValues { it.value.singleOrNull() }
            }.getOrNull().orEmpty()
        }
        val byPage = pending.values.groupBy { mark ->
            mark.page ?: mark.pageLabel.takeIf(String::isNotEmpty)?.let { labels[it] }
        }
        val unknown = byPage[null].orEmpty().filter { it.quote.isNotBlank() }
        var changed = false
        val editable = !pdf.isEncrypted && pdf.signatureDictionaries.isEmpty()
        for ((number, page) in pdf.pages.withIndex()) {
            val annotations = if (editable) runCatching { page.annotations.toMutableList() }
                .getOrDefault(mutableListOf()) else mutableListOf()
            if (annotations.isEmpty() && byPage[number].isNullOrEmpty() && unknown.isEmpty()) continue
            val display = DisplayPage(page)
            val model by lazy {
                runCatching { PdfEngine.extractSinglePageTextWithPdfBox(pdf, number, display.width, display.height) }.getOrNull()
            }
            val search by lazy { model?.let(::QuoteSearch) }
            val native = mutableListOf<PositionedMark>()
            val detached = mutableSetOf<PDAnnotation>()
            for ((index, annotation) in annotations.withIndex()) {
                // PDF annotation names only identify entries on one page. Keep the first
                // imported ID stable and disambiguate repetitions on other pages.
                val name = annotation.annotationName?.takeIf(String::isNotBlank) ?: "$number-$index"
                var id = name
                var suffix = 0
                while (!annotationIds.add(id)) id = "$name:$number:$index:${suffix++}"
                val comment = annotation.contents.orEmpty().trim()
                val color = annotation.rgb()
                when {
                    annotation is PDAnnotationTextMarkup && annotation.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT -> {
                        val points = annotation.quadPoints ?: continue
                        if (points.size !in 8..40000 || points.size % 8 != 0) continue
                        val rects = points.toList().chunked(8).mapNotNull(display::rect)
                        if (rects.size != points.size / 8) continue
                        native.add(PositionedMark("pdf:$id", number, rects, color, model?.selected(rects).orEmpty(), comment))
                    }
                    annotation is PDAnnotationMarkup && annotation.subtype == PDAnnotationMarkup.SUB_TYPE_INK -> {
                        val ink = annotation.inkList ?: continue
                        if (ink.isEmpty() || ink.any { it.isEmpty() || it.size % 2 != 0 || it.any { v -> !v.isFinite() } }) continue
                        val width = (annotation.borderStyle?.width ?: 1.5f).coerceIn(0.1f, 100f)
                        val target = strokes.getOrPut(number) { mutableListOf() }
                        for (path in ink) {
                            val points = MutableList(path.size / 2) { i -> display.point(path[i * 2], path[i * 2 + 1]) }
                            target.add(InkStroke(color, width, points))
                        }
                        if (comment.isNotBlank()) native.add(PositionedMark("ink:$id", number, emptyList(), color, "", comment))
                    }
                    annotation.subtype == "Text" && comment.isNotBlank() ->
                        native.add(PositionedMark("text:$id", number, emptyList(), color, "", comment))
                    else -> continue
                }
                detached.add(annotation)
            }
            if (detached.isNotEmpty()) {
                val cos = detached.mapTo(hashSetOf()) { it.cosObject }
                annotations.removeAll { it in detached || (it.subtype == "Popup" &&
                    it.cosObject.getDictionaryObject("Parent") in cos) }
                page.annotations = annotations
                changed = true
            }
            marks.addAll(native)
            for (mark in byPage[number].orEmpty() + unknown) {
                if (mark.key in ambiguous) continue
                val coords = if (mark.rects.isEmpty() || (mark.page == null && labels[mark.pageLabel] != number))
                    emptyList() else mark.rects.mapNotNull(display::rect)
                val rects = coords.ifEmpty { search?.find(mark.quote) ?: continue }
                if (rects.isEmpty() || found.containsKey(mark.key)) {
                    found.remove(mark.key)
                    ambiguous.add(mark.key)
                    continue
                }
                found[mark.key] = PositionedMark(mark.key, number, rects, mark.color,
                    mark.quote.ifBlank { model?.selected(rects).orEmpty() }, mark.comment)
            }
        }
        for ((key, mark) in found) {
            pending.remove(key)
            val duplicate = marks.indexOfFirst { it.page == mark.page && it.quads.near(mark.quads) }
            if (duplicate < 0) marks.add(mark)
            else {
                val old = marks[duplicate]
                marks[duplicate] = old.copy(quote = mark.quote.ifBlank { old.quote }, color = mark.color,
                    comment = listOf(old.comment, mark.comment).filter(String::isNotBlank).distinct().joinToString("\n"))
            }
        }
        val file = if (changed) output().also { pdf.save(it) } else source
        ImportedPdf(file, pages, marks, strokes, pending.values.toList())
    }
}
