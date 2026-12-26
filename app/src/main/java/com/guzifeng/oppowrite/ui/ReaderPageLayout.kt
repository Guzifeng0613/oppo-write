package com.guzifeng.oppowrite.ui

import com.guzifeng.oppowrite.pdf.PdfRaster

/** One fit scale per PDF page. Prefix offsets make scrolling and bookmark jumps independent of book length. */
internal class ReaderPageLayout(
    private val sizes: Array<Pair<Float, Float>>,
    val viewportWidth: Int,
    val zoom: Float,
    private val gap: Int
) {
    private val pageWidth = (viewportWidth * zoom).toInt().coerceAtLeast(64)
    private val scales = FloatArray(sizes.size)
    private val bottoms = IntArray(sizes.size)

    init {
        var start = 0L
        sizes.forEachIndexed { index, (width, height) ->
            val scale = pageWidth / width.coerceAtLeast(1f)
            scales[index] = scale
            val bottom = start + (height * scale).toInt().coerceAtLeast(64)
            bottoms[index] = bottom.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            start = bottom + gap
        }
    }

    fun resize(viewport: Int, factor: Float) = ReaderPageLayout(sizes, viewport, factor, gap)
    fun scale(page: Int): Float = scales.getOrNull(page) ?: 1f
    fun width(page: Int) = (sizes[page].first * scale(page)).toInt().coerceIn(64, pageWidth)
    fun height(page: Int) = (sizes[page].second * scale(page)).toInt().coerceAtLeast(64)
    fun top(page: Int) = if (page <= 0 || bottoms.isEmpty()) 0
        else (bottoms[(page - 1).coerceAtMost(bottoms.lastIndex)].toLong() + gap).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun pageAt(y: Int): Int {
        var lo = 0
        var hi = bottoms.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (y <= bottoms[mid]) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** Bound a raster independently of layout. A highly zoomed page must not allocate hundreds of MB. */
    fun rasterWidth(page: Int): Int {
        val (widthPt, heightPt) = sizes[page]
        return PdfRaster.width(width(page), widthPt, heightPt)
    }
}
