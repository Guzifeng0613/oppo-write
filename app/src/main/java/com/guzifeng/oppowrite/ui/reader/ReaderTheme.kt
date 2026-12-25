package com.guzifeng.oppowrite.ui.reader

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList

/**
 * 「简页」Mac 原生极简材质风设计令牌（与简页阅读原型 CSS 变量精确对应）。
 * 低饱和浅蓝灰底、1px 细分割线、#007AFF 强调色、无 emoji。
 */
object ReaderTheme {
    val WINDOW_BG: Int = Color.rgb(238, 241, 246)      // #EEF1F6 顶栏与窗体底色
    val RAIL_BG: Int = Color.rgb(234, 238, 246)        // 左栏毛玻璃实色近似
    val STAGE_BG: Int = Color.rgb(235, 239, 245)       // #EBEFF5 中间阅读画布底色
    val WHITE: Int = Color.WHITE
    val CARD_WHITE: Int = Color.rgb(253, 254, 255)

    val HAIRLINE: Int = Color.rgb(224, 229, 238)       // 细分割线
    val HAIRLINE_STRONG: Int = Color.rgb(212, 219, 231)

    val ACCENT: Int = Color.rgb(0, 122, 255)           // #007AFF
    val ACCENT_SOFT: Int = Color.rgb(224, 238, 255)    // #E0EEFF 选中浅蓝
    val SEL_BG: Int = Color.rgb(229, 241, 255)
    val HOVER_BG: Int = Color.rgb(243, 246, 251)

    val INK_1: Int = Color.rgb(29, 36, 48)             // #1D2430 主标题
    val INK_2: Int = Color.rgb(61, 70, 86)             // #3D4656 正文工具
    val INK_3: Int = Color.rgb(105, 115, 134)          // #697386 次要说明
    val INK_4: Int = Color.rgb(135, 145, 163)          // #8791A3 弱提示

    val SEG_BG: Int = Color.rgb(231, 234, 240)         // rgba(116,126,145,.11) 叠浅蓝灰实色
    val PAPER_LINE: Int = Color.rgb(241, 245, 250)     // #F1F5FA 手写横线纸
    val BADGE_GRAY_BG: Int = Color.rgb(240, 242, 246)
    val BADGE_GRAY_BG_2: Int = Color.rgb(234, 237, 243)

    // macOS 红黄绿三灯
    val LIGHT_RED: Int = Color.rgb(255, 95, 87)
    val LIGHT_YELLOW: Int = Color.rgb(254, 188, 46)
    val LIGHT_GREEN: Int = Color.rgb(40, 200, 64)

    // 钢笔/手写五色：石墨黑、系统蓝、朱红、松绿、琥珀橙
    val PEN_COLORS: IntArray = intArrayOf(
        0xFF1D2430.toInt(),
        0xFF007AFF.toInt(),
        0xFFE5484D.toInt(),
        0xFF30A46C.toInt(),
        0xFFD97706.toInt()
    )

    // 荧光四色：柠檬黄、薄荷绿、天空蓝、樱花粉（与松手选色条色板同族）
    val HL_COLORS: IntArray = intArrayOf(
        0xFFFFD54F.toInt(),
        0xFF80DE80.toInt(),
        0xFF80D8FF.toInt(),
        0xFFFF80AB.toInt()
    )

    // 标签色板
    val TAG_PALETTE: IntArray = intArrayOf(
        0xFF007AFF.toInt(), 0xFF5E5CE6.toInt(), 0xFF30A46C.toInt(),
        0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFF64D2FF.toInt()
    )

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun bg(fill: Int, radiusDp: Float, strokeColor: Int? = null, strokeWidthDp: Float = 0f, context: Context? = null): GradientDrawable {
        val d = context?.let { dp(it, 1f) } ?: 3
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = if (context != null) dp(context, radiusDp).toFloat() else radiusDp * 3f
            if (strokeColor != null && strokeWidthDp > 0f) {
                val sw = if (context != null) dp(context, strokeWidthDp).coerceAtLeast(1) else (strokeWidthDp * d).toInt().coerceAtLeast(1)
                setStroke(sw, strokeColor)
            }
        }
    }

    fun ripple(fill: Int, radiusDp: Float, context: Context, strokeColor: Int? = null, strokeWidthDp: Float = 0f): Drawable {
        val content = bg(fill, radiusDp, strokeColor, strokeWidthDp, context)
        val mask = bg(Color.WHITE, radiusDp, null, 0f, context)
        val rippleColor = if (fill == ACCENT) 0x33FFFFFF else 0x1F007AFF
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun circle(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
}
