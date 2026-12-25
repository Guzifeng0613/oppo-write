package com.guzifeng.oppowrite.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import com.guzifeng.oppowrite.data.ToolMode
import java.util.Locale

/**
 * 「简页」阅读器顶栏（Mac 风格）：
 * 左：红黄绿三圆圈（× / − / 全屏） + 左栏开关 + 文档标题与副标题（点击开文献书架）；
 * 中：浅灰胶囊工具组（选择 | 钢笔 ▾ | 荧光笔 ▾ | 橡皮小图标 | 翻译 | 设置）；
 * 右：上一页 / 页码 / 下一页 + 书签 + 笔记侧栏开关 + 全屏。
 */
class ReaderTopBarView(context: Context) : LinearLayout(context) {

    interface Callback {
        fun onLightClose()
        fun onLightMinimize()
        fun onLightFullscreen()
        fun onToggleLeftRail()
        fun onTitleClick()
        fun onSelectMode()
        fun onPenMode()
        fun onEraserMode()
        fun onHighlightMode()
        fun onHighlightColorChanged(color: Int)
        fun onHighlightWidthScaleChanged(scale: Float)
        fun onPenColorChanged(color: Int)
        fun onPenWidthChanged(widthPt: Float)
        fun onTranslateClick()
        fun onSettingsClick()
        fun onPrevPage()
        fun onNextPage()
        fun onPageIndicatorClick()
        fun onBookmarkCurrentClick()
        fun onToggleNoteRail()
        fun onToggleFullscreen()
    }

    var callback: Callback? = null

    val titleView: TextView
    private val subtitleView: TextView
    private val pageTv: TextView

    private val toolItems = HashMap<String, View>()
    private val toolLabels = ArrayList<TextView>()
    private val toolGlyphs = HashMap<String, UiGlyphView>()

    private val railBtnIcon: UiGlyphView
    private val noteRailBtnBox: FrameLayout
    private val noteRailIcon: UiGlyphView
    private val bookmarkIcon: UiGlyphView
    private val fullscreenIcon: UiGlyphView
    private val subtitleContainer: View

    private var currentMode: ToolMode = ToolMode.HIGHLIGHT
    private var curPenColor: Int = ReaderTheme.PEN_COLORS[0]
    private var curPenWidth: Float = 2.2f
    private var curHlScale: Float = 1.3f
    private var curHlColor: Int = ReaderTheme.HL_COLORS[0]
    private var compactMode: Boolean = false

