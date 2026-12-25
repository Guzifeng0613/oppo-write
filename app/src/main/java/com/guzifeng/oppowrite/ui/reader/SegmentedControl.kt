package com.guzifeng.oppowrite.ui.reader

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * macOS 风格分段选择器：浅灰轨道 + 白色圆角滑块（带轻微 elevation）+ 可选右侧数字小徽章（如「预览 4」）。
 */
class SegmentedControl @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : LinearLayout(context, attrs, defStyle) {

    private data class Slot(val root: FrameLayout, val inner: LinearLayout, val label: TextView, val badge: TextView)

    private val slots = ArrayList<Slot>()
    private var selectedIndex: Int = 0

    var onSelected: ((index: Int) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        background = ReaderTheme.bg(ReaderTheme.SEG_BG, 9f, context = context)
        val p = ReaderTheme.dp(context, 2f)
        setPadding(p, p, p, p)
    }

    fun setItems(labels: List<String>) {
        removeAllViews()
        slots.clear()
        labels.forEachIndexed { index, text ->
            val labelTv = TextView(context).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setSingleLine(true)
            }
            val badgeTv = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                gravity = Gravity.CENTER
                setPadding(ReaderTheme.dp(context, 5f), 0, ReaderTheme.dp(context, 5f), 0)
                visibility = GONE
                minimumWidth = ReaderTheme.dp(context, 16f)
                minHeight = ReaderTheme.dp(context, 16f)
            }
            val inner = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                addView(labelTv, LinearLayout.LayoutParams(0, ViewGroup_Layout.WRAP, 1f))
                addView(badgeTv, LinearLayout.LayoutParams(ViewGroup_Layout.WRAP, ViewGroup_Layout.WRAP).apply {
                    marginStart = ReaderTheme.dp(context, 4f)
                })
            }
            val root = FrameLayout(context).apply {
                addView(inner, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                contentDescription = text
                setOnClickListener { setSelectedIndex(index, notify = true) }
            }
            slots.add(Slot(root, inner, labelTv, badgeTv))
            addView(root, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                if (index > 0) marginStart = ReaderTheme.dp(context, 2f)
            })
        }
        val safe = selectedIndex.coerceIn(0, (slots.size - 1).coerceAtLeast(0))
        selectedIndex = if (slots.isEmpty()) 0 else safe
        renderStyles()
    }

    private object ViewGroup_Layout {
        const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
    }

    fun setSelectedIndex(index: Int, notify: Boolean = false) {
        if (slots.isEmpty()) return
        val safe = index.coerceIn(0, slots.size - 1)
        val changed = selectedIndex != safe
        selectedIndex = safe
        renderStyles()
        if (notify && (changed || notify)) onSelected?.invoke(selectedIndex)
    }

    fun getSelectedIndex(): Int = selectedIndex

    fun setBadge(index: Int, text: String?) {
        val slot = slots.getOrNull(index) ?: return
        if (text.isNullOrEmpty()) {
            slot.badge.visibility = GONE
        } else {
            slot.badge.visibility = VISIBLE
            slot.badge.text = text
        }
        renderStyles()
    }

    fun setItemLabel(index: Int, text: String) {
        slots.getOrNull(index)?.label?.text = text
    }

    private fun renderStyles() {
        slots.forEachIndexed { i, s ->
            val sel = i == selectedIndex
            s.root.background = if (sel) {
                ReaderTheme.bg(ReaderTheme.WHITE, 7f, context = context).also { s.root.elevation = ReaderTheme.dp(context, 1f).toFloat() }
            } else {
                s.root.elevation = 0f
                null
            }
            s.label.setTextColor(if (sel) ReaderTheme.INK_1 else ReaderTheme.INK_3)
            s.label.setTypeface(s.label.typeface, if (sel) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            s.badge.background = ReaderTheme.bg(
                if (sel) ReaderTheme.ACCENT_SOFT else ReaderTheme.BADGE_GRAY_BG_2,
                8f,
                context = context
            )
            s.badge.setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_3)
        }
    }
}
