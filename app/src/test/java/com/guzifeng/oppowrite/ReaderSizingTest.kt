package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.ui.ReaderSizing
import org.junit.Assert.*
import org.junit.Test

class ReaderSizingTest {
    @Test fun landscapeUsesThreePanesAndKeepsThePaperLargest() {
        for (width in listOf(900, 980, 1280, 1600, 2048)) {
            val sizes = ReaderSizing.calculate(width, 780, 1f)
            assertTrue(sizes.docked)
            val paper = width - sizes.navigation - sizes.inspector - 4 * sizes.gutter
            assertTrue(paper > sizes.navigation && paper > sizes.inspector)
        }
    }

    @Test fun portraitAndNarrowSplitsUseOverlaysInsteadOfReservingPaperSpace() {
        for ((w, h) in listOf(320 to 640, 375 to 810, 720 to 480, 840 to 1200, 1200 to 1600)) {
            val sizes = ReaderSizing.calculate(w, h, 1f)
            assertFalse(sizes.docked)
            for (panel in listOf(sizes.navigation, sizes.inspector, sizes.shelf)) {
                assertTrue(panel in 1..(w - 3 * sizes.gutter))
            }
        }
    }

    @Test fun widthDependsOnWindowAndDensity() {
        val small = ReaderSizing.calculate(1024, 760, 1f)
        val large = ReaderSizing.calculate(1560, 1100, 1f)
        assertTrue(small.inspector < large.inspector && small.navigation < large.navigation)
        assertFalse(ReaderSizing.calculate(1560, 1100, 2f).docked)
        assertTrue(ReaderSizing.calculate(2560, 1760, 2f).docked)
        assertTrue(ReaderSizing.calculate(1360, 2200, 2f).stacked)
    }

    @Test fun readingPositionIsRelativeToThePageNotTheWindow() {
        assertEquals(585, ReaderSizing.scrollAfterResize(390, 1000, 1500))
        assertEquals(390, ReaderSizing.scrollAfterResize(585, 1500, 1000))
        assertEquals(0, ReaderSizing.scrollAfterResize(-4, 1000, 1500))
        assertEquals(800, ReaderSizing.scrollAfterResize(1012, 1000, 800))
    }
}
