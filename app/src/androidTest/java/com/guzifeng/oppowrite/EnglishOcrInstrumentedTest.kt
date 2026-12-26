package com.guzifeng.oppowrite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.guzifeng.oppowrite.scan.EnglishOcr
import com.guzifeng.oppowrite.scan.LocalScreenOcr
import com.guzifeng.oppowrite.scan.ScanArea
import com.guzifeng.oppowrite.scan.WordRecognizer
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import java.io.File
import kotlin.math.roundToInt
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the packaged recognizer on pixels without a PDF text layer or any server credentials. */
@RunWith(AndroidJUnit4::class)
class EnglishOcrInstrumentedTest {
    private val samples = listOf(
        "Attention improves neural machine translation",
        "We evaluate the accuracy of the proposed method",
        "The experimental results show a significant gain",
        "Language models can summarize scientific papers",
        "The optimal solution depends on the training data",
        "Image processing and optical character recognition"
    )
    private fun words(line: String) = Regex("[a-z]+").findAll(line.lowercase()).map { it.value }.toList()

    private fun summary(sorted: List<Long>): String {
        val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) * .5
        val p90 = sorted[(sorted.size * 9 - 1) / 10]
        return "median=$median p90=$p90 slowest=${sorted.last()} under50ms=${sorted.count { it < 50 }}"
    }

    private fun image(lines: Int, serif: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(980, 32 + 44 * lines, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 30, 30)
            typeface = if (serif) Typeface.SERIF else Typeface.SANS_SERIF
            textSize = 30f
        }
        repeat(lines) { canvas.drawText(samples[it % samples.size], 24f, 46f + it * 44, ink) }
        return bitmap
    }

    private fun editDistance(expected: List<String>, actual: List<String>): Int {
        var row = IntArray(actual.size + 1) { it }
        for (i in expected.indices) {
            val next = IntArray(actual.size + 1)
            next[0] = i + 1
            for (j in actual.indices) {
                next[j + 1] = minOf(row[j] + if (expected[i] == actual[j]) 0 else 1,
                    1 + row[j + 1], 1 + next[j])
            }
            row = next
        }
        return row.last()
    }

    @Test fun benchmarkWordRecognizer() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        WordRecognizer(app).use { recognizer ->
            for (lines in listOf(1, 2)) {
                val expected = samples.take(lines).flatMap(::words)
                val times = mutableListOf<Double>()
                var errors = 0
                var accepted = 0
                var totalWords = 0
                repeat(12) { iteration ->
                    val bitmap = image(lines, iteration % 2 == 0)
                    val started = System.nanoTime()
                    val recognized = recognizer.recognize(bitmap, Rect(0, 0, bitmap.width, bitmap.height))
                    val elapsed = (System.nanoTime() - started) / 1_000_000.0
                    if (iteration >= 2) times.add(elapsed)
                    if (iteration <= 1) Log.i("InkWordBench", "serif=${iteration == 0} ms=$elapsed " +
                        recognized.joinToString { "${it.word.text} (${it.confidence},${it.mean})" })
                    bitmap.recycle()
                    errors += editDistance(expected, recognized.flatMap { words(it.word.text) })
                    accepted += recognized.count { it.reliable }
                    totalWords += recognized.size
                }
                times.sort()
                Log.i("InkWordBench", "lines=$lines errors=$errors/${12*expected.size} accepted=$accepted/$totalWords medianMs=${(times[4]+times[5])*.5} p90Ms=${times[8]}")
                assertTrue("No printed English detected", totalWords > 0)
                assertTrue("Word recognition regressed", errors <= 12 * expected.size / 20)
            }
        }
    }

    @Test fun variedSingleAndDoubleLineCrops() {
        val lines = listOf(
            "The same method applies to other tasks",
            "A simple test of spatial memory",
            "Results are reported in Table 4.",
            "These values vary across the field",
            "Unlike prior work, our model is fast.",
            "The rate fell by 15 percent",
            "Graph networks on large data sets",
            "Local models reduce network delays.",
            "We chose a sample of 208 items",
            "Energy is conserved in each step.",
            "An average over three trials",
            "Do the groups differ in size?"
        )
        fun tokens(text: String) = Regex("[a-z0-9]+").findAll(text.lowercase()).map { it.value }.toList()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val inspect = if (InstrumentationRegistry.getArguments().getString("inspectWords") == "true") WordRecognizer(app) else null
        LocalScreenOcr(app).use { model ->
            model.prepare()
            var errors = 0
            var count = 0
            var quick = 0
            val times = mutableListOf<Long>()
            val fontSizes = listOf(18, 24, 32, 42)
            for (size in fontSizes) {
                for (i in lines.indices) {
                    val dark = (i + fontSizes.indexOf(size)) % 2 == 1
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        textSize = size.toFloat()
                        typeface = when ((i + fontSizes.indexOf(size)) % 3) {
                            0 -> Typeface.SANS_SERIF
                            1 -> Typeface.SERIF
                            else -> Typeface.DEFAULT_BOLD
                        }
                        color = if (dark) Color.WHITE else Color.DKGRAY
                    }
                    val rows = if (i % 2 == 0) listOf(lines[i]) else lines.subList(i-1, i+1)
                    val bitmap = Bitmap.createBitmap(rows.maxOf { paint.measureText(it) }.toInt() + 30,
                        rows.size * size * 3 / 2 + 20, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(if (dark) Color.rgb(21, 26, 38) else Color.WHITE)
                    rows.forEachIndexed { n, row -> canvas.drawText(row, 15f, 10f + size * (1 + n * 1.5f), paint) }
                    val bounds = ScanArea(50, 80, bitmap.width + 50, bitmap.height + 80)
                    val result = try {
                        val r = model.recognize(bitmap, bounds)
                        if (inspect != null && (!r.fast || r.words.flatMap { tokens(it.text) } != rows.flatMap(::tokens))) {
                            val guesses = inspect.recognize(bitmap, Rect(0, 0, bitmap.width, bitmap.height))
                            Log.i("InkCropDebug", "size=$size sample=$i " + guesses.joinToString { g ->
                                val w = g.word
                                val detail = if (g.reliable) "" else " !${g.confidence}/${g.mean}"
                                "${w.text}@${w.left}-${w.right}$detail"
                            })
                        }
                        r
                    } finally { bitmap.recycle() }
                    val expected = rows.flatMap(::tokens)
                    val actual = result.words.flatMap { tokens(it.text) }
                    assertTrue(result.words.all { bounds.covers(it) })
                    val distance = editDistance(expected, actual)
                    if (distance > 0 || !result.fast) {
                        Log.i("InkCropBench", "size=$size sample=$i fast=${result.fast} ms=${result.ms} errors=$distance words=$actual")
                    }
                    errors += distance
                    count += expected.size
                    times += result.ms
                    if (result.fast) quick++
                }
            }
            times.sort()
            Log.i("InkCropBench", "words=$count errors=$errors fast=$quick/${times.size} ${summary(times)} times=$times")
            assertTrue("Printed word error rate exceeds 5%", errors <= count / 20)
            assertTrue("Fast path unavailable", quick >= times.size / 2)
        }
        inspect?.close()
    }

    @Test fun academicPassagesInCompressedImagePdfs() {
        // Separate from the training script, the demo PDF and the short latency fixtures. The
        // same sentences are rasterized at three sizes, including low-contrast JPEG pages.
        val examples = listOf(
            "We independently verified each confidence interval.",
            "Coastal erosion accelerated after the storm.",
            "A sparse matrix contains mostly zero entries.",
            "Each candidate receives a normalized score.",
            "The baseline comprises 64 distinct categories.",
            "Quantum fluctuations alter the observed spectrum.",
            "Figure 3 summarizes the validation procedure.",
            "The sample included 724 handwritten responses.",
            "We estimated a precision of 92.8 percent.",
            "Spatial resolution depends on wavelength.",
            "Measurements were averaged over five minutes.",
            "The parameters remained fixed across experiments.",
            "Linear interpolation introduces numerical error.",
            "A reviewer reproduced the original calculation.",
            "Translation quality improved for rare terminology.",
            "The loss decreases with increasing batch size.",
            "This comparison excludes incomplete records.",
            "Time series analysis reveals seasonal effects.",
            "We calibrated the instrument before each trial.",
            "An additional 12 observations were excluded.",
            "The minimum threshold was chosen empirically.",
            "We tested both ResNet50 and EfficientNet models.",
            "Shorter sentences reduce the decoding latency.",
            "The estimated standard deviation was 0.037."
        )
        fun tokens(text: String) = Regex("[a-z0-9]+").findAll(text.lowercase()).map { it.value }.toList()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val inspect = if (InstrumentationRegistry.getArguments().getString("inspectWords") == "true")
            WordRecognizer(app) else null
        val times = mutableListOf<Long>()
        var errors = 0
        var total = 0
        var exact = 0
        var fast = 0
        LocalScreenOcr(app).use { model ->
            model.prepare()
            for ((variant, size) in listOf(17, 23, 35).withIndex()) {
                for ((n, phrase) in examples.withIndex()) {
                    val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                        textSize = size.toFloat()
                        typeface = if ((n + variant) % 2 == 0) Typeface.SERIF else Typeface.SANS_SERIF
                        color = if (variant == 0) Color.rgb(64, 62, 60) else Color.rgb(32, 31, 35)
                    }
                    val raw = Bitmap.createBitmap(28 + ink.measureText(phrase).roundToInt(), size * 2, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(raw)
                    canvas.drawColor(Color.rgb(246, 243, 233))
                    canvas.drawText(phrase, 12.75f, size * 1.28f, ink)
                    val data = java.io.ByteArrayOutputStream().also {
                        raw.compress(Bitmap.CompressFormat.JPEG, 78 + variant * 5, it)
                    }.toByteArray()
                    raw.recycle()
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)
                    val area = ScanArea(100, 200, 100 + bitmap.width, 200 + bitmap.height)
                    val result = try {
                        val r = model.recognize(bitmap, area)
                        if (inspect != null) {
                            val guesses = inspect.recognize(bitmap, Rect(0, 0, bitmap.width, bitmap.height))
                            Log.i("InkJpegDebug", "size=$size n=$n " + guesses.joinToString(" ") { g ->
                                val w = g.word
                                "${w.text}@${w.left}-${w.right}/${w.height}:${(g.confidence*100).toInt()},${(g.mean*100).toInt()}"
                            })
                        }
                        r
                    } finally { bitmap.recycle() }
                    val observed = result.words.joinToString(" ") { it.text }
                    val expected = tokens(phrase)
                    val wrong = editDistance(expected, tokens(observed))
                    if (observed != phrase || !result.fast) Log.i("InkJpegBench",
                        "size=$size n=$n errors=$wrong fast=${result.fast} ms=${result.ms} text=$observed")
                    if (observed == phrase) exact++
                    if (result.fast) fast++
                    assertTrue(result.words.all { area.covers(it) })
                    total += expected.size
                    errors += wrong
                    times.add(result.ms)
                }
            }
        }
        inspect?.close()
        times.sort()
        Log.i("InkJpegBench", "words=$total errors=$errors fast=$fast/${times.size} exact=$exact ${summary(times)}")
        assertTrue("JPEG word error rate exceeds 5% ($errors/$total)", errors * 20 <= total)
        assertTrue("Fewer than 90% of compressed sentences match exactly ($exact/${times.size})",
            exact * 10 >= times.size * 9)
        assertTrue("Fast path covered fewer than 80% of JPEG crops ($fast/${times.size})",
            fast * 5 >= times.size * 4)
    }

    @Test fun renderedPaperCropsAgainstKnownPageText() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        PdfEngine.init(app)
        val file = File(app.cacheDir, "ocr-rendered-paper.pdf")
        DemoPdfGenerator.generate(app, file)
        val doc = PdfEngine.open(file)
        try {
            val model = PdfEngine.pageText(doc, 0)
            // Ground truth only. The recognizer never sees the page model or the PDF.
            val lines = model.chars.groupBy { ((it.top + it.bottom) / 2).roundToInt() }
                .values.filter { it.size > 54 && it.first().top > 170 && it.first().bottom < 770 }
            val timings = mutableListOf<Long>()
            var quick = 0
            var count = 0
            var errors = 0
            val inspect = if (InstrumentationRegistry.getArguments().getString("inspectWords") == "true") WordRecognizer(app) else null
            LocalScreenOcr(app).use { ocr ->
                ocr.prepare()
                for (width in listOf(1190, 1600)) {
                    val image = PdfEngine.renderPage(doc, 0, width, 1f)
                    val scale = image.width / model.pageWidthPt
                    for (line in lines) {
                        val l = ((line.minOf { it.left } - 6) * scale).roundToInt()
                        val r = ((line.maxOf { it.right } + 6) * scale).roundToInt().coerceAtMost(width)
                        val t = ((line.minOf { it.top } - 3.5f) * scale).roundToInt()
                        val b = ((line.maxOf { it.bottom } + 4.5f) * scale).roundToInt()
                        val crop = Bitmap.createBitmap(image, l, t, r - l, b - t)
                        val result = try {
                            val result = ocr.recognize(crop, ScanArea(l, t, r, b))
                            if (inspect != null && !result.fast) {
                                val guesses = inspect.recognize(crop, Rect(l, t, r, b))
                                val issue = guesses.filter { !it.reliable || it.word.text.any(Char::isDigit) }
                                Log.i("InkPaperDebug", "width=$width row=$t n=${guesses.size} issue=" +
                                    issue.joinToString { "${it.word.text}@${it.word.width}x${it.word.height} ${it.confidence}/${it.mean}" })
                            }
                            result
                        } finally { crop.recycle() }
                        val expected = words(line.joinToString("") { it.ch.toString() })
                        val actual = result.words.flatMap { words(it.text) }
                        val diff = editDistance(expected, actual)
                        if (diff > 0) Log.i("InkPaperBench", "w=$width fast=${result.fast} errors=$diff expected=$expected actual=$actual")
                        count += expected.size
                        errors += diff
                        timings.add(result.ms)
                        if (result.fast) quick++
                    }
                    image.recycle()
                }
            }
            inspect?.close()
            timings.sort()
            assertTrue(count > 200)
            Log.i("InkPaperBench", "words=$count errors=$errors fast=$quick/${timings.size} ${summary(timings)} times=$timings")
            assertTrue("Error rate on rendered paper exceeds 5%", errors <= count / 20)
        } finally {
            PdfEngine.closeDoc(doc)
            file.delete()
        }
    }

    @Test fun recognizeEnglishPixelsAndReportWarmLatency() {
        EnglishOcr().use { model ->
            val warm = image(2, false)
            val cold = model.recognize(warm)
            warm.recycle()
            assertTrue(cold.words.isNotEmpty())
            Log.i("InkOcrBench", "coldMs=${cold.ms} device=${Build.MODEL} abi=${Build.SUPPORTED_ABIS.first()}")
            for (n in listOf(2, 18)) {
                val expected = List(n) { samples[it % samples.size] }.flatMap(::words)
                val latency = mutableListOf<Long>()
                var errors = 0
                repeat(10) { i ->
                    val bitmap = image(n, i % 2 == 0)
                    val box = Rect(100, 200, 100 + bitmap.width, 200 + bitmap.height)
                    val result = try { model.recognize(bitmap, box) } finally { bitmap.recycle() }
                    val actual = result.words.flatMap { words(it.text) }
                    errors += editDistance(expected, actual)
                    assertTrue(result.words.all { it.left >= box.left && it.top >= box.top &&
                        it.right <= box.right && it.bottom <= box.bottom })
                    assertTrue(result.words.first().left in 118..140)
                    latency.add(result.ms)
                }
                latency.sort()
                val count = expected.size * latency.size
                val accuracy = 100.0 * (count - errors) / count
                Log.i("InkOcrBench", "lines=$n words=$count errors=$errors accuracy=$accuracy medianMs=${(latency[4] + latency[5]) / 2.0} p90Ms=${latency[8]} all=$latency")
                assertTrue("printed English word accuracy $accuracy", accuracy >= 95.0)
            }
        }
    }
}
