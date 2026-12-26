package com.guzifeng.oppowrite.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.roundToInt

/** Matches the shape, vocabulary, CTC blank and normalization in tools/ocr/train_ocr.py. */
internal class WordRecognizer(context: Context) : Closeable {
    companion object {
        private const val HEIGHT = 20
        private const val WIDTH = 257
        private const val STEPS = (WIDTH + 1) / 2
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,:;!?()-'\"/+=%&[]"
        private const val LABELS = LETTERS.length + 1

        private fun buffer(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    }

    private val interpreter: Interpreter
    private val input = buffer(HEIGHT * WIDTH * 4).asFloatBuffer()
    private val output = buffer(LABELS * STEPS * 4).asFloatBuffer()
    private val values = FloatArray(WIDTH * HEIGHT)
    private val logits = FloatArray(LABELS * STEPS)
    private val topRows = IntArray(HEIGHT)
    private val bottomRows = IntArray(HEIGHT)
    private val fractions = FloatArray(HEIGHT)

    init {
        val bytes = context.assets.open("ocr/inkindex_latin.tflite").use { it.readBytes() }
        val model = buffer(bytes.size).apply { put(bytes); rewind() }
        interpreter = Interpreter(model, Interpreter.Options().setNumThreads(1).setUseXNNPACK(true))
        check(interpreter.getOutputTensor(0).numElements() == logits.size)
    }

    data class Guess(val word: ScreenBlock, val confidence: Float, val mean: Float, val confirmed: Boolean = false) {
        val reliable get() = (word.text.any(Char::isLetterOrDigit) || word.text == "&") && word.text.length <= 23 &&
            (confirmed || confidence >= .85f && mean >= .955f)
    }

    private fun normalize(page: PrintedWords, box: ScanArea, offset: Int, stretch: Float): Boolean {
        val width = (box.width * HEIGHT.toFloat() * stretch / box.height).roundToInt()
        if (width !in 3..WIDTH - 12) return false
        values.fill(0f)
        val pixels = page.ink
        // The vertical sampling grid is identical in every column. Compute the offsets
        // once per glyph group, including during cold runs before the runtime optimizes it.
        for (y in 0 until HEIGHT) {
            val v = ((y + .5f) * box.height / HEIGHT - .5f).coerceIn(0f, box.height - 1f)
            val y0 = box.top + v.toInt()
            topRows[y] = y0 * page.width
            bottomRows[y] = minOf(y0 + 1, box.bottom - 1) * page.width
            fractions[y] = v - v.toInt()
        }
        for (x in 0 until width) {
            val u = ((x + .5f) * box.width / width - .5f).coerceIn(0f, box.width - 1f)
            val x0 = box.left + u.toInt()
            val x1 = minOf(x0 + 1, box.right - 1)
            val fx = u - u.toInt()
            for (y in 0 until HEIGHT) {
                val top = topRows[y]
                val bottom = bottomRows[y]
                val fy = fractions[y]
                val a = pixels[top+x0] * (1 - fx) + pixels[top+x1] * fx
                val b = pixels[bottom+x0] * (1 - fx) + pixels[bottom+x1] * fx
                values[(x + offset) * HEIGHT + y] = (a * (1 - fy) + b * fy) / 255f
            }
        }
        return true
    }

    private fun infer(): Triple<String, Float, Float> {
        input.rewind()
        input.put(values)
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        output.get(logits)
        val text = StringBuilder()
        var previous = 0
        var minimum = 1f
        var score = 0f
        for (step in 0 until STEPS) {
            val start = step * LABELS
            var best = 0
            for (k in 1 until LABELS) if (logits[start+k] > logits[start+best]) best = k
            if (best != 0 && best != previous) {
                var sum = 0f
                for (k in 0 until LABELS) sum += exp(logits[start+k] - logits[start+best])
                val p = 1f / sum
                minimum = minOf(minimum, p)
                score += p
                text.append(LETTERS[best - 1])
            }
            previous = best
        }
        return Triple(text.toString(), minimum, score / text.length.coerceAtLeast(1))
    }

    /** Keep a blank guess for uncertain shapes so the general recognizer can refine the selection. */
    fun recognize(source: Bitmap, bounds: Rect): List<Guess> {
        val page = PrintedWords.detect(source) ?: return emptyList()
        val sx = bounds.width().toFloat() / source.width
        val sy = bounds.height().toFloat() / source.height
        fun x(n: Int) = bounds.left + (n * sx).roundToInt()
        fun y(n: Int) = bounds.top + (n * sy).roundToInt()
        val guesses = page.words.map { box ->
            fun predict(offset: Int, stretch: Float): Guess {
                val (value, min, mean) = if (normalize(page, box, offset, stretch)) infer() else Triple("", 0f, 0f)
                return Guess(ScreenBlock(page.initialCase(value, box),
                    x(box.left), y(box.top), x(box.right), y(box.bottom)), min, mean)
            }
            // Stride two means a one-pixel shift samples a different set of activations.
            // Require agreement across alignments before accepting a borderline reading.
            val guess = predict(6, 1f)
            // CTC can confidently skip a narrow character. Cross-check long words with a
            // second sampling grid before accepting the first reading.
            val mixed = guess.word.text.any(Char::isDigit) && guess.word.text.any(Char::isLetter)
            if (guess.reliable && guess.word.text.length < 6 && !mixed) return@map guess
            val shifted = predict(5, 1f)
            fun agree(a: Guess, b: Guess) = a.word.text == b.word.text && a.word.text.isNotEmpty() &&
                minOf(a.confidence, b.confidence) >= .45f && (a.mean + b.mean) >= 1.82f
            if (agree(guess, shifted)) return@map guess.copy(confirmed = true)
            val narrow = predict(6, .94f)
            when {
                agree(guess, narrow) -> guess.copy(confirmed = true)
                agree(shifted, narrow) -> shifted.copy(confirmed = true)
                else -> {
                    // Short words without ascenders can resemble upper-case initials. Prefer the
                    // majority spelling only if at least three different samples support it.
                    val wide = predict(5, 1.06f)
                    val votes = listOf(guess, shifted, narrow, wide)
                        .filter { it.word.text.isNotEmpty() && it.confidence >= .36f }
                        .groupBy { it.word.text.lowercase() }.values.maxByOrNull { it.size }
                    if (votes == null || votes.size < 3 || votes.map { it.mean }.average() < .76) guess
                    else votes.groupBy { it.word.text }.values
                        .maxBy { it.size + it.maxOf { match -> match.mean } }
                        .maxBy { it.mean }.copy(confirmed = true)
                }
            }
        }
        // In tabular figures an open '1' often has enough blank space to look isolated.
        // Rejoin adjacent digit groups only across gaps narrower than a printed space.
        val joined = mutableListOf<Guess>()
        for (guess in guesses) {
            val last = joined.lastOrNull()
            val a = last?.word
            val b = guess.word
            val gap = if (a == null) -1 else b.left - a.right
            val digitSpace = if (a?.text?.endsWith('1') == true || b.text.startsWith('1')) .43f else .38f
            if (a != null && a.text.isNotEmpty() && b.text.isNotEmpty() &&
                a.text.all(Char::isDigit) && b.text.all(Char::isDigit) &&
                gap >= 0 && gap < digitSpace * maxOf(a.height, b.height) && a.bottom > b.top && b.bottom > a.top) {
                joined[joined.lastIndex] = Guess(ScreenBlock(a.text + b.text, a.left, minOf(a.top, b.top),
                    b.right, maxOf(a.bottom, b.bottom)), minOf(last.confidence, guess.confidence),
                    minOf(last.mean, guess.mean), confirmed = last.reliable && guess.reliable)
            } else joined.add(guess)
        }
        return joined
    }

    override fun close() = interpreter.close()
}
