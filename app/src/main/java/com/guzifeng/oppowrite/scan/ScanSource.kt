package com.guzifeng.oppowrite.scan

import android.graphics.Rect
import android.view.View
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import com.guzifeng.oppowrite.ui.PdfPageView
import kotlin.math.roundToInt

internal data class ScanTarget(val packageName: String, val windowId: Int, val area: ScanArea, val window: ScanArea)

internal data class ScanSource(
    val blocks: List<ScreenBlock>,
    val target: ScanTarget?,
    val message: String? = null
)

/** Expose only visible PDF lines, never toolbars, controls, translation results or editor contents. */
internal object ReaderScanSource {
    var active: ((ScanArea?) -> Pair<ScanArea, List<ScreenBlock>>?)? = null

    fun read(viewport: View, pages: Collection<PdfPageView>, models: Map<Int, PageTextModel>,
             selection: ScanArea?): Pair<ScanArea, List<ScreenBlock>>? {
        if (!viewport.isShown) return null
        val rect = Rect()
        if (!viewport.getGlobalVisibleRect(rect)) return null
        // getGlobalVisibleRect is relative to the root view, even in multi-window mode.
        val offset = IntArray(2).also(viewport.rootView::getLocationOnScreen)
        rect.offset(offset[0], offset[1])
        val clip = rect.scanArea()
        val blocks = mutableListOf<ScreenBlock>()
        for (page in pages.sortedBy { it.pageIndex }) {
            if (!page.getGlobalVisibleRect(rect)) continue
            val model = models[page.pageIndex] ?: return null
            val location = IntArray(2).also(page::getLocationOnScreen)
            val scale = page.getScalePxPerPt()
            var line: ScreenBlock? = null
            val text = StringBuilder()
            fun flush() {
                val current = line
                if (current != null && text.isNotBlank()) blocks.add(current.copy(text = text.toString().trim()))
                text.clear()
                line = null
            }
            for (c in model.chars) {
                val l = location[0] + (c.left * scale).roundToInt()
                val t = location[1] + (c.top * scale).roundToInt()
                val r = location[0] + (c.right * scale).roundToInt()
                val b = location[1] + (c.bottom * scale).roundToInt()
                if (!clip.contains((l + r) / 2, (t + b) / 2)) continue
                if (selection != null && c.ch.isWhitespace()) {
                    flush()
                    continue
                }
                val old = line
                if (old != null && (t >= old.bottom || b <= old.top ||
                        l - old.right > old.height * (if (selection == null) 3f else .22f))) flush()
                line = line?.let { ScreenBlock("", minOf(l, it.left), minOf(t, it.top),
                    maxOf(r, it.right), maxOf(b, it.bottom)) } ?: ScreenBlock("", l, t, r, b)
                text.append(c.ch)
            }
            flush()
        }
        return clip to blocks
    }
}

internal fun Rect.scanArea() = ScanArea(left, top, right, bottom)
