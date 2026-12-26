package com.guzifeng.oppowrite.scan

import android.graphics.Bitmap
import kotlin.math.roundToInt

/** Projection profiles for compact selections of level, printed English. Other layouts use ML Kit. */
internal class PrintedWords private constructor(val ink: IntArray, val width: Int, val words: List<ScanArea>) {
    // Normalization discards absolute height. In words made of x-height letters only,
    // compare the first glyph against the remaining ones before deciding W/w, O/o, etc.
    fun initialCase(text: String, box: ScanArea): String {
        if (text.length < 2 || text[0].lowercaseChar() !in "cosuvwxz" ||
            text.drop(1).any { it !in "acemnorsuvwxz" }) return text
        val boundary = box.left + box.width * 3 / 4
        var restTop = box.bottom
        for (y in box.top until box.bottom) {
            if ((boundary until box.right).any { ink[y * width + it] >= 100 }) {
                restTop = y
                break
            }
        }
        if (restTop == box.bottom) return text
        val difference = (restTop - box.top).toFloat() / box.height
        return when {
            difference in 0.17f..0.42f -> text[0].uppercaseChar() + text.drop(1)
            difference < .09f -> text[0].lowercaseChar() + text.drop(1)
            else -> text
        }
    }

    companion object {
        private const val MAX_PIXELS = 420_000

        fun detect(bitmap: Bitmap): PrintedWords? {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 5 || h < 7 || w.toLong() * h > MAX_PIXELS) return null
            val values = IntArray(w * h)
            bitmap.getPixels(values, 0, w, 0, 0, w, h)
            val histogram = IntArray(256)
            for (i in values.indices) {
                val pixel = values[i]
                val gray = (((pixel shr 16 and 255) * 77) + ((pixel shr 8 and 255) * 150) + ((pixel and 255) * 29)) shr 8
                values[i] = gray
                histogram[gray]++
            }
            // Normalize light and dark themes, ignoring a handful of extreme pixels.
            val background = histogram.indices.maxBy { histogram[it] }
            val dark = background < 128
            var foreground = background
            var samples = 0
            for (i in 0..255) {
                val index = if (dark) 255 - i else i
                samples += histogram[index]
                if (samples >= maxOf(8, values.size / 160)) {
                    foreground = index
                    break
                }
            }
            val delta = foreground - background
            if (kotlin.math.abs(delta) < 52) return null
            val conversion = IntArray(256) { ((it - background) * 255 / delta).coerceIn(0, 255) }
            val rows = IntArray(h)
            for (y in 0 until h) {
                var count = 0
                for (i in y * w until (y + 1) * w) {
                    val normalized = conversion[values[i]]
                    values[i] = normalized
                    if (normalized >= 100) count++
                }
                rows[y] = count
            }

            val result = mutableListOf<ScanArea>()
            val top = IntArray(w)
            val bottom = IntArray(w)
            var y = 0
            while (y < h) {
                while (y < h && rows[y] == 0) y++
                if (y >= h) break
                val start = y
                var end = y
                while (y < h && y - end <= 2) {
                    if (rows[y] > 0) end = y
                    y++
                }
                val lineHeight = end - start + 1
                if (lineHeight < 3) continue
                if (lineHeight !in 8..140) return null
                top.fill(h)
                bottom.fill(-1)
                for (line in start..end) for (x in 0 until w) {
                    if (values[line * w + x] < 100) continue
                    top[x] = minOf(top[x], line)
                    bottom[x] = line
                }
                val gap = maxOf(3, (lineHeight * .23f).roundToInt())
                var x = 0
                while (x < w) {
                    while (x < w && bottom[x] < 0) x++
                    if (x >= w) break
                    val left = x
                    var right = x
                    var t = h
                    var b = -1
                    while (x < w && x - right <= gap) {
                        if (bottom[x] >= 0) {
                            right = x
                            t = minOf(t, top[x])
                            b = maxOf(b, bottom[x])
                        }
                        x++
                    }
                    val area = ScanArea(left, t, right + 1, b + 1)
                    if (area.height < 7 || area.width < 3 || result.size >= 24) return null
                    result.add(area)
                }
            }
            return if (result.isEmpty()) null else PrintedWords(values, w, result)
        }
    }
}
