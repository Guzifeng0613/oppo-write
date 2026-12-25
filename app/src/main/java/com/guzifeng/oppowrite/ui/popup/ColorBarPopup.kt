package com.guzifeng.oppowrite.ui.popup

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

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
    private var selectedColor: Int = DEFAULT_COLOR
    private var onPick: ((Int) -> Unit)? = null

    private fun dp(d: Float): Int = (d * anchorView.resources.displayMetrics.density).toInt()

    private fun buildContent(): LinearLayout {
        val density = anchorView.resources.displayMetrics.density
        val root = LinearLayout(anchorView.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            elevation = dp(12f).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(1f), Color.parseColor("#E2E8F0"))
            }
        }

        val label = TextView(anchorView.context).apply {
            text = "选择荧光色"
            textSize = 13f
            setTextColor(Color.parseColor("#0F172A"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(10f), 0)
        }
        root.addView(label)

        PALETTE.forEachIndexed { index, color ->
            val button = View(anchorView.context).apply {
                val size = dp(28f)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = dp(6f)
                    marginEnd = dp(6f)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    val ringWidth = dp(if (color == selectedColor) 3f else 1f).toFloat()
                    val ringColor = if (color == selectedColor) Color.parseColor("#0F172A") else Color.parseColor("#CBD5E1")
                    setStroke(ringWidth.toInt(), ringColor)
                }
                contentDescription = COLOR_NAMES.getOrNull(index) ?: "颜色"
                setOnClickListener {
                    selectedColor = color
                    onPick?.invoke(color)
                    dismiss()
                }
            }
            root.addView(button)
        }

        val close = TextView(anchorView.context).apply {
            text = "✕"
            textSize = 14f
            setTextColor(Color.parseColor("#64748B"))
            gravity = Gravity.CENTER
            setPadding(dp(10f), 0, 0, 0)
            setOnClickListener { dismiss() }
        }
        root.addView(close)
        return root
    }

    /**
     * 在 [anchorScreenRect]（屏幕绝对坐标 px）附近弹出选色条：优先上方，上方空间不足放下方；左右防出屏。
     */
    fun show(anchorScreenRect: Rect, onPick: (Int) -> Unit) {
        dismiss()
        this.onPick = onPick
        val content = buildContent()
        val pm = anchorView.resources.displayMetrics
        val popup = PopupWindow(content, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            isOutsideTouchable = true
            isFocusable = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(12f).toFloat()
        }
        this.popup = popup

        content.measure(
            View.MeasureSpec.makeMeasureSpec(pm.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(pm.heightPixels, View.MeasureSpec.AT_MOST)
        )
        val popupW = content.measuredWidth
        val popupH = content.measuredHeight
        val margin = dp(8f)

        var x = anchorScreenRect.centerX() - popupW / 2
        x = x.coerceIn(margin, (pm.widthPixels - popupW - margin).coerceAtLeast(margin))

        var y = anchorScreenRect.top - popupH - margin
        if (y < margin) y = anchorScreenRect.bottom + margin
        y = y.coerceIn(margin, (pm.heightPixels - popupH - margin).coerceAtLeast(margin))

        try {
            val decor = (anchorView.context as? android.app.Activity)?.window?.decorView
            val parent = if (decor != null && decor.isAttachedToWindow) decor else anchorView
            if (parent.isAttachedToWindow || parent.windowToken != null) {
                popup.showAtLocation(parent, Gravity.TOP or Gravity.START, x, y)
            }
        } catch (_: Throwable) {
            try { popup.dismiss() } catch (_: Throwable) {}
            this.popup = null
        }
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
        onPick = null
    }

    fun isShowing(): Boolean = popup?.isShowing == true
}
