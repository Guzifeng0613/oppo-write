package com.guzifeng.oppowrite.scan

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.libraryGlyph
import com.guzifeng.oppowrite.ui.px
import com.guzifeng.oppowrite.ui.surface
import kotlin.math.abs
import kotlin.math.roundToInt

/** Geometry is in screen pixels, relative to TOP | LEFT. A handle can never go off screen. */
internal data class OverlayBounds(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun fit(w: Int, h: Int, minW: Int, minH: Int): OverlayBounds {
        val width = width.coerceIn(minOf(w, minW), w)
        val height = height.coerceIn(minOf(h, minH), h)
        return OverlayBounds(x.coerceIn(0, w - width), y.coerceIn(0, h - height), width, height)
    }

    fun drag(dx: Int, dy: Int, resize: Boolean, w: Int, h: Int, minW: Int, minH: Int): OverlayBounds {
        val next = if (resize) copy(width = minOf(width + dx, w - x), height = minOf(height + dy, h - y))
            else copy(x = x + dx, y = y + dy)
        return next.fit(w, h, minW, minH)
    }
}

internal class OverlayControls(
    private val wm: WindowManager,
    private val window: LinearLayout,
    private val lp: WindowManager.LayoutParams,
    private val key: String,
    private val screen: () -> Pair<Int, Int>
) {
    private val context = window.context
    private val prefs = context.getSharedPreferences("scan_window", Context.MODE_PRIVATE)
    private val defaultWidth = lp.width
    private val defaultHeight = lp.height
    private val minWidth = context.px(296)
    private val minHeight = context.px(if (key == "card") 260 else 300)
    private var bounds = OverlayBounds(0, 0, lp.width, lp.height)

    fun install(footer: LinearLayout, header: View? = null) {
        lp.gravity = Gravity.TOP or Gravity.LEFT
        val grip = LinearLayout(context).apply {
            contentDescription = "拖动三点移动悬浮窗"
            gravity = Gravity.CENTER
            repeat(3) {
                addView(View(context).apply { background = context.surface(Glass.muted, 4) },
                    LinearLayout.LayoutParams(context.px(6), context.px(6)).apply {
                        marginStart = context.px(4); marginEnd = context.px(4)
                    })
            }
            setOnClickListener { reset() }
        }
        window.addView(grip, 0, LinearLayout.LayoutParams(-1, context.px(32)))
        val handle = context.libraryGlyph(R.drawable.ic_resize).apply {
            contentDescription = "拖动调整悬浮窗大小"
            setPadding(context.px(10), context.px(10), 0, 0)
            setOnClickListener { reset() }
        }
        footer.addView(handle, LinearLayout.LayoutParams(context.px(36), context.px(36)).apply {
            marginStart = context.px(4)
        })
        attach(grip, resize = false)
        if (header != null) attach(header, resize = false)
        attach(handle, resize = true)
        reflow()
    }

    private fun save() {
        val (sw, sh) = screen()
        val density = context.resources.displayMetrics.density
        prefs.edit()
            .putFloat("$key.x", bounds.x.toFloat() / (sw - bounds.width).coerceAtLeast(1))
            .putFloat("$key.y", bounds.y.toFloat() / (sh - bounds.height).coerceAtLeast(1))
            .putFloat("$key.w", bounds.width / density)
            .putFloat("$key.h", bounds.height / density)
            .apply()
    }

    private fun reset() {
        reflow(defaults = true)
        save()
    }

    fun reflow(defaults: Boolean = false) {
        val (w, h) = screen()
        val density = context.resources.displayMetrics.density
        fun read(name: String, default: Float) =
            if (defaults) default else prefs.getFloat("$key.$name", default)
        val width = (density * read("w", defaultWidth / density)).roundToInt()
        val height = (density * read("h", defaultHeight / density)).roundToInt()
        val x = ((w - width) * read("x", .5f)).roundToInt()
        val y = ((h - height) * read("y", .5f)).roundToInt()
        display(OverlayBounds(x, y, width, height).fit(w, h, minWidth, minHeight))
    }

    private fun display(rect: OverlayBounds) {
        bounds = rect
        lp.width = rect.width
        lp.height = rect.height
        lp.x = rect.x
        lp.y = rect.y
        if (window.isAttachedToWindow) runCatching { wm.updateViewLayout(window, lp) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attach(handle: View, resize: Boolean) {
        var origin = bounds
        var downX = 0f
        var downY = 0f
        var moved = false
        var lastTap = 0L
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    origin = bounds
                    downX = event.rawX
                    downY = event.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).roundToInt()
                    val dy = (event.rawY - downY).roundToInt()
                    if (!moved && maxOf(abs(dx), abs(dy)) <= slop) return@setOnTouchListener true
                    moved = true
                    val (w, h) = screen()
                    display(origin.drag(dx, dy, resize, w, h, minWidth, minHeight))
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        save()
                        lastTap = 0L
                    } else if (lastTap > 0 && event.eventTime - lastTap <= ViewConfiguration.getDoubleTapTimeout()) {
                        lastTap = 0L
                        handle.performClick()
                    } else lastTap = event.eventTime
                }
                MotionEvent.ACTION_CANCEL -> { lastTap = 0L; display(origin) }
            }
            true
        }
    }
}
