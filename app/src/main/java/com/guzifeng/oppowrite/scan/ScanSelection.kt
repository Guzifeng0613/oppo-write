package com.guzifeng.oppowrite.scan

import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import kotlin.math.max
import kotlin.math.min

/** Absolute screen pixels. Works in every drag direction and never goes outside the active document. */
internal data class ScanArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    fun intersect(other: ScanArea) = ScanArea(max(left, other.left), max(top, other.top),
        min(right, other.right), min(bottom, other.bottom))

    fun selection(x1: Int, y1: Int, x2: Int, y2: Int, minSize: Int): ScanArea {
        val x = min(x1, x2)
        val y = min(y1, y2)
        val w = max(x1, x2) - x
        val h = max(y1, y2) - y
        val halfHeight = if (h < minSize) minSize / 2 else 0
        val halfWidth = if (w < minSize) minSize / 2 else 0
        return intersect(ScanArea(x - halfWidth, y - halfHeight, x + w + halfWidth, y + h + halfHeight))
    }

    fun covers(block: ScreenBlock) = contains((block.left + block.right) / 2, block.centerY)

    /** Handles a narrow selection within a long accessible paragraph without requesting a screenshot. */
    fun overlapsText(block: ScreenBlock): Boolean {
        val w = min(right, block.right) - max(left, block.left)
        val h = min(bottom, block.bottom) - max(top, block.top)
        return w > 0 && h > 0 && 2 * h >= min(height, block.height) && 2 * w >= min(width, block.width)
    }
}

internal object ScanSelection {
    /** A capital I and a lower-case l have identical outlines in many sans-serif fonts.
     * Only resolve unlikely English onsets in prose. Leave formulas, units and identifiers alone. */
    fun resolveInitials(words: List<ScreenBlock>): List<ScreenBlock> = words.mapIndexed { index, word ->
        val spelling = word.text.trimEnd('.', ',', ';', ':', '!', '?')
        val before = words.getOrNull(index - 1)?.text
        val after = words.getOrNull(index + 1)?.text
        val startsSentence = before?.lastOrNull() in listOf('.', '?', '!')
        val prose = spelling.length >= 4 && (startsSentence || before?.firstOrNull()?.isUpperCase() == true ||
            after?.firstOrNull()?.isUpperCase() == true)
        val shortIntro = spelling.length == 2 && startsSentence && after != null && after.length >= 3 &&
            after.all(Char::isLowerCase)
        if ((prose || shortIntro) && spelling[0] == 'l' && spelling[1] in "bcdfghkmnpqrstxz" &&
            spelling.all { it in 'a'..'z' }) {
            word.copy(text = "I" + word.text.drop(1))
        } else word
    }

    fun hit(words: List<ScreenBlock>, x: Int, y: Int, tolerance: Int): Int {
        var winner = -1
        var distance = Int.MAX_VALUE
        words.forEachIndexed { i, word ->
            val dx = maxOf(0, word.left - x, x - word.right)
            val dy = maxOf(0, word.top - y, y - word.bottom)
            if (dx > tolerance || dy > tolerance) return@forEachIndexed
            val d = dx * dx + 2 * dy * dy
            if (d < distance) {
                distance = d
                winner = i
            }
        }
        return winner
    }

    fun text(words: List<ScreenBlock>, from: Int, to: Int): String {
        if (from !in words.indices || to !in words.indices) return ""
        return ScreenScanCore.joinSelection(words.subList(min(from, to), max(from, to) + 1))
    }
}
