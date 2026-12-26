package com.guzifeng.oppowrite.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

internal object Glass {
    val ink = 0xff1c2a40.toInt()
    val muted = 0xff586983.toInt()
    val blue = 0xff1564d7.toInt()
    val soft = 0xffdeebff.toInt()
    val line = 0x20284670

    fun behind(activity: Activity, root: View) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        WindowCompat.getInsetsController(activity.window, root).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        root.setBackgroundResource(com.guzifeng.oppowrite.R.drawable.reader_backdrop)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }
}

internal fun Context.px(value: Int) = (resources.displayMetrics.density * value).roundToInt()

internal fun Context.surface(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) =
    GradientDrawable().apply {
        cornerRadius = px(radius).toFloat()
        setColor(fill)
        if (border != Color.TRANSPARENT) setStroke(px(1).coerceAtLeast(1), border)
    }

/** Frosted tint, white rim and a small elevation instead of sampling or blurring the ink surface. */
internal fun View.frost(radius: Int = 22, overlay: Boolean = false) {
    val colors = if (overlay) intArrayOf(0xfaffffff.toInt(), 0xf7edf3ff.toInt())
        else intArrayOf(0xbaffffff.toInt(), 0x77f5faff)
    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
        cornerRadius = context.px(radius).toFloat()
        setStroke(context.px(1).coerceAtLeast(1), 0xe6ffffff.toInt())
    }
    elevation = context.px(if (overlay) 10 else 3).toFloat()
    outlineAmbientShadowColor = 0x55486692
    outlineSpotShadowColor = 0x66496594
    clipToOutline = true
}

internal fun Context.caption(label: String, size: Float, color: Int = Glass.ink, bold: Boolean = false) =
    TextView(this).apply {
        text = label
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
    }

internal fun Context.icon(res: Int, label: String, action: () -> Unit) =
    ImageButton(this).apply {
        contentDescription = label
        tooltipText = label
        setImageResource(res)
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setPadding(px(12), px(12), px(12), px(12))
        markActive(false)
        setOnClickListener { action() }
    }

internal fun ImageButton.markActive(active: Boolean, primary: Boolean = false) {
    isSelected = active
    setColorFilter(if (!active) Glass.ink else if (primary) Color.WHITE else Glass.blue)
    val mask = context.surface(Color.WHITE, 22)
    val fill = context.surface(if (!active) Color.TRANSPARENT else if (primary) Glass.blue else 0x92ffffff.toInt(), 22)
    background = RippleDrawable(ColorStateList.valueOf(0x321564d7), fill, mask)
}

internal class Segments(context: Context, labels: List<String>, private val onPick: (Int) -> Unit) :
    LinearLayout(context) {
    var selected = 0
        private set

    init {
        background = context.surface(0x122e4f7a, 14)
        setPadding(context.px(3), context.px(3), context.px(3), context.px(3))
        labels.forEachIndexed { index, label ->
            addView(context.caption(label, 13f).apply {
                gravity = Gravity.CENTER
                setSingleLine()
                setOnClickListener { select(index); onPick(index) }
            }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
        select(0)
    }

    fun select(index: Int) {
        selected = index
        for (i in 0 until childCount) {
            val tab = getChildAt(i) as TextView
            tab.isSelected = i == index
            tab.background = if (i == index) context.surface(Color.WHITE, 11) else null
            tab.elevation = if (i == index) context.px(1).toFloat() else 0f
            tab.setTextColor(if (i == index) Glass.blue else Glass.muted)
            tab.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }
}
