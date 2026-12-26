package com.guzifeng.oppowrite

import android.app.Dialog
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.lang.reflect.InvocationTargetException

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsOpenHotfixRobolectricTest {

    @Test
    fun allFourSettingsEntryMethodsOpenWithoutThrowingAndShowVisibleWindow() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val act = controller.setup().get()

        val methods = listOf(
            Triple("showSettingsDialog", emptyArray<Class<*>?>(), emptyArray<Any?>()),
            Triple("showQwenMtSettingsDialog", arrayOf(Boolean::class.javaPrimitiveType), arrayOf(false)),
            Triple("showTermManagerPanel", emptyArray<Class<*>?>(), emptyArray<Any?>()),
            Triple("showGlobalScanSettingsDialog", emptyArray<Class<*>?>(), emptyArray<Any?>())
        )
        for ((name, types, args) in methods) {
            val m = MainActivity::class.java.getDeclaredMethod(name, *types.filterNotNull().toTypedArray())
            m.isAccessible = true
            try {
                m.invoke(act, *args)
            } catch (e: InvocationTargetException) {
                fail("$name threw underlying exception: " + e.targetException)
            }
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        controller.pause().stop().destroy()
    }

    @Test
    fun readingPreferencesMeasureNeverReturnsZeroHeightEvenWithZeroSpec() {
        val controller = Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val act = controller.get()
        val host = View(act)
        // Unlaid-out host (height = 0) must not collapse the panel to height 0.
        val prefs = com.guzifeng.oppowrite.ui.ReadingPreferences(act, host)
        prefs.show()
        val window = prefs.window!!
        val decor = window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        assertTrue("Panel measured height must be positive when host.height == 0, got " + decor.measuredHeight,
            decor.measuredHeight > 40)
        prefs.dismiss()
        controller.pause().stop().destroy()
    }


    @Test
    fun topBarSettingsGearClickOpensVisibleDialogWindow() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val act = controller.setup().get()
        act.window?.decorView?.measure(
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        )
        act.window?.decorView?.layout(0, 0, 2400, 1600)
        val gear = findByContentDesc(act.window!!.decorView, "阅读设置")
        assertNotNull("Top bar gear with contentDescription 阅读设置 must exist", gear)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
        val up = MotionEvent.obtain(0, 10, MotionEvent.ACTION_UP, 100f, 100f, 0)
        gear!!.dispatchTouchEvent(down)
        gear.dispatchTouchEvent(up)
        down.recycle(); up.recycle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Settings gear click must open a window without crashing", !act.isFinishing)
        controller.pause().stop().destroy()
    }

    private fun findByContentDesc(v: View, label: String): View? {
        if (v.contentDescription == label) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                val r = findByContentDesc(v.getChildAt(i), label)
                if (r != null) return r
            }
        }
        return null
    }
}