    private var penPopup: PopupWindow? = null
    private var hlPopup: PopupWindow? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(ReaderTheme.WINDOW_BG)

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(12f), 0)
        }
        addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56f)))

        // ---------- 左组：三圆圈 + sidebar + 标题 ----------
        val leftGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        leftGroup.addView(lightDot(ReaderTheme.LIGHT_RED, 1) { callback?.onLightClose() }, lightLp())
        leftGroup.addView(lightDot(ReaderTheme.LIGHT_YELLOW, 2) { callback?.onLightMinimize() }, lightLp())
        leftGroup.addView(lightDot(ReaderTheme.LIGHT_GREEN, 3) { callback?.onLightFullscreen() }, lightLp())

        railBtnIcon = glyph(UiGlyphView.SIDEBAR, 18f, ReaderTheme.INK_2)
        val railBtn = iconBox(railBtnIcon, 34f) { callback?.onToggleLeftRail() }.apply {
            contentDescription = "展开或收起左侧索引栏"
        }
        leftGroup.addView(railBtn, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply { marginStart = dp(6f) })

        val titleBox = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(2f), dp(6f), dp(2f))
            background = ReaderTheme.ripple(Color.TRANSPARENT, 7f, context)
            setOnClickListener { callback?.onTitleClick() }
            contentDescription = "文献标题，点击切换文献"
        }
        val titleTextCol = LinearLayout(context).apply { orientation = VERTICAL }
        titleView = TextView(context).apply {
            text = "简页阅读"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(ReaderTheme.INK_1)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        titleTextCol.addView(titleView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        subtitleView = TextView(context).apply {
            text = "PDF 原文"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ReaderTheme.INK_3)
            setPadding(0, dp(1f), 0, 0)
        }
        titleTextCol.addView(subtitleView)
        titleBox.addView(titleTextCol)
        val titleChev = glyph(UiGlyphView.CHEV_DOWN, 12f, ReaderTheme.INK_4)
        titleBox.addView(titleChev, LinearLayout.LayoutParams(dp(16f), dp(24f)).apply { marginStart = dp(2f) })
        subtitleContainer = titleChev
        val titleLp = LinearLayout.LayoutParams(dp(210f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(2f) }
        leftGroup.addView(titleBox, titleLp)

        bar.addView(leftGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ---------- 中组：胶囊工具组（外层 FrameLayout 权重 1f，胶囊居中且防重叠） ----------
        val midHolder = FrameLayout(context)
        val capsule = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ReaderTheme.bg(ReaderTheme.SEG_BG, 9f, context = context)
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
        }

        capsule.addView(buildToolCapsule("select", "选择", UiGlyphView.CURSOR) { callback?.onSelectMode() })

        // 钢笔 + ▾
        val penGroup = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val penMain = buildCapsuleInner("pen", "钢笔", UiGlyphView.PEN) { callback?.onPenMode() }
        val penCaret = View(context).apply {
            background = null
        }
        val penCaretGlyph = glyph(UiGlyphView.CHEV_DOWN, 11f, ReaderTheme.INK_3)
        toolGlyphs["pen_caret"] = penCaretGlyph
        val penCaretBox = iconBox(penCaretGlyph, 20f) { showPenPopup(penGroup) }
        penGroup.addView(penMain)
        penGroup.addView(penCaretBox, LinearLayout.LayoutParams(dp(20f), dp(28f)))
        penGroup.background = capsuleBg(false)
        toolItems["pen_group"] = penGroup
        capsule.addView(penGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)).apply { marginStart = dp(2f) })
        @Suppress("UNUSED_VARIABLE") val unusedPenCaret = penCaret

        // 荧光笔 + ▾
        val hlGroup = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val hlMain = buildCapsuleInner("hl", "荧光笔", UiGlyphView.HIGHLIGHTER) { callback?.onHighlightMode() }
        val hlCaretGlyph = glyph(UiGlyphView.CHEV_DOWN, 11f, ReaderTheme.INK_3)
        toolGlyphs["hl_caret"] = hlCaretGlyph
        val hlCaretBox = iconBox(hlCaretGlyph, 20f) { showHlPopup(hlGroup) }
        hlGroup.addView(hlMain)
        hlGroup.addView(hlCaretBox, LinearLayout.LayoutParams(dp(20f), dp(28f)))
        hlGroup.background = capsuleBg(false)
        toolItems["hl_group"] = hlGroup
        capsule.addView(hlGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)).apply { marginStart = dp(2f) })

        // 橡皮小图标按钮（擦除页面手写笔迹，保持顶栏极简不占文字空间）
        val eraserIcon = glyph(UiGlyphView.ERASER, 16f, ReaderTheme.INK_2)
        val eraserBox = iconBox(eraserIcon, 32f) { callback?.onEraserMode() }.apply {
            contentDescription = "橡皮擦"
        }
        toolItems["eraser"] = eraserBox
        toolGlyphs["eraser"] = eraserIcon
        capsule.addView(eraserBox, LinearLayout.LayoutParams(dp(32f), dp(28f)).apply { marginStart = dp(2f) })

        // 竖分隔线
        capsule.addView(View(context).apply { setBackgroundColor(ReaderTheme.HAIRLINE_STRONG) }, LinearLayout.LayoutParams(dp(1f), dp(16f)).apply {
            marginStart = dp(5f); marginEnd = dp(5f)
        })

        capsule.addView(buildToolCapsule("translate", "翻译", UiGlyphView.TRANSLATE) { callback?.onTranslateClick() })
        capsule.addView(buildToolCapsule("settings", "设置", UiGlyphView.GEAR) { callback?.onSettingsClick() })

        midHolder.addView(capsule, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        bar.addView(midHolder, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        // ---------- 右组：页码导航 + 书签 + 笔记侧栏 + 全屏 ----------
        val rightGroup = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), 0, 0, 0)
        }
        rightGroup.addView(iconBox(glyph(UiGlyphView.CHEV_LEFT, 17f, ReaderTheme.INK_2), 30f) { callback?.onPrevPage() }, LinearLayout.LayoutParams(dp(30f), dp(36f)))
        pageTv = TextView(context).apply {
            text = "1 / 1"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ReaderTheme.INK_2)
            gravity = Gravity.CENTER
            setSingleLine(true)
            background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
            setOnClickListener { callback?.onPageIndicatorClick() }
            contentDescription = "当前页码，点击跳页"
        }
        rightGroup.addView(pageTv, LinearLayout.LayoutParams(dp(60f), dp(30f)))
        rightGroup.addView(iconBox(glyph(UiGlyphView.CHEV_RIGHT, 17f, ReaderTheme.INK_2), 30f) { callback?.onNextPage() }, LinearLayout.LayoutParams(dp(30f), dp(36f)))

        bookmarkIcon = glyph(UiGlyphView.BOOKMARK, 17f, ReaderTheme.INK_2)
        rightGroup.addView(iconBox(bookmarkIcon, 32f) { callback?.onBookmarkCurrentClick() }, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply { marginStart = dp(2f) })

        noteRailIcon = glyph(UiGlyphView.NOTE_PENCIL, 17f, ReaderTheme.INK_2)
        noteRailBtnBox = iconBox(noteRailIcon, 30f) { callback?.onToggleNoteRail() }.apply { contentDescription = "显示或隐藏笔记侧栏" }
        rightGroup.addView(noteRailBtnBox, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply { marginStart = dp(2f) })

        fullscreenIcon = glyph(UiGlyphView.EXPAND, 16f, ReaderTheme.INK_2)
        rightGroup.addView(iconBox(fullscreenIcon, 32f) { callback?.onToggleFullscreen() }, LinearLayout.LayoutParams(dp(34f), dp(36f)).apply { marginStart = dp(2f) })

        bar.addView(rightGroup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 底部 1px hairline
        addView(View(context).apply { setBackgroundColor(ReaderTheme.HAIRLINE) }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))
    }

    private fun dp(v: Float): Int = ReaderTheme.dp(context, v)

    private fun lightLp(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(dp(25f), dp(32f)).apply { marginEnd = dp(1f) }

    private fun lightLpWidth(): Int = dp(12f)

    private inner class MacLightDot(
        private val dotColor: Int,
        private val symbolType: Int,
        private val onTap: () -> Unit
    ) : View(context) {
        private var pressedDown: Boolean = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { pressedDown = true; invalidate(); return true }
                MotionEvent.ACTION_UP -> {
                    val was = pressedDown
                    pressedDown = false
                    invalidate()
                    if (was) onTap()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { pressedDown = false; invalidate(); return true }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val r = minOf(width, height) / 2f - dp(6f)
            p.style = Paint.Style.FILL
            p.color = dotColor
            canvas.drawCircle(width / 2f, height / 2f, r, p)
            if (pressedDown) {
                p.style = Paint.Style.STROKE
                p.color = 0x66000000
                p.strokeWidth = dp(1.2f).toFloat()
                p.strokeCap = Paint.Cap.ROUND
                val cx = width / 2f
                val cy = height / 2f
                val d = r * 0.48f
                when (symbolType) {
                    1 -> { canvas.drawLine(cx - d, cy - d, cx + d, cy + d, p); canvas.drawLine(cx + d, cy - d, cx - d, cy + d, p) }
                    2 -> canvas.drawLine(cx - d, cy, cx + d, cy, p)
                    3 -> {
                        canvas.drawLine(cx - d, cy + d, cx - d, cy - d, p)
                        canvas.drawLine(cx - d, cy - d, cx + d, cy - d, p)
                        canvas.drawLine(cx + d, cy - d, cx + d, cy + d, p)
                    }
                }
            }
        }
    }

    private fun lightDot(color: Int, symbolType: Int, onClick: () -> Unit): View = MacLightDot(color, symbolType, onClick)

    private fun glyph(kind: Int, sizeDp: Float, color: Int): UiGlyphView {
        return UiGlyphView(context).apply {
            glyph = kind
            tint = color
            layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER)
        }
    }

    private fun iconBox(icon: View, sizeDp: Float, onClick: () -> Unit): FrameLayout {
        return FrameLayout(context).apply {
            addView(icon)
            background = ReaderTheme.ripple(Color.TRANSPARENT, 7f, context)
            setOnClickListener { onClick() }
        }
    }

    private fun capsuleBg(active: Boolean): android.graphics.drawable.Drawable {
        return if (active) ReaderTheme.bg(ReaderTheme.WHITE, 6f, context = context)
        else ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
    }

    private fun buildCapsuleInner(key: String, label: String, iconKind: Int, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), 0, dp(2f), 0)
            setOnClickListener { onClick() }
        }
        val g = glyph(iconKind, 15f, ReaderTheme.INK_2)
        toolGlyphs[key] = g
        row.addView(g, LinearLayout.LayoutParams(dp(15f), dp(28f)))
        val tv = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ReaderTheme.INK_2)
            setPadding(dp(4f), 0, 0, 0)
        }
        toolLabels.add(tv)
        row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)))
        row.tag = "tool_main_$key"
        toolItems[key] = row
        return row
    }

    private fun buildToolCapsule(key: String, label: String, iconKind: Int, onClick: () -> Unit): View {
        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), 0, dp(8f), 0)
            background = capsuleBg(false)
            setOnClickListener { onClick() }
        }
        val g = glyph(iconKind, 15f, ReaderTheme.INK_2)
        toolGlyphs[key] = g
        box.addView(g, LinearLayout.LayoutParams(dp(15f), dp(28f)))
        val tv = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ReaderTheme.INK_2)
            setPadding(dp(4f), 0, 0, 0)
        }
        toolLabels.add(tv)
        box.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)))
        toolItems[key] = box
        return box
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val compact = w < dp(980f)
        if (compact != compactMode) {
            compactMode = compact
            toolLabels.forEach { it.visibility = if (compact) GONE else VISIBLE }
        }
    }

    fun setDocTitle(title: String, subtitle: String) {
        titleView.text = title
        subtitleView.text = subtitle
    }

    fun setPageIndicator(current1Based: Int, pageCount: Int) {
        pageTv.text = "${current1Based.coerceAtLeast(1)} / ${pageCount.coerceAtLeast(1)}"
    }

    fun setRailOpen(open: Boolean) {
        railBtnIcon.tint = if (open) ReaderTheme.ACCENT else ReaderTheme.INK_2
    }

    fun setNoteRailOpen(open: Boolean) {
        noteRailBtnBox.background = if (open) ReaderTheme.bg(ReaderTheme.ACCENT_SOFT, 8f, context = context)
            else ReaderTheme.ripple(Color.TRANSPARENT, 8f, context)
        noteRailIcon.tint = if (open) ReaderTheme.ACCENT else ReaderTheme.INK_2
    }

    fun setBookmarkActive(active: Boolean) {
        bookmarkIcon.filled = active
        bookmarkIcon.tint = if (active) ReaderTheme.ACCENT else ReaderTheme.INK_2
    }

    fun setFullscreenActive(active: Boolean) {
        fullscreenIcon.glyph = if (active) UiGlyphView.SHRINK else UiGlyphView.EXPAND
        fullscreenIcon.tint = if (active) ReaderTheme.ACCENT else ReaderTheme.INK_2
    }

    fun setToolState(mode: ToolMode, penColor: Int, penWidthPt: Float, hlScale: Float, defaultHlColor: Int) {
        currentMode = mode
        curPenColor = penColor
        curPenWidth = penWidthPt
        curHlScale = hlScale
        curHlColor = defaultHlColor

        fun paint(key: String, active: Boolean, innerOnly: Boolean = false) {
            val v = toolItems[key] ?: return
            val color = if (active) ReaderTheme.ACCENT else ReaderTheme.INK_2
            toolGlyphs[key]?.tint = color
            // 文字在 inner row 中（index 1）或直接在 box 中
            if (v is LinearLayout) {
                for (i in 0 until v.childCount) {
                    val ch = v.getChildAt(i)
                    if (ch is TextView) {
                        ch.setTextColor(color)
                        ch.setTypeface(ch.typeface, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                    }
                }
            }
            if (innerOnly) {
                v.background = ReaderTheme.bg(ReaderTheme.WHITE, 6f, context = context)
            } else {
                v.background = if (active) ReaderTheme.bg(ReaderTheme.WHITE, 6f, context = context)
                    else ReaderTheme.bg(Color.TRANSPARENT, 6f, context = context)
            }
        }

        paint("select", mode == ToolMode.TRANSLATE)
        paint("pen", mode == ToolMode.PEN, innerOnly = true)
        toolItems["pen_group"]?.background = ReaderTheme.bg(if (mode == ToolMode.PEN) ReaderTheme.WHITE else Color.TRANSPARENT, 6f, context = context)
        toolGlyphs["pen_caret"]?.tint = if (mode == ToolMode.PEN) ReaderTheme.ACCENT else ReaderTheme.INK_3

        paint("hl", mode == ToolMode.HIGHLIGHT, innerOnly = true)
        toolItems["hl_group"]?.background = ReaderTheme.bg(if (mode == ToolMode.HIGHLIGHT) ReaderTheme.WHITE else Color.TRANSPARENT, 6f, context = context)
        toolGlyphs["hl_caret"]?.tint = if (mode == ToolMode.HIGHLIGHT) ReaderTheme.ACCENT else ReaderTheme.INK_3

        paint("eraser", mode == ToolMode.ERASER)
        paint("translate", false)
        paint("settings", false)
    }

    // ---------------- 钢笔弹窗 ----------------
    private fun showPenPopup(anchor: View) {
        if (penPopup?.isShowing == true) { penPopup?.dismiss(); return }
        hlPopup?.dismiss()

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(10f))
            background = ReaderTheme.bg(ReaderTheme.WHITE, 12f, ReaderTheme.HAIRLINE, 1f, context)
        }
        val dotsRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dotViews = ArrayList<View>()
        ReaderTheme.PEN_COLORS.forEach { c ->
            val dot = PenColorDot(context, c, c == curPenColor)
            dot.setOnClickListener {
                curPenColor = c
                callback?.onPenColorChanged(c)
                dotViews.forEachIndexed { i, dv -> (dv as? PenColorDot)?.dotActive = ReaderTheme.PEN_COLORS[i] == c }
                setToolState(ToolMode.PEN, c, curPenWidth, curHlScale, curHlColor)
            }
            dotViews.add(dot)
            dotsRow.addView(dot, LinearLayout.LayoutParams(dp(34f), dp(32f)))
        }
        box.addView(dotsRow)

        val widthTv = TextView(context).apply {
            text = String.format(Locale.US, "%.1f", curPenWidth)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_2)
            gravity = Gravity.END
        }
        val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val lbl = TextView(context).apply {
            text = "笔粗"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_3)
        }
        row.addView(lbl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)))
        val sb = SeekBar(context).apply {
            max = 50
            progress = ((curPenWidth - 1f) * 10f).toInt().coerceIn(0, 50)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                    val w = (1f + p * 0.1f)
                    widthTv.text = String.format(Locale.US, "%.1f", w)
                    if (fromUser) {
                        curPenWidth = w
                        callback?.onPenWidthChanged(w)
                        callback?.onPenMode()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { marginStart = dp(8f); marginEnd = dp(6f) })
        row.addView(widthTv, LinearLayout.LayoutParams(dp(32f), dp(32f)))
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32f)).apply { topMargin = dp(6f) })

        val tip = TextView(context).apply {
            text = "笔身双击快速切换橡皮"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ReaderTheme.INK_4)
        }
        box.addView(tip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })

        val pop = PopupWindow(box, dp(214f), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pop.isOutsideTouchable = true
        pop.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        pop.elevation = dp(10f).toFloat()
        penPopup = pop
        pop.showAsDropDown(anchor, -dp(30f), dp(6f))
    }

    private class PenColorDot(context: Context, private val color: Int, var dotActive: Boolean) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            if (dotActive) {
                p.style = Paint.Style.STROKE
                p.color = ReaderTheme.ACCENT
                p.strokeWidth = 3f * resources.displayMetrics.density * 0.6f
                canvas.drawCircle(cx, cy, dp(11f), p)
            }
            p.style = Paint.Style.FILL
            p.color = color
            canvas.drawCircle(cx, cy, dp(7.5f), p)
            p.style = Paint.Style.STROKE
            p.color = 0x22000000
            p.strokeWidth = 1.5f
            canvas.drawCircle(cx, cy, dp(7.5f), p)
        }
        private fun dp(v: Float) = v * resources.displayMetrics.density
    }

    // ---------------- 荧光笔弹窗 ----------------
    private fun showHlPopup(anchor: View) {
        if (hlPopup?.isShowing == true) { hlPopup?.dismiss(); return }
        penPopup?.dismiss()

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(10f))
            background = ReaderTheme.bg(ReaderTheme.WHITE, 12f, ReaderTheme.HAIRLINE, 1f, context)
        }
        val dotsRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val chips = ArrayList<View>()
        ReaderTheme.HL_COLORS.forEach { c ->
            val chipBox = FrameLayout(context)
            val chip = View(context).apply {
                setBackgroundColor(c)
                alpha = 0.78f
            }
            chipBox.addView(chip, FrameLayout.LayoutParams(dp(30f), dp(22f), Gravity.CENTER))
            chipBox.background = if (c == curHlColor) ReaderTheme.bg(Color.TRANSPARENT, 7f, ReaderTheme.ACCENT, 1.5f, context)
                else ReaderTheme.bg(Color.TRANSPARENT, 7f, context = context)
            chipBox.setOnClickListener {
                curHlColor = c
                callback?.onHighlightColorChanged(c)
                chips.forEachIndexed { i, cv ->
                    cv.background = if (ReaderTheme.HL_COLORS[i] == c) ReaderTheme.bg(Color.TRANSPARENT, 7f, ReaderTheme.ACCENT, 1.5f, context)
                    else ReaderTheme.bg(Color.TRANSPARENT, 7f, context = context)
                }
                setToolState(ToolMode.HIGHLIGHT, curPenColor, curPenWidth, curHlScale, curHlColor)
            }
            chips.add(chipBox)
            dotsRow.addView(chipBox, LinearLayout.LayoutParams(dp(42f), dp(32f)))
        }
        box.addView(dotsRow)

        val scaleTv = TextView(context).apply {
            text = String.format(Locale.US, "%.1fx", curHlScale)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_2)
            gravity = Gravity.END
        }
        val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val lbl = TextView(context).apply {
            text = "荧光宽"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_3)
        }
        row.addView(lbl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)))
        val sb = SeekBar(context).apply {
            max = 14
            progress = ((curHlScale - 0.8f) * 10f).toInt().coerceIn(0, 14)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, p: Int, fromUser: Boolean) {
                    val s = ((0.8f + p * 0.1f) * 10f).toInt() / 10f
                    scaleTv.text = String.format(Locale.US, "%.1fx", s)
                    if (fromUser) {
                        curHlScale = s
                        callback?.onHighlightWidthScaleChanged(s)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { marginStart = dp(8f); marginEnd = dp(6f) })
        row.addView(scaleTv, LinearLayout.LayoutParams(dp(36f), dp(32f)))
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32f)).apply { topMargin = dp(6f) })

        val tip = TextView(context).apply {
            text = "划过文字默认用此色，松手也可换色"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ReaderTheme.INK_4)
        }
        box.addView(tip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })

        val pop = PopupWindow(box, dp(226f), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pop.isOutsideTouchable = true
        pop.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        pop.elevation = dp(10f).toFloat()
        hlPopup = pop
        pop.showAsDropDown(anchor, -dp(40f), dp(6f))
    }

    fun dismissPopups() {
        runCatching { penPopup?.dismiss() }
        runCatching { hlPopup?.dismiss() }
    }
}
