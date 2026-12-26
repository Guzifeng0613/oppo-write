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
