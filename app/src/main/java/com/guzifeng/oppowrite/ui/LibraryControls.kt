package com.guzifeng.oppowrite.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import com.guzifeng.oppowrite.R

internal val danger = 0xffb52d3c.toInt()

internal fun Context.libraryRipple(fill: Int, radius: Int = 13, border: Int = Color.TRANSPARENT) =
    RippleDrawable(ColorStateList.valueOf(0x24215aab), surface(fill, radius, border), surface(Color.WHITE, radius))

internal fun Context.libraryButton(
    label: String, primary: Boolean = false, destructive: Boolean = false, action: () -> Unit
) = caption(label, 14f, if (primary) Color.WHITE else if (destructive) danger else Glass.blue, true).apply {
    gravity = Gravity.CENTER
    isFocusable = true
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
    setPadding(px(6), 0, px(6), 0)
    background = libraryRipple(if (!primary) Glass.soft else if (destructive) danger else Glass.blue)
    setOnClickListener { action() }
}

internal fun Context.libraryGlyph(icon: Int, tint: Int = Glass.muted) = ImageView(this).apply {
    setImageResource(icon)
    setColorFilter(tint)
}

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun flexWidth(height: Int = MATCH_PARENT) = LinearLayout.LayoutParams(0, height, 1f)
internal fun flexHeight() = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)

internal fun Context.libraryLabel(text: String) = caption(text, 12.5f, Glass.muted, true).apply {
    setPadding(px(4), px(14), px(4), px(6))
}

internal fun LinearLayout.field(label: String, value: String = "", hint: String = "", multiline: Boolean = false): EditText {
    addView(context.libraryLabel(label))
    return EditText(context).also { input ->
        input.apply {
            contentDescription = label
            textSize = 15f
            isSingleLine = !multiline
            if (multiline) {
                minLines = 2
                maxLines = 8
                gravity = Gravity.TOP or Gravity.START
            }
            setText(value)
            this.hint = hint
            setTextColor(Glass.ink)
            setHintTextColor(Glass.muted)
            background = context.surface(0xe8ffffff.toInt(), 12, Glass.line)
            setPadding(context.px(13), context.px(10), context.px(13), context.px(10))
            minimumHeight = context.px(46)
        }
        addView(input, MATCH_PARENT, WRAP_CONTENT)
    }
}

internal fun LinearLayout.choice(label: String, initial: Boolean, change: (Boolean) -> Unit) {
    val icon = context.libraryGlyph(R.drawable.ic_check, Glass.blue)
    val title = context.caption(label, 14f)
    addView(context.line().apply {
        minimumHeight = context.px(46)
        setPadding(context.px(12), context.px(7), context.px(10), context.px(7))
        addView(title, flexWidth(WRAP_CONTENT))
        addView(icon, context.px(20), context.px(20))
        fun mark(checked: Boolean) {
            isSelected = checked
            title.setTextColor(if (checked) Glass.blue else Glass.ink)
            icon.visibility = if (checked) View.VISIBLE else View.INVISIBLE
            background = context.libraryRipple(if (checked) Glass.soft else 0xcfffffff.toInt())
        }
        mark(initial)
        setOnClickListener {
            mark(!isSelected)
            change(isSelected)
        }
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.px(4) })
}

internal fun View.confirmLibraryAction(
    title: String, detail: String, label: String, destructive: Boolean = false, action: () -> Unit
) {
    ReadingPreferences(context, rootView, title, 420).apply {
        content(context.caption(detail, 15f).apply {
            setPadding(context.px(6), context.px(12), context.px(6), context.px(8))
            setLineSpacing(context.px(4).toFloat(), 1f)
        })
        confirm(label, destructive, action)
        show()
    }
}
