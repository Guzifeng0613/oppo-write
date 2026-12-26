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
    private var prepared = false

    data class Result(val words: List<ScreenBlock>, val ms: Long, val fast: Boolean)

    @Synchronized
    fun prepare() {
        if (prepared) return
        val engine = fast.value ?: return
        // Exercise both line grouping and the second sampling grid once, while the user
        // is drawing the first rectangle. This bitmap contains only synthetic text.
        val bitmap = Bitmap.createBitmap(420, 72, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }
            canvas.drawText("Printed words on a page", 6f, 27f, paint)
            canvas.drawText("Choose an area to read", 6f, 61f, paint)
            engine.recognize(bitmap, Rect(0, 0, bitmap.width, bitmap.height))
            prepared = true
        } finally {
            bitmap.recycle()
        }
    }

    @Synchronized
    fun recognize(source: Bitmap, area: ScanArea): Result {
        val started = SystemClock.elapsedRealtime()
        val bounds = Rect(area.left, area.top, area.right, area.bottom)
        val quick = runCatching { fast.value?.recognize(source, bounds) }.getOrNull().orEmpty()
        // Numbers beside text may have lost a space. Keep a technical name with multiple
        // capitals and digits only if two sampling grids agree with high confidence.
        if (quick.isNotEmpty() && quick.all { guess ->
                val text = guess.word.text
                val mixed = text.any(Char::isDigit) && text.any(Char::isLetter)
                val identifier = guess.confirmed && guess.confidence >= .9f && text.count(Char::isUpperCase) >= 2
                guess.reliable && (!mixed || identifier)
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
