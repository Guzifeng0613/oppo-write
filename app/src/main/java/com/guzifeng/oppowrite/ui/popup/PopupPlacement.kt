package com.guzifeng.oppowrite.ui.popup

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.px
import com.guzifeng.oppowrite.ui.surface

/** PopupWindow is attached to the app window. Display and split-window origins can differ. */
internal fun View.popupParent(): View =
    (context as? Activity)?.window?.decorView?.takeIf { it.isAttachedToWindow } ?: rootView

internal fun View.fromScreen(rect: Rect): Rect {
    val origin = IntArray(2).also(::getLocationOnScreen)
    return Rect(rect).apply { offset(-origin[0], -origin[1]) }
}

internal fun View.popupArea(): Rect {
    val bounds = Rect(0, 0, width, height)
    val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
        WindowInsetsCompat.Type.ime()
    ViewCompat.getRootWindowInsets(this)?.getInsets(types)?.let {
        bounds.set(it.left, it.top, width - it.right, height - it.bottom)
    }
    // Older split-screen builds may only report the keyboard through the visible frame.
    val frame = Rect().also(::getWindowVisibleDisplayFrame)
    if (!frame.isEmpty && !bounds.intersect(fromScreen(frame)) && bounds.isEmpty) {
        bounds.set(0, 0, width, height)
    }
    val gap = minOf(context.px(10), bounds.width() / 12, bounds.height() / 12).coerceAtLeast(0)
    bounds.inset(gap, gap)
    return bounds
}

internal fun Rect.fitX(x: Int, w: Int) = x.coerceIn(left, (right - w).coerceAtLeast(left))
internal fun Rect.fitY(y: Int, h: Int) = y.coerceIn(top, (bottom - h).coerceAtLeast(top))

/** Separate the visible chip from its full finger and stylus hit target. */
internal class InkSwatch(context: Context, label: String, value: Int, diameter: Int) : FrameLayout(context) {
    private val rim = FrameLayout(context)

    init {
        contentDescription = label
        tooltipText = label
        val chip = View(context).apply { background = context.surface(value, diameter, Glass.line) }
        rim.addView(chip, LayoutParams(context.px(diameter), context.px(diameter), Gravity.CENTER))
        addView(rim, LayoutParams(context.px(diameter + 8), context.px(diameter + 8), Gravity.CENTER))
        isFocusable = true
    }

    fun mark(active: Boolean) {
        isSelected = active
        rim.background = if (active) context.surface(Color.WHITE, 24, Glass.ink) else null
    }
}
