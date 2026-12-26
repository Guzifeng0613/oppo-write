package com.guzifeng.oppowrite.scan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import java.io.Closeable
import kotlin.math.roundToInt

/** One bundled Latin model per active scanner. Run on a worker only. The caller owns [Bitmap]. */
internal class EnglishOcr : Closeable {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    data class Result(val words: List<ScreenBlock>, val ms: Long)

    /** A small selected area stays at native resolution. Large screens have a bounded working set. */
    fun recognize(source: Bitmap, bounds: Rect = Rect(0, 0, source.width, source.height)): Result {
        val started = SystemClock.elapsedRealtime()
        val factor = minOf(1f, 1920f / maxOf(source.width, source.height),
            kotlin.math.sqrt(2_100_000f / (source.width.toFloat() * source.height)))
        val scaled = if (factor == 1f) source else Bitmap.createScaledBitmap(source,
            (source.width * factor).roundToInt().coerceAtLeast(1),
            (source.height * factor).roundToInt().coerceAtLeast(1), true)
        // Very thin stylus selections can be smaller than the recognizer's 32 px minimum.
        // Pad with a corner colour from the selection, never pixels from outside the rectangle.
        val dx = ((48 - scaled.width + 1) / 2).coerceAtLeast(0)
        val dy = ((48 - scaled.height + 1) / 2).coerceAtLeast(0)
        val input = if (dx == 0 && dy == 0) scaled else Bitmap.createBitmap(
            scaled.width + 2 * dx, scaled.height + 2 * dy, Bitmap.Config.ARGB_8888
        ).apply {
            eraseColor(scaled.getPixel(0, 0))
            Canvas(this).drawBitmap(scaled, dx.toFloat(), dy.toFloat(), null)
        }
        try {
            val result = Tasks.await(recognizer.process(InputImage.fromBitmap(input, 0)))
            val scaleX = bounds.width().toFloat() / scaled.width
            val scaleY = bounds.height().toFloat() / scaled.height
            fun x(pixel: Int) = bounds.left + ((pixel - dx).coerceIn(0, scaled.width) * scaleX).roundToInt()
            fun y(pixel: Int) = bounds.top + ((pixel - dy).coerceIn(0, scaled.height) * scaleY).roundToInt()
            val lines = linkedMapOf<ScreenBlock, List<ScreenBlock>>()
            for (block in result.textBlocks) for (line in block.lines) {
                val words = line.elements.mapNotNull { word ->
                    val box = word.boundingBox ?: return@mapNotNull null
                    val text = word.text.trim()
                    if (box.isEmpty || text.isBlank() || word.confidence in 0.001f..0.22f) return@mapNotNull null
                    ScreenBlock(text, x(box.left), y(box.top), x(box.right), y(box.bottom))
                        .takeIf { it.width > 0 && it.height > 0 }
                }.sortedBy { it.left }
                if (words.isEmpty() || words.none { w -> w.text.any(Char::isLetterOrDigit) }) continue
                val row = ScreenBlock(line.text, words.minOf { it.left }, words.minOf { it.top },
                    words.maxOf { it.right }, words.maxOf { it.bottom })
                lines[row] = words
            }
            val ordered = ScreenScanCore.orderReadingFlow(lines.keys.toList(), bounds.width().coerceAtLeast(1), bounds.left)
            return Result(ordered.flatMap { lines.getValue(it) }, SystemClock.elapsedRealtime() - started)
        } finally {
            if (input !== scaled) input.recycle()
            if (scaled !== source) scaled.recycle()
        }
    }

    override fun close() = recognizer.close()
}
