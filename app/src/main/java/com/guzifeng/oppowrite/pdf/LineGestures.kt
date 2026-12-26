package com.guzifeng.oppowrite.pdf

import com.guzifeng.oppowrite.pdf.StrokeTextCore.PageLayout
import kotlin.math.abs

/** A return stroke is a change of reading line, not a broad diagonal stroke through the page. */
internal object LineGestures {
    data class Row(
        val ids: List<Int>, val y: Float, val height: Float, val left: Float, val right: Float, val column: Int
    ) {
        fun near(x: Float, y: Float) = abs(this.y - y) <= height * .92f &&
            x >= left - height * 1.6f && x <= right + height * 1.6f
    }

    fun rows(layout: PageLayout): List<Row> {
        val boxes = layout.boxes
        return layout.rowBandIndices.mapIndexedNotNull { i, indices ->
            val ids = indices.filter { layout.characters?.getOrNull(it)?.isWhitespace() != true }
                .sortedBy { boxes[it].left }
            if (ids.isEmpty()) return@mapIndexedNotNull null
            val left = boxes[ids.first()].left
            val right = boxes[ids.last()].right
            val col = if (layout.splitX != null && (left + right) / 2 > layout.splitX) 1 else 0
            Row(indices.sortedBy { boxes[it].left }, layout.bandMeanY[i], layout.bandAvgH[i], left, right, col)
        }.sortedBy { it.y }
    }

    fun select(layout: PageLayout, points: List<FloatArray>): PureMatchResult? {
        if (points.size < 2) return null
        val a = points.first()
        val b = points.last()
        val dy = b[1] - a[1]
        if (abs(dy) < 4f) return null
        val rows = layout.lines
        val first = rows.asSequence().filter { it.near(a[0], a[1]) }.minByOrNull { abs(it.y - a[1]) }
            ?: return null
        val h = first.height
        if (abs(dy) < .78f * h) return null
        val col = first.column
        val down = dy > 0 && abs(a[0] - b[0]) <= maxOf(h, dy * .25f) &&
            points.maxOf { it[0] } - points.minOf { it[0] } <= maxOf(1.4f * h, dy * .32f) &&
            points.minOf { it[1] } >= a[1] - .65f * h && points.maxOf { it[1] } <= b[1] + .65f * h
        if (down) {
            val touched = rows.filter { it.column == col && it.y >= first.y && it.y <= b[1] + it.height * .5f }
            if (touched.size < 2) return null
            return compose(layout, touched, null, null)
        }
        val last = rows.asSequence().filter { it.column == col && it.near(b[0], b[1]) }
            .minByOrNull { abs(it.y - b[1]) } ?: return null
        if (first === last) return null
        val upper = if (first.y < last.y) first else last
        val lower = if (first.y < last.y) last else first
        val path = if (first === upper) points else points.asReversed()
        var rightmost = path.first()[0]
        var returnDistance = 0f
        for (point in path) {
            returnDistance = maxOf(returnDistance, rightmost - point[0])
            rightmost = maxOf(rightmost, point[0])
        }
        val minimum = minOf(upper.right - upper.left, lower.right - lower.left)
        if (returnDistance < maxOf(1.65f * h, minimum * .25f)) return null
        val touched = rows.filter { it.column == col && it.y in upper.y..lower.y }
        if (touched.zipWithNext().any { (p, q) -> q.y - p.y > maxOf(p.height, q.height) * 4.5f }) return null
        return compose(layout, touched, path.first()[0], path.last()[0])
    }

    private fun compose(layout: PageLayout, rows: List<Row>, start: Float?, end: Float?): PureMatchResult? {
        val boxes = layout.boxes
        val text = layout.characters
        val ids = ArrayList<Int>()
        val rects = ArrayList<FloatArray>()
        for ((index, row) in rows.withIndex()) {
            val chars = row.ids
            fun word(i: Int): Boolean {
                if (i !in chars.indices) return false
                val ch = text?.getOrNull(chars[i]) ?: return false
                return ch.code < 0x2e80 && (ch.isLetterOrDigit() || ch == '\'' || ch == '-')
            }
            var lo = 0
            var hi = chars.lastIndex
            if (index == 0 && start != null) {
                lo = chars.indices.minBy { abs(boxes[chars[it]].centerX - start) }
                while (word(lo) && word(lo - 1) && boxes[chars[lo]].left - boxes[chars[lo-1]].right < row.height * .24f) lo--
            }
            if (index == rows.lastIndex && end != null) {
                hi = chars.indices.minBy { abs(boxes[chars[it]].centerX - end) }
                while (word(hi) && word(hi + 1) && boxes[chars[hi+1]].left - boxes[chars[hi]].right < row.height * .24f) hi++
            }
            while (lo <= hi && text?.getOrNull(chars[lo])?.isWhitespace() == true) lo++
            while (hi >= lo && text?.getOrNull(chars[hi])?.isWhitespace() == true) hi--
            if (lo > hi) continue
            val part = chars.subList(lo, hi + 1)
            ids.addAll(part)
            rects.add(floatArrayOf(part.minOf { boxes[it].left }, part.minOf { boxes[it].top },
                part.maxOf { boxes[it].right }, part.maxOf { boxes[it].bottom }))
        }
        if (rects.isEmpty()) return null
        return PureMatchResult(ids.min(), ids.max() + 1, rects, ids, wholeLines = start == null)
    }
}
