package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.scan.OverlayBounds
import com.guzifeng.oppowrite.scan.ScanArea
import com.guzifeng.oppowrite.scan.ScanSelection
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import org.junit.Assert.*
import org.junit.Test

class ScanSelectionTest {
    private val page = ScanArea(40, 60, 810, 910)

    @Test fun rectangleClipsInAllDragDirections() {
        val expected = ScanArea(40, 70, 395, 910)
        for ((x1, x2) in listOf(30 to 395, 395 to 30))
            for ((y1, y2) in listOf(70 to 1010, 1010 to 70))
                assertEquals(expected, page.selection(x1, y1, x2, y2, 20))
        val thin = page.selection(100, 90, 310, 90, 20)
        assertEquals(ScanArea(100, 80, 310, 100), thin)
        assertFalse(page.contains(810, 70))
    }

    @Test fun gestureHoldsReadingOrderAcrossLineEndAndClosesHyphens() {
        val words = listOf(
            ScreenBlock("local", 300, 100, 370, 119),
            ScreenBlock("trans-", 390, 100, 470, 119),
            ScreenBlock("lation", 55, 130, 130, 148),
            ScreenBlock("models", 147, 131, 206, 148)
        )
        assertEquals(1, ScanSelection.hit(words, 394, 103, 8))
        assertEquals(1, ScanSelection.hit(words, 386, 121, 8))
        assertEquals(3, ScanSelection.hit(words, 147, 144, 8))
        assertEquals(-1, ScanSelection.hit(words, 315, 133, 8))
        assertEquals("local translation models", ScanSelection.text(words, 3, 0))
        assertEquals("translation", ScanSelection.text(words, 1, 2))
        assertEquals("", ScanSelection.text(words, 1, -1))
    }

    @Test fun ambiguousInitialsRespectProseAndMath() {
        fun read(text: String) = ScanSelection.resolveInitials(text.split(" ").map {
            ScreenBlock(it, 0, 0, 1, 1)
        }).joinToString(" ") { it.text }
        assertEquals("Signal. In this case", read("Signal. ln this case"))
        assertEquals("Medical Imaging Centre", read("Medical lmaging Centre"))
        assertEquals("log x = ln x", read("log x = ln x"))
        assertEquals("Data. ln(x) and lncRNA", read("Data. ln(x) and lncRNA"))
        assertEquals("Low light exposure", read("Low light exposure"))
        assertEquals("Text. Lines of type", read("Text. Lines of type"))
    }

    @Test fun resizeAndRotateKeepTheGripInView() {
        val rect = OverlayBounds(20, 56, 360, 450)
        fun move(dx: Int, dy: Int, resize: Boolean) = rect.drag(dx, dy, resize, 960, 540, 296, 260)
        assertEquals(OverlayBounds(600, 0, 360, 450), move(1000, -88, false))
        assertEquals(OverlayBounds(20, 56, 940, 484), move(940, 660, true))
        assertEquals(OverlayBounds(20, 56, 296, 260), move(-500, -600, true))
        assertEquals(OverlayBounds(0, 0, 240, 200), rect.fit(240, 200, 296, 260))
    }
}
