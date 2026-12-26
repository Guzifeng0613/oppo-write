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
        /** 预设荧光色：黄（默认）/ 绿 / 蓝 / 粉 / 紫 */
        val PALETTE: List<Int> = listOf(
            0xFFFFD54F.toInt(), 0xFF80DE80.toInt(), 0xFF80D8FF.toInt(), 0xFFFF80AB.toInt(), 0xFFB39DDB.toInt()
        )
        val COLOR_NAMES = listOf("柠檬黄", "薄荷绿", "天空蓝", "樱花粉", "薰衣草紫")
        val DEFAULT_COLOR: Int = PALETTE[0]
    }

    private var popup: PopupWindow? = null

    fun show(anchorScreenRect: Rect, currentColor: Int = DEFAULT_COLOR, onPick: (Int) -> Unit) {
        dismiss()
        val parent = anchorView.popupParent()
        val area = parent.popupArea()
        if (!parent.isAttachedToWindow || area.isEmpty) return
        val context = anchorView.context
        val anchor = parent.fromScreen(anchorScreenRect)
        val gap = context.px(8)
        val label = context.caption("选择荧光色", 12f, Glass.muted)
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val labelWidth = label.measuredWidth + gap
        val showLabel = area.width() >= labelWidth + context.px(304)
        val w = minOf(area.width(), context.px(304) + if (showLabel) labelWidth else 0)
        val h = minOf(area.height(), context.px(56))
        val content = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            frost(28, overlay = true)
            setPadding(gap, 0, gap, 0)
            if (showLabel) {
                label.gravity = Gravity.CENTER
                addView(label, labelWidth, h)
            }
            val chipSize = ((w - 2 * gap) / 6 - context.px(12)).coerceIn(1, context.px(24))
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
            addView(context.icon(R.drawable.ic_x, "关闭选色条") { dismiss() },
                LinearLayout.LayoutParams(0, h, 1f))
        }

        val x = area.fitX(anchor.centerX() - w / 2, w)
        val above = anchor.top - gap - h
        val y = area.fitY(if (above >= area.top) above else anchor.bottom + gap, h)
        val window = PopupWindow(content, w, h, false).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = context.px(10).toFloat()
        }
        popup = window
        window.setOnDismissListener { if (popup === window) popup = null }
        try {
            window.showAtLocation(parent, Gravity.TOP or Gravity.LEFT, x, y)
        } catch (_: android.view.WindowManager.BadTokenException) {
            dismiss()
        }
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }

    fun isShowing(): Boolean = popup?.isShowing == true
}
