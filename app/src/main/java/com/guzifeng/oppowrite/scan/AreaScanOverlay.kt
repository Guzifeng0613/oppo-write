package com.guzifeng.oppowrite.scan

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.guzifeng.oppowrite.scan.ScreenScanCore.ScreenBlock
import com.guzifeng.oppowrite.ui.*
import kotlin.math.roundToInt

/** Transparent, temporary input surface. It holds coordinates and recognized words, never pixels. */
internal class AreaScanOverlay(
    context: Context,
    val target: ScanTarget,
    private val scan: (ScanArea) -> Unit,
    private val translate: (String) -> Unit,
    private val close: () -> Unit
) : FrameLayout(context) {
    private enum class State { PICK, CAPTURING, READING, WORDS }
    private var state = State.PICK
    private val origin = IntArray(2)
    private val shade = Paint().apply { color = 0x3520314b }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Glass.blue
        style = Paint.Style.STROKE
        strokeWidth = context.px(2).toFloat()
    }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var startX = 0
    private var startY = 0
    private var pointer = -1
    private var region: ScanArea? = null
    private var words = emptyList<ScreenBlock>()
    private var first = -1
    private var last = -1
    private val hint = context.caption("用笔或手指拖出矩形，松开识别框内英文", 13f, Glass.ink, true)
    private val toolbar = context.column()
    private val reset = context.libraryButton("重新框选") { reset() }
    private val all = context.libraryButton("翻译选区", primary = true) {
        if (words.isNotEmpty()) translate(ScreenScanCore.joinSelection(words))
    }
    private val quit = context.libraryButton("退出") { close() }
    private val surface = object : View(context) {
        override fun onDraw(canvas: Canvas) = drawSelection(canvas)
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = touch(event)
    }

    init {
        isClickable = true
        surface.contentDescription = "英文框选区域"
        addView(surface, LayoutParams(-1, -1))
        toolbar.apply {
            frost(18, true)
            setPadding(context.px(10), context.px(8), context.px(10), context.px(10))
            isClickable = true
            hint.gravity = Gravity.CENTER
            hint.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            addView(hint, -1, -2)
            addView(context.line().apply {
                addView(reset, flexWidth())
                addView(all, flexWidth().apply { marginStart = context.px(6) })
                addView(quit, flexWidth().apply { marginStart = context.px(6) })
            }, LinearLayout.LayoutParams(-1, context.px(40)).apply { topMargin = context.px(6) })
        }
        addView(toolbar, LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        reset()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        getLocationOnScreen(origin)
        positionBar()
    }

    private fun positionBar() {
        val margin = context.px(12)
        val window = target.area
        val barWidth = minOf(width - margin * 2, context.px(445), window.width).coerceAtLeast(1)
        if (toolbar.layoutParams.width != barWidth) {
            toolbar.layoutParams = (toolbar.layoutParams as LayoutParams).apply { width = barWidth }
        }
        val x = (window.left + window.right - barWidth) / 2 - origin[0]
        val y = if ((region?.bottom ?: 0) >= window.bottom - toolbar.height - 2 * margin)
            (region?.top ?: window.top) - toolbar.height - margin else window.bottom - toolbar.height - margin
        toolbar.x = x.coerceIn(0, (width - barWidth).coerceAtLeast(0)).toFloat()
        toolbar.y = (y - origin[1]).coerceIn(margin, (height - toolbar.height - margin).coerceAtLeast(margin)).toFloat()
    }

    fun reset(message: String = "用笔或手指拖出矩形，松开识别框内英文") {
        state = State.PICK
        region = null
        words = emptyList()
        first = -1
        last = -1
        hint.text = message
        reset.visibility = GONE
        all.visibility = GONE
        toolbar.visibility = VISIBLE
        surface.invalidate()
        positionBar()
    }

    fun progress() {
        state = State.READING
        hint.text = "本机正在识别选区…"
        toolbar.visibility = VISIBLE
        positionBar()
        surface.invalidate()
    }

    fun showWords(items: List<ScreenBlock>, timing: String) {
        if (items.isEmpty()) {
            reset("没有识别到英文，请放大文字后重新框选")
            return
        }
        words = items
        state = State.WORDS
        first = -1
        last = -1
        hint.text = "点词或连续滑取  ·  $timing"
        reset.visibility = VISIBLE
        all.visibility = VISIBLE
        toolbar.visibility = VISIBLE
        positionBar()
        surface.invalidate()
    }

    private fun drawSelection(canvas: Canvas) {
        if (state == State.CAPTURING) return
        val area = region
        if (area == null) {
            val clip = target.area
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
            rect.set((clip.left - origin[0]).toFloat(), (clip.top - origin[1]).toFloat(),
                (clip.right - origin[0]).toFloat(), (clip.bottom - origin[1]).toFloat())
            canvas.drawRect(rect, border)
            return
        }
        canvas.save()
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        rect.set(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat())
        val w = (width + origin[0]).toFloat()
        val h = (height + origin[1]).toFloat()
        canvas.drawRect(0f, 0f, w, rect.top, shade)
        canvas.drawRect(0f, rect.bottom, w, h, shade)
        canvas.drawRect(0f, rect.top, rect.left, rect.bottom, shade)
        canvas.drawRect(rect.right, rect.top, w, rect.bottom, shade)
        canvas.drawRect(rect, border)
        if (state == State.PICK) {
            mark.color = Glass.blue
            canvas.drawCircle(rect.left, rect.top, context.px(5).toFloat(), mark)
            canvas.drawCircle(rect.right, rect.bottom, context.px(5).toFloat(), mark)
        }
        val selected = minOf(first, last)..maxOf(first, last)
        val radius = context.px(3).toFloat()
        words.forEachIndexed { index, word ->
            mark.color = if (index in selected) 0x551564d7 else 0x39919aaa
            rect.set(word.left.toFloat(), word.top.toFloat(), word.right.toFloat(), word.bottom.toFloat())
            canvas.drawRoundRect(rect, radius, radius, mark)
        }
        canvas.restore()
    }

    private fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pointer = -1
            if (state == State.PICK) reset()
            first = -1
            last = -1
            surface.invalidate()
            return true
        }
        if (state == State.CAPTURING || state == State.READING) return true
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        val up = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP
        if (down) {
            getLocationOnScreen(origin)
            pointer = event.getPointerId(0)
        }
        if (up && event.getPointerId(event.actionIndex) != pointer) return true
        val i = event.findPointerIndex(pointer)
        if (i < 0) return true
        val x = event.getX(i).roundToInt() + origin[0]
        val y = event.getY(i).roundToInt() + origin[1]
        if (state == State.PICK) {
            if (down) {
                if (!target.area.contains(x, y)) { pointer = -1; return true }
                toolbar.visibility = INVISIBLE
                startX = x
                startY = y
            }
            val area = target.area.selection(startX, startY, x, y, context.px(20))
            region = area
            if (up) {
                state = State.CAPTURING
                pointer = -1
                scan(area)
            }
        } else {
            val at = ScanSelection.hit(words, x, y, context.px(8))
            if (down) { first = at; last = at }
            if (at >= 0) {
                if (first < 0) first = at
                last = at
            }
            if (up) {
                pointer = -1
                val text = ScanSelection.text(words, first, last)
                if (text.isNotBlank()) translate(text)
            }
        }
        surface.invalidate()
        return true
    }
}
