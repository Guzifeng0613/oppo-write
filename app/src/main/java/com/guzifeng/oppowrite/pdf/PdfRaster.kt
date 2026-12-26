package com.guzifeng.oppowrite.pdf

import kotlin.math.sqrt

/** Only raster resolution is capped. Layout, text and strokes always use the actual PDF size. */
internal object PdfRaster {
    const val MAX_HEIGHT = 6144
    fun width(requested: Int, width: Float, height: Float): Int {
        val aspect = height.coerceAtLeast(1f) / width.coerceAtLeast(1f)
        val safe = minOf(4096f, MAX_HEIGHT / aspect, sqrt(7_500_000f / aspect))
        return requested.coerceIn(1, safe.toInt().coerceAtLeast(1))
    }
}
