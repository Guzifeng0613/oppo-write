package com.guzifeng.oppowrite

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.allViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guzifeng.oppowrite.scan.AreaScanOverlay
import com.guzifeng.oppowrite.scan.GlobalScanOverlayService
import com.guzifeng.oppowrite.scan.ReaderScanSource
import com.guzifeng.oppowrite.scan.ScreenScanAccessibilityService
import com.guzifeng.oppowrite.translate.qwenmt.QwenKey
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import com.guzifeng.oppowrite.ui.PdfPageView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Explicit opt-in on a test device. Never enables permissions or contacts a translation service. */
@RunWith(AndroidJUnit4::class)
class AreaScanInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private fun views() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
    private fun label(value: String) = views().filterIsInstance<TextView>()
        .firstOrNull { it.isShown && it.text.toString() == value }

    private fun <T> ui(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun <T : Any> waitFor(label: String, ms: Long = 8000, find: () -> T?): T {
        val until = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < until) {
            ui(find)?.let { return it }
            SystemClock.sleep(25)
        }
        val status = ui { views().filterIsInstance<TextView>().filter { it.isShown }
            .map { it.text.toString().take(60) }.toList().takeLast(14) }
        error("Missing $label. Visible controls $status")
    }

    private fun imageOnlyPdf(): File {
        val target = File(app.filesDir, "exports/Scan selection test.pdf").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 38f; color = Color.DKGRAY }
        canvas.drawText("Outside the rectangle", 100f, 145f, pen)
        canvas.drawText("Attention improves neural machine translation", 100f, 260f, pen)
        canvas.drawText("We evaluate the proposed method", 100f, 320f, pen)
        canvas.drawText("This text must also stay outside", 100f, 445f, pen)
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
            page.canvas.drawBitmap(bitmap, null, Rect(0, 0, 600, 800), null)
            pdf.finishPage(page)
            target.outputStream().use(pdf::writeTo)
        } finally {
            pdf.close()
        }
        bitmap.recycle()
        return target
    }

    private fun View.bounds(): Rect {
        val position = IntArray(2).also(::getLocationOnScreen)
        return Rect(position[0], position[1], position[0] + width, position[1] + height)
    }

    private fun drag(x1: Int, y1: Int, x2: Int = x1, y2: Int = y1) {
        val start = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        for (i in 0..6) {
            val action = when (i) { 0 -> MotionEvent.ACTION_DOWN; 6 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                x = x1 + (x2 - x1) * i / 6f
                y = y1 + (y2 - y1) * i / 6f
                pressure = if (i == 6) 0f else .8f
                size = .02f
            })
            val ev = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            try { instrumentation.sendPointerSync(ev) } finally { ev.recycle() }
            SystemClock.sleep(16)
        }
    }

    private fun screenshot(name: String) {
        if (args.getString("scanScreenshots") != "true") return
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val image = checkNotNull(automation.takeScreenshot())
        File(app.cacheDir, "scan-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun stylusSelectsOnlyTheDraggedRectangle() {
        assumeTrue(args.getString("scanOverlay") == "true")
        check(Settings.canDrawOverlays(app))
        check(!QwenKey.exists(app)) { "Use a test device without configured API credentials" }
        val oldMode = QwenMtConfig.getEngineMode(app)
        val prefs = app.getSharedPreferences("scan_window", android.content.Context.MODE_PRIVATE)
        val saved = prefs.all.filterKeys { it.startsWith("card.") }.mapValues { it.value as Float }
        prefs.edit().apply { saved.keys.forEach { remove(it) } }.apply()
        val pdf = imageOnlyPdf()
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", pdf)
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/pdf")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val activity = instrumentation.startActivitySync(intent)
        try {
            QwenMtConfig.setEngineMode(app, TranslationEngineMode.QWEN_MT)
            waitFor("accessibility service", 20000) { ScreenScanAccessibilityService.instance }
            val page = waitFor("rendered image-only PDF") {
                views().filterIsInstance<PdfPageView>().firstOrNull {
                    it.isShown && it.width > 0 && it.hasPageText() &&
                        it.allViews.filterIsInstance<ImageView>().any { image -> image.drawable != null }
                }
            }
            assertTrue(ui { ReaderScanSource.active?.invoke(null)?.second?.isEmpty() == true })
            GlobalScanOverlayService.startOverlay(activity)
            val ball = waitFor("floating translator") { label("译") }
            val pageRect = ui { page.bounds() }
            fun x(pt: Int) = pageRect.left + pageRect.width() * pt / 600
            fun y(pt: Int) = pageRect.top + pageRect.height() * pt / 800
            fun scan(reverse: Boolean) {
                ui { ball.performClick() }
                waitFor("area picker") { views().filterIsInstance<AreaScanOverlay>().firstOrNull { it.width > 0 } }
                SystemClock.sleep(350)
                if (reverse) drag(x(537), y(175), x(40), y(102))
                else drag(x(40), y(102), x(537), y(175))
                val timing = waitFor("word marks", 12000) {
                    val hint = views().filterIsInstance<AreaScanOverlay>().firstOrNull()?.allViews
                        ?.filterIsInstance<TextView>()?.firstOrNull { it.isShown }
                    if (hint != null && hint.text.contains("请") && !hint.text.contains("点词"))
                        error(hint.text.toString())
                    hint?.takeIf { it.text.startsWith("点词或连续滑取") }
                }
                Log.i("InkAreaBench", ui { timing.text.toString() })
                assertTrue(ui { timing.text.contains("截图") })
                SystemClock.sleep(130)
            }
            scan(false)
            screenshot("marks")
            drag(x(94), y(123))
            val original = waitFor("original text button") { label("原文") }
            ui { original.performClick() }
            waitFor("word translated") { label("Attention") }
            waitFor("unconfigured API action") { label("去填 API Key") }
            fun control(title: String) = waitFor(title) {
                views().firstOrNull { it.isShown && it.contentDescription == title }?.bounds()
            }
            val grip = control("拖动三点移动悬浮窗")
            drag(grip.centerX(), grip.centerY(), grip.centerX() - 60, grip.centerY() - 35)
            SystemClock.sleep(140)
            val moved = control("拖动三点移动悬浮窗")
            assertTrue(moved.left < grip.left && moved.top < grip.top)
            val handle = control("拖动调整悬浮窗大小")
            drag(handle.centerX(), handle.centerY(), handle.centerX() - 80, handle.centerY() - 30)
            SystemClock.sleep(140)
            assertTrue(control("拖动三点移动悬浮窗").width() < moved.width())
            screenshot("result")
            scan(true)
            drag(x(94), y(123), x(330), y(153))
            val text = waitFor("two lines") {
                views().filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.startsWith("Attention improves") }
                    ?.text?.toString()
            }
            assertEquals("Attention improves neural machine translation We evaluate the proposed method", text)
        } finally {
            GlobalScanOverlayService.stopOverlay(app)
            QwenMtConfig.setEngineMode(app, oldMode)
            prefs.edit().apply {
                prefs.all.keys.filter { it.startsWith("card.") }.forEach { remove(it) }
                saved.forEach { (key, value) -> putFloat(key, value) }
            }.apply()
            ui { activity.finish() }
            pdf.delete()
        }
    }

}
