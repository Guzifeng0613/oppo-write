package com.guzifeng.oppowrite.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import java.io.Closeable

/** Small, clear selections finish in the word model. Uncertain text is reread from the same crop. */
internal class LocalScreenOcr(private val context: Context) : Closeable {
    private val fast = lazy { runCatching { WordRecognizer(context) }.getOrNull() }
    private val general = lazy { EnglishOcr() }

    data class Result(val words: List<ScreenBlock>, val ms: Long, val fast: Boolean)

    @Synchronized
    fun prepare() {
        // Only run when a user has reached the rectangle picker. The warm-up image is synthetic.
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawText("Ink", 4f, 25f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f })
            fast.value?.recognize(bitmap, Rect(0, 0, 64, 32))
        } finally {
            bitmap.recycle()
        }
    }

    @Synchronized
    fun recognize(source: Bitmap, area: ScanArea): Result {
        val started = SystemClock.elapsedRealtime()
        val bounds = Rect(area.left, area.top, area.right, area.bottom)
        val quick = runCatching { fast.value?.recognize(source, bounds) }.getOrNull().orEmpty()
        // Numbers beside text may have lost a word space. Preserve technical identifiers
        // by asking the general model to inspect such mixed tokens instead of guessing.
        if (quick.isNotEmpty() && quick.all { guess ->
                val text = guess.word.text
                guess.reliable && !(text.any(Char::isDigit) && text.any(Char::isLetter))
            }) {
            return Result(ScanSelection.resolveInitials(quick.map { it.word }), SystemClock.elapsedRealtime() - started, true)
        }
        val checked = general.value.recognize(source, bounds)
        return Result(checked.words, SystemClock.elapsedRealtime() - started, false)
    }

    @Synchronized
    override fun close() {
        if (fast.isInitialized()) fast.value?.close()
        if (general.isInitialized()) general.value.close()
    }
}
