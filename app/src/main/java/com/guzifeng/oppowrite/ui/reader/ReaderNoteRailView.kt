package com.guzifeng.oppowrite.ui.reader

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.text.Layout
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.NoteClassifier
import com.guzifeng.oppowrite.data.NoteFormat
import com.guzifeng.oppowrite.data.NoteTag

/**
 * 右侧笔记槽位（简页原型风格）：
 * - 顶头：分段选择器「书写 | 预览 N」+ 右侧 × 关闭；
 * - 书写：二级分段「手写 | 富文本」（只保留这两种格式）。
 *   手写：钢笔/橡皮/分隔线/5 色圆点/撤销 + 笔粗滑条 + 横线纸手写板 + 页码与标签下拉 + 全宽蓝色「保存」；
 *   富文本：B/I/U/H/列表工具条 + 富文本编辑框 + 标签下拉 + 全宽蓝色「保存」；
 * - 预览：一级筛选「全部 | 手写 | 富文本」+ 二级「页面 ▾」「标签 ▾」+ 统计行「共 X 条 / 点击条目定位原文」
 *   + 卡片流（手写卡带手写预览图、富文本卡带富文本预览图，编辑与删除小图标）。不提供批量删除类按钮。
 */
class ReaderNoteRailView(context: android.content.Context) : FrameLayout(context) {

    interface Callback {
        fun onClose()
        /** targetIndexId 为 null 表示新建笔记；非 null 表示修改已有笔记。 */
        fun onSaveNote(
            format: NoteFormat,
            inkStrokes: List<InkStroke>,
            richHtml: String,
            plainText: String,
            tagId: String?,
            targetIndexId: String?
        )
        fun onDeleteNote(item: InkIndex)
        fun onJumpToItem(item: InkIndex)
        fun onOpenLegacyPopup(item: InkIndex) {}
        fun onWidthDrag(newWidthPx: Int, dragging: Boolean)
    }

    var callback: Callback? = null

    private val mainColumn: LinearLayout
    private val resizerBar: View
    private val topSeg: SegmentedControl

    // 书写页
    private val writeBox: LinearLayout
    private val writeSubSeg: SegmentedControl
    private val handwritePanel: LinearLayout
    private val richPanel: LinearLayout

    private val penModeBtn: FrameLayout
    private val penModeGlyph: UiGlyphView
    private val eraserModeBtn: FrameLayout
    private val eraserModeGlyph: UiGlyphView
    private val colorDotsRow: LinearLayout
    private val colorDots = ArrayList<ColorDotView>()
    private val widthValueTv: TextView
    private val padView: SideNotePadView

    private val pageLabelInk: TextView
    private val tagBtnInk: TextView
    private val pageLabelRich: TextView
    private val tagBtnRich: TextView
    private val saveInkBtn: TextView
    private val saveRichBtn: TextView
    private var cancelEditInk: TextView? = null
    private var cancelEditRich: TextView? = null
    private val richEdit: EditText

    // 预览页
    private val previewBox: LinearLayout
    private val filterSeg: SegmentedControl
    private val pageFilterBtn: TextView
    private val tagFilterBtn: TextView
    private val countTv: TextView
    private val previewListColumn: LinearLayout
    private val previewScroll: ScrollView

    private var pageIndex: Int = 0
    private var pageCount: Int = 1
    private var isEraserMode: Boolean = false
    private var selectedPenColor: Int = ReaderTheme.PEN_COLORS[0]
    private var writeTagId: String? = null
    private var tags: List<NoteTag> = emptyList()

    private var editingIndexId: String? = null
    private var savingNote: Boolean = false
    private var lastListSignature: String = ""
    private var previewListDirty: Boolean = false

    private var filterMode: NoteClassifier.NoteFilter = NoteClassifier.NoteFilter.ALL
    private var filterPageIndex: Int? = null
    private var filterTagId: String? = null

    private var allItems: List<InkIndex> = emptyList()
    private var tagLookupFn: (String) -> String? = { null }
    private var tagNameFn: (String?) -> String? = { "" }
    private var selectedCardId: String? = null
    private var highlightCardId: String? = null
    private var lastRenderedTagSig: String = ""

