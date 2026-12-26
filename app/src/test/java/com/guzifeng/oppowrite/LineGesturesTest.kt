package com.guzifeng.oppowrite

import com.guzifeng.oppowrite.pdf.LineGestures
import com.guzifeng.oppowrite.pdf.PtBox
import com.guzifeng.oppowrite.pdf.StrokeTextCore
import org.junit.Assert.*
import org.junit.Test

class LineGesturesTest {
    private fun row(y: Float, x: Float, length: Int) = List(length) {
        PtBox(x + it * 7, y, x + it * 7 + 7, y + 11)
    }
    private fun point(x: Int, y: Int) = floatArrayOf(x.toFloat(), y.toFloat())

    @Test fun aReturnWithSparseOrDenseEventsKeepsOnlyTailAndHead() {
        val first = "Read the important"
        val second = "result here next"
        val layout = StrokeTextCore.PageLayout(row(80f, 10f, first.length) +
            row(98f, 10f, second.length), first + second)
        val path = listOf(point(101, 85), point(139, 85), point(110, 90), point(53, 95),
            point(11, 102), point(34, 103))
        for (p in listOf(path, path.asReversed(), listOf(path.first(), path.last()))) {
            val match = checkNotNull(StrokeTextCore.recognizePrepared(layout, p, 14f))
            assertFalse(match.wholeLines)
            assertEquals(2, match.lineRects.size)
            assertEquals(9, match.fromIndex)
            assertEquals(first.length + 6, match.toIndexExclusive)
            assertEquals("importantresult", match.orderedIndices.map { (first+second)[it] }.joinToString(""))
            assertEquals(73f, match.lineRects.first()[0], .1f)
            assertEquals(52f, match.lineRects.last()[2], .1f)
        }
    }

    @Test fun downGestureSelectsShortAndLongRowsInOnlyOneColumn() {
        val boxes = (0..4).flatMap { n -> row(80f + n * 18, 10f, if (n == 2) 3 else 22) +
            row(80f + n * 18, 245f, 22) }
        val layout = StrokeTextCore.PageLayout(boxes)
        assertNotNull(layout.splitX)
        val stroke = listOf(point(90, 102), point(93, 112), point(91, 138))
        val match = checkNotNull(StrokeTextCore.recognizePrepared(layout, stroke, 14f))
        assertTrue(match.wholeLines)
        assertEquals(3, match.lineRects.size)
        assertEquals(47, match.orderedIndices.size)
        assertTrue(match.lineRects.all { it[2] < 175 })
        assertEquals(31f, match.lineRects[1][2], 0f)
        assertNull(LineGestures.select(layout, stroke.asReversed()))
        assertNull(LineGestures.select(layout, listOf(point(208, 102), point(209, 146))))
        assertNull(LineGestures.select(layout, listOf(point(90, 102), point(91, 108))))
        val right = checkNotNull(LineGestures.select(layout, listOf(point(264, 85), point(273, 157))))
        assertEquals(5, right.lineRects.size)
        assertTrue(right.lineRects.all { it[0] >= 245 })
    }
}
