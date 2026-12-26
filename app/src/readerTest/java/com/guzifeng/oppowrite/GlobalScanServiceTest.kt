package com.guzifeng.oppowrite

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import com.guzifeng.oppowrite.scan.GlobalScanOverlayService
import com.guzifeng.oppowrite.scan.AreaCapture
import com.guzifeng.oppowrite.scan.AreaScanOverlay
import com.guzifeng.oppowrite.scan.ScanArea
import com.guzifeng.oppowrite.scan.ScanTarget
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import com.guzifeng.oppowrite.scan.ScreenScanAccessibilityService
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtConfig
import com.guzifeng.oppowrite.translate.qwenmt.TranslationEngineMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], qualifiers = "zh-rCN-w1280dp-h900dp-land-mdpi")
class GlobalScanServiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val readerComponent get() = ComponentName(app, ScreenScanAccessibilityService::class.java)
    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun node() = AccessibilityNodeInfo().apply {
        packageName = "example.reader"
        text = "Visible paragraph"
        setBoundsInScreen(Rect(80, 100, 500, 150))
        isVisibleToUser = true
    }

    @Test fun cropUsesScreenOffsetsWithoutReturningTheRestOfTheWindow() {
        val bitmap = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        bitmap.setPixel(40, 60, Color.BLUE)
        val frame = ScanArea(100, 330, 300, 580)
        val area = ScanArea(120, 360, 210, 430)
        val crop = AreaCapture.crop(bitmap, frame, area)
        assertEquals(180, crop.width)
        assertEquals(140, crop.height)
        assertEquals(Color.BLUE, crop.getPixel(0, 0))
        assertTrue(runCatching { AreaCapture.crop(bitmap, frame, area.copy(left = 0)) }.isFailure)
        crop.recycle()
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
    }

    @Test fun cancelAndSecondStrokeCannotTriggerAnUnrequestedCapture() {
        val frame = ScanArea(25, 40, 925, 830)
        val captures = mutableListOf<ScanArea>()
        val selected = mutableListOf<String>()
        val overlay = AreaScanOverlay(app, ScanTarget("reader", 1, frame, frame),
            { captures.add(it) }, { selected.add(it) }, {})
        val surface = overlay.getChildAt(0)
        fun touch(action: Int, x: Float, y: Float) {
            val ev = MotionEvent.obtain(0, 0, action, x, y, 0)
            surface.dispatchTouchEvent(ev)
            ev.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 30f, 50f)
        touch(MotionEvent.ACTION_MOVE, 200f, 140f)
        touch(MotionEvent.ACTION_CANCEL, 210f, 150f)
        assertTrue(captures.isEmpty())
        repeat(2) {
            touch(MotionEvent.ACTION_DOWN, 500f, 360f)
            touch(MotionEvent.ACTION_UP, 65f, 110f)
        }
        assertEquals(listOf(ScanArea(65, 110, 500, 360)), captures)
        overlay.showWords(listOf(ScreenBlock("first", 81, 130, 150, 155),
            ScreenBlock("second", 165, 130, 240, 155)), "test")
        touch(MotionEvent.ACTION_DOWN, 88f, 140f)
        touch(MotionEvent.ACTION_CANCEL, 181f, 140f)
        assertTrue(selected.isEmpty())
        touch(MotionEvent.ACTION_DOWN, 227f, 149f)
        touch(MotionEvent.ACTION_UP, 130f, 144f)
        assertEquals(listOf("first second"), selected)
    }

    @Test fun serviceIsProtectedAndSkipsPrivateOrInvisibleText() {
        val pm = app.packageManager
        val info = pm.getServiceInfo(readerComponent, 0)
        assertTrue(info.exported)
        assertEquals(Manifest.permission.BIND_ACCESSIBILITY_SERVICE, info.permission)
        assertFalse(pm.getServiceInfo(ComponentName(app, GlobalScanOverlayService::class.java), 0).exported)
        val reader = Robolectric.buildService(ScreenScanAccessibilityService::class.java).create()
        try {
            fun scan(root: AccessibilityNodeInfo): List<String> {
                shadowOf(reader.get()).setRootInActiveWindow(root)
                return reader.get().collectScreenBlocks().map { it.text }
            }
            assertEquals(listOf("Visible paragraph"), scan(node()))
            assertTrue(scan(node().apply { isPassword = true }).isEmpty())
            assertTrue(scan(node().apply { isVisibleToUser = false }).isEmpty())
            assertTrue(scan(node().apply { packageName = app.packageName }).isEmpty())
        } finally {
            reader.destroy()
        }
    }

    @Test fun tapTranslatesOnceLongPressPicksAndCancelDoesNeither() {
        val reader = Robolectric.buildService(ScreenScanAccessibilityService::class.java).create()
        val overlay = Robolectric.buildService(GlobalScanOverlayService::class.java).create()
        val service = overlay.get()
        fun view(name: String): View? = ReflectionHelpers.getField(service, name)
        fun waitFor(message: String, ready: () -> Boolean) {
            repeat(100) {
                idle()
                if (ready()) return
                Thread.sleep(10)
            }
            fail(message)
        }
        try {
            ShadowSettings.setCanDrawOverlays(true)
            val info = AccessibilityServiceInfo()
            ReflectionHelpers.setField(info, "mComponentName", readerComponent)
            shadowOf(service.getSystemService(AccessibilityManager::class.java)!!)
                .setEnabledAccessibilityServiceList(listOf(info))
            ReflectionHelpers.callInstanceMethod<Void>(reader.get(), "onServiceConnected")
            shadowOf(reader.get()).setRootInActiveWindow(node())
            // Missing credentials exercise the real online dispatch without sending any requests.
            QwenMtConfig.setEngineMode(app, TranslationEngineMode.QWEN_MT)
            service.onStartCommand(Intent(GlobalScanOverlayService.ACTION_START), 0, 1)
            idle()
            assertTrue(GlobalScanOverlayService.running.value)
            val ball = checkNotNull(view("ballView"))
            val timeout = ViewConfiguration.getLongPressTimeout() + 100L
            fun touch(action: Int) {
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, action, 10f, 10f, 0)
                ball.dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_CANCEL)
            idle(timeout)
            assertNull(view("cardView"))
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            idle(timeout)
            waitFor("missing key action") { view("keyBtn")?.visibility == View.VISIBLE }
            assertEquals("Visible paragraph", (view("originTv") as TextView).text.toString())
            assertNull(view("panelView"))
            assertTrue(view("keyBtn")!!.performClick())
            assertTrue(shadowOf(app).nextStartedActivity.getBooleanExtra(
                GlobalScanOverlayService.EXTRA_OPEN_TRANSLATION_SETTINGS, false))
            touch(MotionEvent.ACTION_DOWN)
            idle(timeout)
            touch(MotionEvent.ACTION_UP)
            waitFor("long press should offer a block picker") { view("panelView") != null }
            assertEquals("", (view("originTv") as TextView).text.toString())
        } finally {
            overlay.destroy()
            reader.destroy()
        }
        assertFalse(GlobalScanOverlayService.running.value)
        assertNull(view("ballView"))
        assertNull(view("panelView"))
        assertNull(ScreenScanAccessibilityService.instance)
    }
}