    init {
        setBackgroundColor(ReaderTheme.WHITE)

        // 拖拽把手（叠在左边缘 14dp 热区，左右拖动自由调宽）
        resizerBar = View(context)
        mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ReaderTheme.WHITE)
        }
        super.addView(mainColumn, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setupResizer(resizerBar)

        // ---------- 顶头 ----------
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11f), dp(8f), dp(8f), dp(6f))
        }
        topSeg = SegmentedControl(context).apply {
            setItems(listOf("书写", "预览"))
            setBadge(1, "0")
            onSelected = { idx -> showSubPage(idx == 1) }
        }
        head.addView(topSeg, LinearLayout.LayoutParams(0, dp(31f), 1f))
        val closeIcon = UiGlyphView(context).apply { glyph = UiGlyphView.CLOSE; tint = ReaderTheme.INK_3 }
        val closeBox = FrameLayout(context).apply {
            addView(closeIcon, LayoutParams(dp(16f), dp(16f), Gravity.CENTER))
            background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
            setOnClickListener { callback?.onClose() }
            contentDescription = "收起笔记侧栏"
        }
        head.addView(closeBox, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginStart = dp(4f) })
        mainColumn.addView(head)
        mainColumn.addView(View(context).apply { setBackgroundColor(ReaderTheme.HAIRLINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)))

        // ---------- 书写面板 ----------
        writeBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
        }
        writeSubSeg = SegmentedControl(context).apply {
            setItems(listOf("手写", "富文本"))
            onSelected = { idx ->
                handwritePanel.visibility = if (idx == 0) VISIBLE else GONE
                richPanel.visibility = if (idx == 1) VISIBLE else GONE
            }
        }
        writeBox.addView(writeSubSeg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(31f)).apply {
            marginStart = dp(11f); marginEnd = dp(11f); topMargin = dp(10f); bottomMargin = dp(4f)
        })

        // 手写面板
        handwritePanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(2f), dp(12f), 0)
        }

        val toolsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        penModeGlyph = UiGlyphView(context).apply { glyph = UiGlyphView.PEN; tint = ReaderTheme.ACCENT }
        penModeBtn = toolIconBox(penModeGlyph) { setEraserMode(false) }
        eraserModeGlyph = UiGlyphView(context).apply { glyph = UiGlyphView.ERASER; tint = ReaderTheme.INK_3 }
        eraserModeBtn = toolIconBox(eraserModeGlyph) { setEraserMode(true) }
        toolsRow.addView(penModeBtn, LinearLayout.LayoutParams(dp(34f), dp(32f)))
        toolsRow.addView(eraserModeBtn, LinearLayout.LayoutParams(dp(34f), dp(32f)).apply { marginStart = dp(2f) })
        toolsRow.addView(View(context).apply { setBackgroundColor(ReaderTheme.HAIRLINE_STRONG) }, LinearLayout.LayoutParams(dp(1f), dp(20f)).apply {
            marginStart = dp(8f); marginEnd = dp(8f)
        })

        colorDotsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        ReaderTheme.PEN_COLORS.forEach { c ->
            val dot = ColorDotView(context, c, c == selectedPenColor)
            dot.setOnClickListener {
                selectedPenColor = c
                padView.penColor = c
                setEraserMode(false)
                refreshColorDots()
            }
            colorDots.add(dot)
            colorDotsRow.addView(dot, LinearLayout.LayoutParams(dp(29f), dp(32f)))
        }
        toolsRow.addView(colorDotsRow)
        toolsRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

        val undoGlyph = UiGlyphView(context).apply { glyph = UiGlyphView.UNDO; tint = ReaderTheme.INK_2 }
        val undoBtn = FrameLayout(context).apply {
            addView(undoGlyph, LayoutParams(dp(17f), dp(17f), Gravity.CENTER))
            background = ReaderTheme.ripple(Color.TRANSPARENT, 7f, context)
            setOnClickListener { padView.undo() }
            contentDescription = "撤销上一笔"
        }
        toolsRow.addView(undoBtn, LinearLayout.LayoutParams(dp(32f), dp(32f)))
        handwritePanel.addView(toolsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)))

        // 笔粗滑条
        val widthRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val wl = TextView(context).apply {
            text = "笔粗"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_3)
        }
        widthRow.addView(wl)
        widthValueTv = TextView(context).apply {
            text = "2.6"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ReaderTheme.INK_2)
            gravity = Gravity.END
        }
        val widthSeek = SeekBar(context).apply {
            max = 44 // 0.8 .. 5.2 步进 0.1
            progress = ((2.6f - 0.8f) * 10f).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val w = ((0.8f + progress * 0.1f) * 10f).toInt() / 10f
                    widthValueTv.text = String.format(java.util.Locale.US, "%.1f", w)
                    padView.strokeWidth = w
                    if (fromUser) setEraserMode(false)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        widthRow.addView(widthSeek, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { marginStart = dp(10f); marginEnd = dp(8f) })
        widthRow.addView(widthValueTv, LinearLayout.LayoutParams(dp(30f), dp(32f)))
        handwritePanel.addView(widthRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30f)))

        // 横线纸手写板（弹性占满剩余空间）
        padView = SideNotePadView(context).apply {
            penColor = selectedPenColor
            strokeWidth = 2.6f
        }
        val padWrap = FrameLayout(context).apply {
            background = ReaderTheme.bg(ReaderTheme.WHITE, 10f, ReaderTheme.HAIRLINE_STRONG, 1f, context)
            addView(padView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        handwritePanel.addView(padWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(164f)).apply {
            topMargin = dp(4f); bottomMargin = dp(8f)
        })

        pageLabelInk = TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(ReaderTheme.INK_3) }
        tagBtnInk = makeTagDropdownBtn { writeTagId = it; refreshTagButtons() }
        val ciInk = createCancelEditBtn()
        cancelEditInk = ciInk
        handwritePanel.addView(buildMetaRow(pageLabelInk, tagBtnInk, ciInk))

        saveInkBtn = makeSaveButton { submitHandwriting() }
        handwritePanel.addView(saveInkBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)).apply {
            topMargin = dp(8f); bottomMargin = dp(12f)
        })

        writeBox.addView(handwritePanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 富文本面板
        richPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            setPadding(dp(12f), dp(2f), dp(12f), 0)
        }
        val fmtScroll = android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val fmtRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), 0, dp(4f), 0)
            background = ReaderTheme.bg(ReaderTheme.SEG_BG, 8f, context = context)
        }
        fmtRow.addView(fmtChip("B", true) { applyStyleSpan(StyleSpan(Typeface.BOLD)) })
        fmtRow.addView(fmtChip("I", true) { applyStyleSpan(StyleSpan(Typeface.ITALIC)) })
        fmtRow.addView(fmtChip("U", false) { applyUnderline() })
        fmtRow.addView(fmtChip("H", true) { applyStyleSpan(AbsoluteSizeSpan(18, true)) })
        fmtRow.addView(fmtChip("列表", false) { insertBullet() })
        fmtScroll.addView(fmtRow)
        richPanel.addView(fmtScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36f)))

        richEdit = EditText(context).apply {
            hint = "输入富文本笔记…"
            textSize = 13.5f
            setTextColor(ReaderTheme.INK_1)
            setHintTextColor(ReaderTheme.INK_4)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = ReaderTheme.bg(ReaderTheme.WHITE, 10f, ReaderTheme.HAIRLINE_STRONG, 1f, context)
        }
        richPanel.addView(richEdit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            minimumHeight = dp(140f)
            topMargin = dp(8f); bottomMargin = dp(8f)
        })

        pageLabelRich = TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f); setTextColor(ReaderTheme.INK_3) }
        tagBtnRich = makeTagDropdownBtn { writeTagId = it; refreshTagButtons() }
        val ciRich = createCancelEditBtn()
        cancelEditRich = ciRich
        richPanel.addView(buildMetaRow(pageLabelRich, tagBtnRich, ciRich))

        saveRichBtn = makeSaveButton { submitRichText() }
        richPanel.addView(saveRichBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)).apply {
            topMargin = dp(8f); bottomMargin = dp(12f)
        })
        writeBox.addView(richPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---------- 预览面板 ----------
        previewBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
        }
        filterSeg = SegmentedControl(context).apply {
            setItems(listOf("全部", "手写", "富文本"))
            onSelected = { idx ->
                filterMode = when (idx) {
                    1 -> NoteClassifier.NoteFilter.INK
                    2 -> NoteClassifier.NoteFilter.RICH
                    else -> NoteClassifier.NoteFilter.ALL
                }
                refreshPreviewList()
            }
        }
        previewBox.addView(filterSeg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(31f)).apply {
            marginStart = dp(12f); marginEnd = dp(12f); topMargin = dp(10f); bottomMargin = dp(8f)
        })

        val filterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pageFilterBtn = makeFilterDropdownBtn("全部页面 ▾") { showPageFilterMenu(it) }
        tagFilterBtn = makeFilterDropdownBtn("全部标签 ▾") { showTagFilterMenu(it) }
        filterRow.addView(pageFilterBtn, LinearLayout.LayoutParams(0, dp(32f), 1f))
        filterRow.addView(tagFilterBtn, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { marginStart = dp(8f) })
        previewBox.addView(filterRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32f)).apply {
            marginStart = dp(12f); marginEnd = dp(12f)
        })

        val statRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        countTv = TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(ReaderTheme.INK_3) }
        statRow.addView(countTv, LinearLayout.LayoutParams(0, dp(30f), 1f))
        val tipTv = TextView(context).apply {
            text = "点击条目定位原文页"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ReaderTheme.INK_4)
            gravity = Gravity.END
        }
        statRow.addView(tipTv)
        previewBox.addView(statRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30f)).apply {
            marginStart = dp(12f); marginEnd = dp(12f)
        })

        previewScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        previewListColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11f), dp(2f), dp(11f), dp(20f))
        }
        previewScroll.addView(previewListColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        previewBox.addView(previewScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        mainColumn.addView(writeBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        mainColumn.addView(previewBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setPageContext(0, 1)
        refreshTagButtons()
        refreshColorDots()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupResizer(bar: View) {
        var downRawX = 0f
        var startW = 0
        bar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    startW = this.width.takeIf { it > 0 } ?: dp(316f)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val delta = (downRawX - ev.rawX).toInt()
                    val target = (startW + delta).coerceIn(dp(256f), dp(640f))
                    resizerBar.setBackgroundColor(ReaderTheme.ACCENT)
                    callback?.onWidthDrag(target, true)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    resizerBar.setBackgroundColor(Color.TRANSPARENT)
                    val curW = if (this.width > 0) this.width else (startW + (downRawX - ev.rawX).toInt()).coerceIn(dp(256f), dp(640f))
                    callback?.onWidthDrag(curW, false)
                    parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 保证拖拽把手在最上层且宽 14dp 覆盖左侧边缘
        if (resizerBar.parent == null) {
            super.addView(resizerBar, LayoutParams(dp(14f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        } else {
            bringChildToFront(resizerBar)
        }
    }

    private fun dp(v: Float): Int = ReaderTheme.dp(context, v)

    private class ColorDotView(context: android.content.Context, val dotColor: Int, var dotActive: Boolean) : View(context) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f; val cy = height / 2f
            if (dotActive) {
                p.style = android.graphics.Paint.Style.STROKE
                p.color = ReaderTheme.ACCENT
                p.strokeWidth = 1.8f * resources.displayMetrics.density
                canvas.drawCircle(cx, cy, 11f * resources.displayMetrics.density, p)
            }
            p.style = android.graphics.Paint.Style.FILL
            p.color = dotColor
            canvas.drawCircle(cx, cy, 7.5f * resources.displayMetrics.density, p)
            p.style = android.graphics.Paint.Style.STROKE
            p.color = 0x22000000
            p.strokeWidth = 1f
            canvas.drawCircle(cx, cy, 7.5f * resources.displayMetrics.density, p)
        }
    }

    private fun toolIconBox(glyph: UiGlyphView, onClick: () -> Unit): FrameLayout = FrameLayout(context).apply {
        addView(glyph, LayoutParams(dp(18f), dp(18f), Gravity.CENTER))
        setOnClickListener { onClick() }
    }

    private fun setEraserMode(eraser: Boolean) {
        isEraserMode = eraser
        padView.isEraser = eraser
        penModeGlyph.tint = if (!eraser) ReaderTheme.ACCENT else ReaderTheme.INK_3
        eraserModeGlyph.tint = if (eraser) ReaderTheme.ACCENT else ReaderTheme.INK_3
        penModeBtn.background = if (!eraser) ReaderTheme.bg(ReaderTheme.WHITE, 7f, ReaderTheme.ACCENT, 1.2f, context)
            else ReaderTheme.ripple(ReaderTheme.BADGE_GRAY_BG, 7f, context)
        eraserModeBtn.background = if (eraser) ReaderTheme.bg(ReaderTheme.WHITE, 7f, ReaderTheme.ACCENT, 1.2f, context)
            else ReaderTheme.ripple(ReaderTheme.BADGE_GRAY_BG, 7f, context)
    }

    private fun refreshColorDots() {
        colorDots.forEach { it.dotActive = it.dotColor == selectedPenColor; it.invalidate() }
        setEraserMode(isEraserMode)
    }

    private fun makeTagDropdownBtn(onChanged: (String?) -> Unit): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(ReaderTheme.INK_2)
        gravity = Gravity.CENTER
        setPadding(dp(8f), 0, dp(8f), 0)
        background = ReaderTheme.ripple(ReaderTheme.BADGE_GRAY_BG, 6f, context)
        setOnClickListener { v -> showWriteTagMenu(v, onChanged) }
    }

    private fun refreshTagButtons() {
        val name = writeTagId?.let { id -> tags.firstOrNull { it.id == id }?.name } ?: "无标签"
        tagBtnInk.text = "$name ▾"
        tagBtnRich.text = "$name ▾"
        val label = "记在第 ${pageIndex + 1} 页"
        pageLabelInk.text = label
        pageLabelRich.text = label
    }

    private fun createCancelEditBtn(): TextView {
        val tv = TextView(context).apply {
            text = "取消编辑"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ReaderTheme.ACCENT)
            gravity = Gravity.CENTER
            setPadding(dp(4f), 0, dp(4f), 0)
            visibility = GONE
            setOnClickListener { resetWriteState() }
        }
        return tv
    }

    private fun buildMetaRow(pageTv: TextView, tagBtn: TextView, cancelEditInk: TextView): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pageTv.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        row.addView(pageTv, LinearLayout.LayoutParams(0, dp(32f), 1f))
        row.addView(cancelEditInk, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)).apply { marginEnd = dp(6f) })
        row.addView(tagBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)))
        return row
    }

    private fun makeSaveButton(onClick: () -> Unit): TextView = TextView(context).apply {
        text = "保存"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = ReaderTheme.ripple(ReaderTheme.ACCENT, 8f, context)
        setOnClickListener { onClick() }
    }

    private fun fmtChip(label: String, bold: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ReaderTheme.INK_1)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10f), 0, dp(10f), 0)
        background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
        setOnClickListener { onClick() }
    }

    private fun applyStyleSpan(spanFactory: Any) {
        val start = richEdit.selectionStart
        val end = richEdit.selectionEnd
        if (start < 0 || end <= start) {
            Toast.makeText(context, "先选中文字再设置格式", Toast.LENGTH_SHORT).show()
            return
        }
        val editable = richEdit.text ?: return
        val existing = editable.getSpans(start, end, spanFactory.javaClass)
        for (sp in existing) editable.removeSpan(sp)
        editable.setSpan(spanFactory, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        richEdit.text = SpannableStringBuilder(editable)
        richEdit.setSelection(start, end)
    }

    private fun applyUnderline() {
        val start = richEdit.selectionStart
        val end = richEdit.selectionEnd
        if (start < 0 || end <= start) {
            Toast.makeText(context, "先选中文字再设置格式", Toast.LENGTH_SHORT).show()
            return
        }
        val sp = UnderlineSpan()
        richEdit.text?.setSpan(sp, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun insertBullet() {
        val pos = richEdit.selectionStart.coerceAtLeast(0)
        val text = richEdit.text?.toString() ?: ""
        val lineStart = text.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        richEdit.text?.insert(lineStart, "• ")
    }

    // ==================== 书写与保存 ====================

    private fun setSavingState(active: Boolean) {
        savingNote = active
        saveInkBtn.isEnabled = !active
        saveRichBtn.isEnabled = !active
        saveInkBtn.alpha = if (active) 0.75f else 1f
        saveRichBtn.alpha = if (active) 0.75f else 1f
        val label = if (active) "正在保存…" else if (editingIndexId != null) "保存修改" else "保存"
        saveInkBtn.text = label
        saveRichBtn.text = label
    }

    private fun submitHandwriting() {
        if (savingNote) return
        val strokes = padView.getStrokes()
        if (strokes.isEmpty()) {
            val msg = if (editingIndexId != null) "手写内容已为空，未保存。如需删除这条笔记，请点卡片上的删除按钮。" else "先在上方手写板书写内容再保存"
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val targetId = editingIndexId
        setSavingState(true)
        callback?.onSaveNote(NoteFormat.INK, strokes, "", "", writeTagId, targetId)
    }

    private fun submitRichText() {
        if (savingNote) return
        val plain = richEdit.text?.toString()?.trim() ?: ""
        if (plain.isEmpty()) {
            val msg = if (editingIndexId != null) "笔记内容为空，未保存。如需删除这条笔记，请点卡片上的删除按钮。" else "先输入笔记内容再保存"
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val targetId = editingIndexId
        val html = Html.toHtml(richEdit.text, Html.TO_HTML_PARAGRAPH_LINES_INDIVIDUAL)
        setSavingState(true)
        callback?.onSaveNote(NoteFormat.RICH, emptyList(), html, plain, writeTagId, targetId)
    }

    /** 由外部在持久化成功后调用：重置输入框并跳到预览页高亮刚保存的笔记。 */
    fun onSaveSuccess(savedIndexId: String) {
        setSavingState(false)
        resetWriteState()
        switchToTab(write = false)
        highlightCardId = savedIndexId
        selectedCardId = savedIndexId
        refreshPreviewList(force = true)
        scrollToCard(savedIndexId)
    }

    /** 保存失败：保留用户输入内容不丢失、恢复按钮可用，并弹出明确结果对话框支持一键重试（绝不只依赖 Toast）。 */
    fun onSaveFailure(message: String) {
        setSavingState(false)
        try {
            android.app.AlertDialog.Builder(context)
                .setTitle("保存未完成")
                .setMessage(message)
                .setPositiveButton("重试") { _, _ ->
                    if (writeSubSeg.getSelectedIndex() == 1) submitRichText() else submitHandwriting()
                }
                .setNegativeButton("暂不保存", null)
                .show()
        } catch (_: Throwable) {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun resetWriteState() {
        editingIndexId = null
        padView.clearAll()
        richEdit.setText("")
        writeTagId = null
        refreshTagButtons()
        saveInkBtn.text = "保存"
        saveRichBtn.text = "保存"
        cancelEditInk?.visibility = GONE
        cancelEditRich?.visibility = GONE
    }

    /** 点击预览卡右上编辑图标：把该条笔记内容载入右侧书写页修改。 */
    fun enterEditMode(item: InkIndex, tagId: String?) {
        editingIndexId = item.indexId
        selectedCardId = item.indexId
        writeTagId = tagId
        val isInk = NoteClassifier.isHandwriting(item)
        if (isInk) {
            richEdit.setText("")
            writeSubSeg.setSelectedIndex(0, notify = true)
            padView.setStrokes(item.inkStrokes)
            setEraserMode(false)
        } else {
            padView.clearAll()
            writeSubSeg.setSelectedIndex(1, notify = true)
            val html = item.noteRichHtml
            val spanned = if (html.isNotBlank()) Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT) else SpannableStringBuilder(item.noteText)
            richEdit.setText(spanned)
            richEdit.setSelection(richEdit.text?.length ?: 0)
        }
        refreshTagButtons()
        saveInkBtn.text = "保存修改"
        saveRichBtn.text = "保存修改"
        cancelEditInk?.visibility = VISIBLE
        cancelEditRich?.visibility = VISIBLE
        switchToTab(write = true)
    }

    // ==================== 数据与标签刷新 ====================

    fun setPageContext(page: Int, count: Int) {
        pageIndex = page.coerceAtLeast(0)
        pageCount = count.coerceAtLeast(1)
        val label = "记在第 ${pageIndex + 1} 页"
        pageLabelInk.text = label
        pageLabelRich.text = label
    }

    fun setTags(newTags: List<NoteTag>) {
        tags = newTags
        if (writeTagId != null && tags.none { it.id == writeTagId }) writeTagId = null
        if (filterTagId != null && tags.none { it.id == filterTagId }) filterTagId = null
        refreshTagButtons()
        tagFilterBtn.text = "全部标签 ▾"
        if (filterTagId != null) {
            val nm = tags.firstOrNull { it.id == filterTagId }?.name
            if (!nm.isNullOrBlank()) tagFilterBtn.text = "$nm ▾"
        }
        refreshPreviewList()
    }

    fun submitItems(items: List<InkIndex>, tagLookup: (String) -> String?, tagNameOf: (String?) -> String) {
        allItems = items.toList()
        tagLookupFn = tagLookup
        tagNameFn = { id -> tagNameOf(id) }
        val totalNotes = allItems.size
        topSeg.setBadge(1, totalNotes.toString())
        // 数据签名比对：内容未变化时只更新徽标，绝不 removeAllViews 重建全部卡片（消除书写/划词时主线程卡顿）
        val sigBuilder = StringBuilder()
        for (it in allItems) {
            sigBuilder.append(it.indexId).append(':').append(it.modifiedAt).append(':').append(it.pageIndex)
                .append(':').append(it.lastFormat.key).append(':').append(tagLookup(it.indexId) ?: "").append(',')
        }
        for (t in tags) sigBuilder.append("T:").append(t.id).append(':').append(t.name).append(':').append(t.color)
        val sig = sigBuilder.toString()
        if (sig == lastListSignature) return
        lastListSignature = sig
        if (!isPreviewShowing()) {
            previewListDirty = true
            return
        }
        refreshPreviewList(force = true)
    }

    fun switchToTab(write: Boolean) {
        topSeg.setSelectedIndex(if (write) 0 else 1, notify = false)
        showSubPage(!write)
        if (!write && previewListDirty) refreshPreviewList(force = true)
    }

    fun isPreviewShowing(): Boolean = previewBox.visibility == VISIBLE

    fun selectAndScrollTo(indexId: String) {
        selectedCardId = indexId
        refreshPreviewList()
        scrollToCard(indexId)
    }

    private fun showSubPage(showPreview: Boolean) {
        writeBox.visibility = if (showPreview) GONE else VISIBLE
        previewBox.visibility = if (showPreview) VISIBLE else GONE
        if (showPreview) refreshPreviewList()
    }

    // ==================== 预览卡片流 ====================

    private fun makeFilterDropdownBtn(label: String, onClick: (View) -> Unit): TextView = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(ReaderTheme.INK_2)
        gravity = Gravity.CENTER
        setPadding(dp(6f), 0, dp(6f), 0)
        background = ReaderTheme.bg(ReaderTheme.WHITE, 7f, ReaderTheme.HAIRLINE_STRONG, 1f, context)
        setOnClickListener { onClick(it) }
    }

    private fun showPageFilterMenu(anchor: View) {
        val pages = allItems.map { it.pageIndex }.distinct().sorted()
        val labels = ArrayList<String>()
        val values = ArrayList<Int?>()
        labels.add("全部页面")
        values.add(null)
        pages.forEach { p -> labels.add("第 ${p + 1} 页"); values.add(p) }
        showDropdown(anchor, labels, values.indexOf(filterPageIndex).coerceAtLeast(0)) { idx ->
            filterPageIndex = values[idx]
            pageFilterBtn.text = if (filterPageIndex == null) "全部页面 ▾" else "第 ${filterPageIndex!! + 1} 页 ▾"
            refreshPreviewList()
        }
    }

    private fun showTagFilterMenu(anchor: View) {
        val labels = ArrayList<String>()
        val values = ArrayList<String?>()
        labels.add("全部标签"); values.add(null)
        tags.forEach { t -> labels.add(t.name); values.add(t.id) }
        val curIdx = values.indexOf(filterTagId).coerceAtLeast(0)
        showDropdown(anchor, labels, curIdx) { idx ->
            filterTagId = values[idx]
            tagFilterBtn.text = if (filterTagId == null) "全部标签 ▾" else "${labels[idx]} ▾"
            refreshPreviewList()
        }
    }

    private fun showWriteTagMenu(anchor: View, onChanged: (String?) -> Unit) {
        val labels = ArrayList<String>()
        val values = ArrayList<String?>()
        labels.add("无标签"); values.add(null)
        tags.forEach { t -> labels.add(t.name); values.add(t.id) }
        val curIdx = values.indexOf(writeTagId).coerceAtLeast(0)
        showDropdown(anchor, labels, curIdx) { idx -> onChanged(values[idx]) }
    }

    private fun showDropdown(anchor: View, labels: List<String>, selectedIdx: Int, onPick: (Int) -> Unit) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
            background = ReaderTheme.bg(ReaderTheme.WHITE, 10f, ReaderTheme.HAIRLINE, 1f, context)
        }
        labels.forEachIndexed { i, label ->
            val sel = i == selectedIdx
            val tv = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_1)
                setTypeface(typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), 0, dp(12f), 0)
            }
            box.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34f)))
        }
        val scroll = ScrollView(context).apply { addView(box) }
        val pop = PopupWindow(scroll, dp(164f), minOf(dp(280f), dp((labels.size * 34 + 12).toFloat())), true)
        pop.isOutsideTouchable = true
        pop.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pop.elevation = dp(10f).toFloat()

        // 给每行绑定点击（scroll 内部第一个子 view 即 box）
        for (i in 0 until box.childCount) {
            box.getChildAt(i).setOnClickListener {
                pop.dismiss()
                onPick(i)
            }
        }
        pop.showAsDropDown(anchor, 0, dp(4f))
    }

    private fun currentFilteredItems(): List<InkIndex> {
        return NoteClassifier.filter(allItems, filterMode, filterPageIndex, filterTagId) { item ->
            tagLookupFn(item.indexId)
        }
    }

    private fun refreshPreviewList(force: Boolean = false) {
        if (!force && !isPreviewShowing()) {
            previewListDirty = true
            return
        }
        previewListDirty = false
        previewListColumn.removeAllViews()
        val list = currentFilteredItems()
        countTv.text = "共 ${list.size} 条"
        if (list.isEmpty()) {
            val empty = TextView(context).apply {
                text = if (allItems.isEmpty()) "还没有笔记\n在「书写」页手写或输入富文本，点保存即可添加；\n也可以直接在文档上划荧光、点高亮写笔记。"
                    else "当前筛选条件下没有笔记\n可以切换上方分类或页面筛选查看。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(ReaderTheme.INK_4)
                setLineSpacing(dp(3f).toFloat(), 1f)
                setPadding(dp(6f), dp(14f), dp(6f), dp(14f))
            }
            previewListColumn.addView(empty)
            return
        }

        for (item in list) {
            val isInk = NoteClassifier.isHandwriting(item)
            val isSel = item.indexId == selectedCardId || item.indexId == highlightCardId
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9f), dp(8f), dp(9f), dp(8f))
                background = ReaderTheme.bg(
                    if (isSel) ReaderTheme.SEL_BG else ReaderTheme.CARD_WHITE,
                    10f,
                    if (isSel) ReaderTheme.ACCENT else ReaderTheme.HAIRLINE_STRONG,
                    if (isSel) 1.5f else 1f,
                    context
                )
                setOnClickListener {
                    selectedCardId = item.indexId
                    highlightCardId = null
                    refreshPreviewList()
                    callback?.onJumpToItem(item)
                }
                setOnLongClickListener {
                    callback?.onOpenLegacyPopup(item)
                    true
                }
            }

            val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val pureHighlightRef = !isInk && !NoteClassifier.hasRichNote(item)
            val badge = TextView(context).apply {
                text = if (isInk) "手写" else if (pureHighlightRef) "原文" else "富文本"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(6f), dp(2f), dp(6f), dp(2f))
                setTextColor(if (isInk) ReaderTheme.ACCENT else ReaderTheme.INK_2)
                background = ReaderTheme.bg(if (isInk) ReaderTheme.ACCENT_SOFT else ReaderTheme.BADGE_GRAY_BG, 5f, context = context)
            }
            top.addView(badge)

            val pTv = TextView(context).apply {
                text = "第 ${item.pageIndex + 1} 页"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(ReaderTheme.INK_3)
            }
            top.addView(pTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) })

            val tagId = tagLookupFn(item.indexId)
            val tName = tagNameFn(tagId)
            if (!tName.isNullOrBlank()) {
                val tagTv = TextView(context).apply {
                    text = "#$tName"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    setTextColor(ReaderTheme.ACCENT)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                top.addView(tagTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5f) })
            } else {
                top.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }

            val editGlyph = UiGlyphView(context).apply { glyph = UiGlyphView.EDIT; tint = ReaderTheme.INK_3 }
            val editBtn = FrameLayout(context).apply {
                addView(editGlyph, LayoutParams(dp(14f), dp(14f), Gravity.CENTER))
                background = ReaderTheme.ripple(Color.TRANSPARENT, 5f, context)
                setOnClickListener {
                    enterEditMode(item, tagLookupFn(item.indexId))
                }
                contentDescription = "编辑此笔记"
            }
            top.addView(editBtn, LinearLayout.LayoutParams(dp(26f), dp(26f)))

            val delGlyph = UiGlyphView(context).apply { glyph = UiGlyphView.CLOSE; tint = ReaderTheme.INK_4 }
            val delBtn = FrameLayout(context).apply {
                addView(delGlyph, LayoutParams(dp(13f), dp(13f), Gravity.CENTER))
                background = ReaderTheme.ripple(Color.TRANSPARENT, 5f, context)
                setOnClickListener { callback?.onDeleteNote(item) }
                contentDescription = "删除此笔记"
            }
            top.addView(delBtn, LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginStart = dp(2f) })

            card.addView(top)

            if (isInk) {
                val preview = InkStrokePreviewView(context).apply {
                    strokes = item.inkStrokes
                    innerPaddingDp = 8f
                }
                val previewWrap = FrameLayout(context).apply {
                    background = ReaderTheme.bg(Color.WHITE, 8f, ReaderTheme.HAIRLINE, 1f, context)
                    addView(preview, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                card.addView(previewWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(86f)).apply { topMargin = dp(7f) })

                if (item.quotedText.isNotBlank()) {
                    val quote = TextView(context).apply {
                        text = "“${item.quotedText}”"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        setTextColor(ReaderTheme.INK_4)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    card.addView(quote, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5f) })
                }
            } else {
                val bodyText = NoteClassifier.richPreviewText(item)
                val body = TextView(context).apply {
                    text = if (bodyText.isNotBlank()) bodyText else if (item.quotedText.isNotBlank()) item.quotedText else "点击右上编辑图标补充笔记…"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(if (bodyText.isNotBlank() || item.quotedText.isNotBlank()) ReaderTheme.INK_1 else ReaderTheme.INK_4)
                    maxLines = 5
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setLineSpacing(dp(2.5f).toFloat(), 1f)
                }
                card.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })

                if (item.quotedText.isNotBlank() && bodyText.isNotBlank() && bodyText != item.quotedText) {
                    val quote = TextView(context).apply {
                        text = "“${item.quotedText}”"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTextColor(ReaderTheme.INK_3)
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(7f), dp(4f), dp(7f), dp(4f))
                        background = ReaderTheme.bg(ReaderTheme.BADGE_GRAY_BG, 6f, context = context)
                    }
                    card.addView(quote, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
                }
            }

            previewListColumn.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(9f)
            })
        }
    }

    private fun scrollToCard(indexId: String) {
        previewListColumn.post {
            val targetPos = currentFilteredItems().indexOfFirst { it.indexId == indexId }
            if (targetPos < 0) return@post
            val child = previewListColumn.getChildAt(targetPos) ?: return@post
            previewScroll.smoothScrollTo(0, (child.top - dp(12f)).coerceAtLeast(0))
        }
    }
}
