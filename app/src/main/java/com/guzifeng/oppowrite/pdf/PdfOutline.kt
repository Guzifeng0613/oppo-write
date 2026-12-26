package com.guzifeng.oppowrite.pdf

import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlin.concurrent.withLock

internal data class Chapter(val title: String, val page: Int, val depth: Int, val offsetPt: Float = 0f)

/** Read bookmarks on the document I/O thread. Skip broken destinations and cyclic outlines. */
internal fun PdfDoc.readOutline(): List<Chapter> = session.lock.withLock {
    val pdf = session.obtainPdfBoxDoc() ?: return@withLock emptyList()
    val first = pdf.documentCatalog.documentOutline?.firstChild ?: return@withLock emptyList()
    val pages = pdf.pages.withIndex().associate { it.value.cosObject to it.index }
    val result = mutableListOf<Chapter>()
    val visited = hashSetOf<com.tom_roush.pdfbox.cos.COSDictionary>()
    fun visit(start: PDOutlineItem, depth: Int) {
        var node: PDOutlineItem? = start
        while (node != null && visited.size < 5000) {
            val item = node
            if (!visited.add(item.cosObject)) break
            runCatching {
                val page = item.findDestinationPage(pdf) ?: return@runCatching
                val index = pages[page.cosObject] ?: return@runCatching
                val top = (item.destination as? PDPageXYZDestination)?.top ?: -1
                val y = if (top > 0) (page.cropBox.upperRightY - top).coerceIn(0f, page.cropBox.height) else 0f
                result += Chapter(item.title?.trim().orEmpty().ifBlank { "第 ${index + 1} 页" }, index, depth, y)
            }
            if (depth < 12) item.firstChild?.let { visit(it, depth + 1) }
            node = item.nextSibling
        }
    }
    visit(first, 0)
    result
}

private val numberedHeading = Regex("""^(\d{1,2}(?:\.\d{1,2}){0,4})[.、]?\s+\p{L}.*""")
private val chapterHeading = Regex("""^(第[零一二三四五六七八九十百千0-9]+[章节篇部]|Chapter\s+\d+).*""", RegexOption.IGNORE_CASE)
private val commonHeading = Regex(
    """Abstract|Introduction|Methods?|Results?|Discussion|Conclusions?|References|Acknowledg(e)?ments?|摘要|引言|绪论|研究方法|结果|讨论|结论|参考文献|致谢""",
    RegexOption.IGNORE_CASE
)

/** Fallback only for PDFs without bookmarks. Use line positions from the selection text layer. */
internal fun inferChapters(page: Int, model: com.guzifeng.oppowrite.data.PageTextModel): List<Chapter> {
    val result = mutableListOf<Chapter>()
    val line = StringBuilder()
    var top = 0f
    var center = 0f
    var height = 0f
    fun finish() {
        val text = line.toString().trim()
        line.clear()
        if (text.length !in 2..88 || text.last() in ".。；;!?！？" || "..." in text) return
        val number = numberedHeading.matchEntire(text)?.groupValues?.get(1)
        val depth = when {
            number != null -> number.count { it == '.' }
            commonHeading.matches(text) -> 0
            chapterHeading.matches(text) -> if (text.substringBefore(" ").contains('节')) 1 else 0
            else -> return
        }
        result.add(Chapter(text, page, depth, (top - 10f).coerceAtLeast(0f)))
    }
    for (c in model.chars) {
        if (c.ch.isWhitespace()) {
            if (line.isNotEmpty() && line.last() != ' ') line.append(' ')
            continue
        }
        val y = (c.top + c.bottom) / 2f
        if (line.isNotEmpty() && kotlin.math.abs(y - center) > height * .65f) finish()
        if (line.isEmpty()) {
            top = c.top
            center = y
            height = (c.bottom - c.top).coerceAtLeast(2f)
        }
        line.append(c.ch)
    }
    finish()
    return result
}
