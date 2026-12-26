package com.guzifeng.oppowrite.ui.popup

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.ui.Glass
import com.guzifeng.oppowrite.ui.caption
import com.guzifeng.oppowrite.ui.frost
import com.guzifeng.oppowrite.ui.icon
import com.guzifeng.oppowrite.ui.px

/**
 * 荧光笔松手后弹出的选色条。
 * [anchorScreenRect] 为屏幕绝对坐标 px（left/top/right/bottom），组件内部据此定位到选区上方/下方。
 */
class ColorBarPopup(private val anchorView: View) {

    companion object {
        /** 预设荧光色：黄/ 绿 / 蓝 / 粉 / 紫 */
        val PALETTE: List<Int> = listOf(
            0xFFFFD54F.toInt(), 0xFF80DE80.toInt(), 0xFF80D8FF.toInt(), 0xFFFF80AB.toInt(), 0xFFB39DDB.toInt()
        )
        val COLOR_NAMES = listOf("柠檬黄", "薄荷绿", "天空蓝", "樱花粉", "薰衣草紫")
        val DEFAULT_COLOR: Int = PALETTE[0]
    }

    private var popup: PopupWindow? = null

    fun show(
        anchorScreenRect: Rect,
        currentColor: Int? = null,
        translate: (() -> Unit)? = null,
        onClose: () -> Unit = {},
        onPick: (Int) -> Unit
    ) {
        dismiss()
        val parent = anchorView.popupParent()
        val area = parent.popupArea()
        if (!parent.isAttachedToWindow || area.isEmpty) return onClose()
        val context = anchorView.context
        val anchor = parent.fromScreen(anchorScreenRect)
        val gap = context.px(6)
        val extra = if (translate == null) 0 else context.px(64)
        val w = minOf(area.width(), context.px(300) + extra)
        val h = minOf(area.height(), context.px(56))
        val content = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            frost(28, overlay = true)
            setPadding(gap, 0, gap, 0)
            val chipSize = ((w - 2 * gap - extra) / 6 - context.px(10)).coerceIn(1, context.px(24))
            PALETTE.forEachIndexed { index, color ->
                val button = InkSwatch(context, COLOR_NAMES[index], color,
                    (chipSize / resources.displayMetrics.density).toInt().coerceAtLeast(1)).apply {
                    mark(color == currentColor)
                    setOnClickListener {
                        dismiss()
                        onPick(color)
                    }
                }
                addView(button, LinearLayout.LayoutParams(0, h, 1f))
            }
            if (translate != null) {
                addView(View(context).apply { setBackgroundColor(Glass.line) }, 1, context.px(22))
                addView(context.caption("翻译", 14f, Glass.blue, true).apply {
                    gravity = Gravity.CENTER
                    setOnClickListener { dismiss(); translate() }
                }, extra, h)
            }
            addView(context.icon(R.drawable.ic_x, "取消选区") { dismiss() },
                LinearLayout.LayoutParams(0, h, 1f))
        }

        display(anchor, area, parent, content, w, h, onClose)
    }

    private fun display(anchor: Rect, area: Rect, parent: View, content: View, w: Int, h: Int, onClose: () -> Unit) {
        val context = parent.context
        val gap = context.px(8)
        val visiblePaper = Rect()
        val horizontal = if (anchorView.getLocalVisibleRect(visiblePaper)) {
            val origin = IntArray(2).also(anchorView::getLocationOnScreen)
            visiblePaper.offset(origin[0], origin[1])
            val paper = parent.fromScreen(visiblePaper)
            if (paper.intersect(area) && paper.width() >= w) paper else area
        } else area
        val x = horizontal.fitX(anchor.centerX() - w / 2, w)
        val above = anchor.top - gap - h
        val y = area.fitY(if (above >= area.top) above else anchor.bottom + gap, h)
        val window = PopupWindow(content, w, h, false).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = context.px(10).toFloat()
        }
        popup = window
        window.setOnDismissListener { if (popup === window) popup = null; onClose() }
        try {
            window.showAtLocation(parent, Gravity.TOP or Gravity.LEFT, x, y)
        } catch (_: android.view.WindowManager.BadTokenException) {
            dismiss()
            onClose()
        }
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }

    fun isShowing(): Boolean = popup?.isShowing == true
}
