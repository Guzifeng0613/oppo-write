package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.ReaderPageLayout
import com.guzifeng.oppowrite.ui.ReaderSizing
import org.junit.Assert.*
import org.junit.Test

class ReaderPageLayoutTest {
    @Test fun mixedOrientationsFitAndKeepLocalCoordinatesAcrossRotationAndZoom() {
        val sizes = arrayOf(600f to 800f, 1024f to 512f, 2000f to 2600f)
        val fit = ReaderPageLayout(sizes, 660, 1f, 18)
        assertEquals(1.1f, fit.scale(0), 0.001f)
        assertEquals(.33f, fit.scale(2), .001f)
        assertEquals(0, fit.top(0))
        assertEquals(898, fit.top(1))
        assertEquals(1246, fit.top(2))
        for (page in sizes.indices) {
            assertTrue(fit.width(page) in 659..660)
            assertEquals(page, fit.pageAt(fit.top(page) + 40))
            val enlarged = fit.resize(1200, 1.8f)
            val offset = ReaderSizing.scrollAfterResize(125, fit.height(page), enlarged.height(page))
            assertEquals(page, enlarged.pageAt(enlarged.top(page) + offset))
            assertEquals(125f / fit.scale(page), offset / enlarged.scale(page), 1f)
        }
    }

    @Test fun highZoomLimitsPixelAllocationWithoutMovingHandwriting() {
        val metrics = ReaderPageLayout(arrayOf(595f to 842f), 2560, 3.2f, 12)
        assertTrue(metrics.width(0) > 8000)
        assertTrue(metrics.rasterWidth(0) < 2400)
        assertEquals(8192f / 595f, metrics.scale(0), .001f)
    }
}
