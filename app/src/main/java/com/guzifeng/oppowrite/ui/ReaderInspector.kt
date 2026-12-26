package com.guzifeng.oppowrite.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.InkIndex

internal class ReaderInspector(
    context: Context,
    private val onOpen: (InkIndex) -> Unit,
    private val onColor: (InkIndex, View) -> Unit,
    private val onTranslate: (String) -> Unit,
    private val translationCallbacks: TranslationPaneCallbacks,
    private val getPage: () -> PdfPageView?,
    private val jump: (Int) -> Unit
) : LinearLayout(context) {
    private val tabs = Segments(context, listOf("笔记", "翻译", "预览")) { showTab(it) }
    private val title = context.caption("批注索引", 17f, bold = true)
    private val count = context.caption("0", 12f, Glass.blue, true)
    private val filter = context.icon(R.drawable.ic_list_filter, "筛选批注") { filterMenu() }
    private val cards = mutableMapOf<String, NoteCard>()
    private val column = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(column)
    }
    val editor = FrameLayout(context)
    var onLeaveEditor: () -> Unit = {}
    private val notes = LinearLayout(context).apply { orientation = VERTICAL }
    private val empty = context.caption("", 14f, Glass.muted).apply {
        gravity = Gravity.CENTER
        setPadding(context.px(10), context.px(54), context.px(10), context.px(12))
        setLineSpacing(context.px(4).toFloat(), 1f)
        val mark = context.getDrawable(R.drawable.ic_notebook_pen)?.mutate()
        mark?.setTint(Glass.blue)
        mark?.setBounds(0, 0, context.px(34), context.px(34))
        setCompoundDrawables(null, mark, null, null)
        compoundDrawablePadding = context.px(18)
    }
    private val filters = listOf("全部批注", "有笔记", "仅高亮")
    private var filterIndex = 0
    private var items: List<InkIndex> = emptyList()
    private var selected: String? = null
    val translation = TranslationPane(context, translationCallbacks)
    private val preview = LinearLayout(context).apply { orientation = VERTICAL }
    private val previewTitle = context.caption("", 15f, bold = true)
    private val previewImage = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = "当前页预览"
    }

    init {
        orientation = VERTICAL
        setPadding(context.px(14), context.px(14), context.px(14), context.px(8))
        addView(tabs, MATCH_PARENT, context.px(44))
        notes.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.px(5), 0, 0, 0)
            addView(title)
            count.background = context.surface(Glass.soft, 12)
            count.gravity = Gravity.CENTER
            count.minWidth = context.px(24)
            addView(count, LayoutParams(WRAP_CONTENT, context.px(24)).apply { marginStart = context.px(8) })
            addView(View(context), LayoutParams(0, 1, 1f))
            addView(filter, context.px(48), context.px(48))
        }, MATCH_PARENT, context.px(62))
        notes.addView(scroll, MATCH_PARENT, MATCH_PARENT)
        preview.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(context.icon(R.drawable.ic_chevron_left, "预览上一页") { jump(-1) }, context.px(48), context.px(48))
            previewTitle.gravity = Gravity.CENTER
            addView(previewTitle, LayoutParams(0, MATCH_PARENT, 1f))
            addView(context.icon(R.drawable.ic_chevron_right, "预览下一页") { jump(1) }, context.px(48), context.px(48))
        }, MATCH_PARENT, context.px(60))
        preview.addView(previewImage, LayoutParams(MATCH_PARENT, 0, 1f))
        for (pane in listOf(notes, editor, translation, preview)) addView(pane, LayoutParams(MATCH_PARENT, 0, 1f))
        showTab(0)
    }

    fun showTab(index: Int) {
        if (index != 0 && editor.childCount > 0) onLeaveEditor()
        if (tabs.selected != index) tabs.select(index)
        notes.visibility = if (index == 0 && editor.childCount == 0) VISIBLE else GONE
        editor.visibility = if (index == 0 && editor.childCount > 0) VISIBLE else GONE
        translation.visibility = if (index == 1) VISIBLE else GONE
        preview.visibility = if (index == 2) VISIBLE else GONE
        if (index == 2) refreshPreview()
    }

    /** A small snapshot only on demand, with the same ink and highlights as the paper. */
    private val drawPreview = Runnable {
        if (visibility != VISIBLE || tabs.selected != 2) return@Runnable
        val page = getPage()
        if (page == null || page.width <= 0 || page.height <= 0) {
            previewImage.setImageDrawable(null)
            previewTitle.text = "未打开文献"
        } else {
            previewTitle.text = "第 ${page.pageIndex + 1} 页"
            val scale = minOf(1f, 1000f / maxOf(page.width, page.height))
            val bmp = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            page.draw(Canvas(bmp).apply { scale(scale, scale) })
            previewImage.setImageBitmap(bmp)
        }
    }

    fun refreshPreview() {
        if (tabs.selected == 2 && visibility == VISIBLE) {
            removeCallbacks(drawPreview)
            postDelayed(drawPreview, 80)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        refreshPreview()
    }

    fun reset() {
        filterIndex = 0
        translation.clear()
        previewImage.setImageDrawable(null)
        removeCallbacks(drawPreview)
        showTab(0)
        scroll.scrollTo(0, 0)
    }

    private fun filterMenu() {
        PopupMenu(context, filter).apply {
            filters.forEachIndexed { i, label -> menu.add(1, i, i, label) }
            menu.setGroupCheckable(1, true, true)
            menu.getItem(filterIndex).isChecked = true
            setOnMenuItemClickListener {
                filterIndex = it.itemId
                bind(items, selected)
                scroll.scrollTo(0, 0)
                true
            }
            show()
        }
    }

    private fun accepts(item: InkIndex) = when (filterIndex) {
        1 -> item.hasAnyNote()
        2 -> !item.hasAnyNote()
        else -> true
    }

    fun bind(all: List<InkIndex>, selectedId: String?) {
        items = all
        selected = selectedId
        val visible = items.filter(::accepts)
        title.text = if (filterIndex == 0) "批注索引" else filters[filterIndex]
        filter.markActive(filterIndex != 0)
        count.text = visible.size.toString()
        val plan = SidebarDiff.plan(cards.keys.toList(), visible.map { it.indexId })
        plan.toRemoveIds.forEach { cards.remove(it) }
        if (visible.isEmpty()) {
            empty.text = when (filterIndex) {
                1 -> "暂无笔记\n轻点高亮，写下想法"
                2 -> "暂无单独的高亮"
                else -> "还没有批注\n划过文字后点选颜色，再轻点高亮写笔记"
            }
            column.removeAllViews()
            column.addView(empty, MATCH_PARENT, WRAP_CONTENT)
            return
        }
        if (plan.needsReorder) column.removeAllViews()
        for (item in visible) {
            val card = cards.getOrPut(item.indexId) { NoteCard() }
            card.bind(item)
            if (plan.needsReorder) column.addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = context.px(10)
            })
        }
        if (plan.needsReorder) {
            val ordered = plan.newOrder.associateWith { cards.getValue(it) }
            cards.clear()
            cards.putAll(ordered)
        }
    }

    fun select(item: InkIndex) {
        if (!accepts(item)) {
            filterIndex = 0
            bind(items, item.indexId)
        }
        selected?.let { cards[it]?.mark(false) }
        selected = item.indexId
        cards[selected]?.let { card ->
            card.mark(true)
            card.post {
                if (card.top < scroll.scrollY || card.bottom > scroll.scrollY + scroll.height)
                    scroll.smoothScrollTo(0, (card.top - context.px(12)).coerceAtLeast(0))
            }
        }
    }

    private inner class NoteCard : LinearLayout(this@ReaderInspector.context) {
        val dot = View(context)
        val meta = context.caption("", 12f, Glass.muted)
        val quote = context.caption("", 14f)
        val summary = context.caption("", 13f, Glass.muted)
        lateinit var item: InkIndex

        init {
            orientation = VERTICAL
            setPadding(context.px(14), context.px(2), context.px(10), context.px(14))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(dot, context.px(11), context.px(11))
                addView(meta, LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = context.px(8) })
                addView(context.icon(R.drawable.ic_ellipsis, "批注操作") { menu() }, context.px(44), context.px(44))
            }, MATCH_PARENT, context.px(44))
            for (label in listOf(quote, summary)) {
                label.maxLines = 3
                label.ellipsize = TextUtils.TruncateAt.END
                label.setLineSpacing(context.px(2).toFloat(), 1f)
                label.setPadding(0, 0, context.px(4), 0)
                addView(label, MATCH_PARENT, WRAP_CONTENT)
            }
            summary.setPadding(0, context.px(9), context.px(4), 0)
            setOnClickListener { onOpen(item) }
        }

        fun mark(active: Boolean) {
            isSelected = active
            background = context.surface(if (active) 0xf5f8fbff.toInt() else 0xaaffffff.toInt(),
                16, if (active) 0xff72a6f4.toInt() else 0xccffffff.toInt())
        }

        fun bind(value: InkIndex) {
            item = value
            mark(selected == value.indexId)
            dot.background = context.surface(item.color, 6)
            val note = item.hasAnyNote()
            val kind = if (note) item.lastFormat.label else "高亮"
            val location = if (item.quads.isEmpty()) "条目笔记" else "第 ${item.pageIndex + 1} 页"
            meta.text = "#${item.seqNo}   ·   $location   ·   $kind"
            quote.text = item.quotedText
            summary.visibility = if (note) VISIBLE else GONE
            if (note) summary.text = item.notePreview(includeIcon = false)
        }

        private fun menu() {
            PopupMenu(context, this).apply {
                listOf("定位并编辑", "更换颜色", "翻译原文").forEachIndexed { id, text -> menu.add(0, id, id, text) }
                setOnMenuItemClickListener {
                    when (it.itemId) {
                        0 -> onOpen(item)
                        1 -> onColor(item, dot)
                        2 -> onTranslate(item.quotedText)
                    }
                    true
                }
                show()
            }
        }
    }
}

data class TranslationPaneCallbacks(
    val selectText: () -> Unit,
    val openSettings: () -> Unit = {},
    val switchEngine: () -> Unit = {},
    val retry: () -> Unit = {}
)

/** Pure label helpers for the Translation pane so JVM tests do not touch Android Views. */
object TranslationBadgeLogic {
    fun engineToggleTarget(currentModeLabel: String): String =
        if (currentModeLabel.contains("Qwen", ignoreCase = true)) "混元本地" else "Qwen-MT"

    fun badgeLabel(engineLabel: String, isStreaming: Boolean): String {
        val clean = engineLabel.ifBlank { "混元本地" }
        return if (isStreaming) "$clean · 翻译中" else clean
    }

    fun headerTitle(engineLabel: String): String {
        val clean = engineLabel.ifBlank { "混元本地" }
        return if (clean.contains("Qwen", ignoreCase = true)) "在线翻译" else "本地翻译"
    }
}

internal class TranslationPane(
    context: Context,
    private val callbacks: TranslationPaneCallbacks
) : ScrollView(context) {
    private val engineBadge = context.caption("本地翻译", 17f, bold = true)
    private val settingsBtn = context.icon(R.drawable.ic_settings_2, "翻译引擎与密钥设置") { callbacks.openSettings() }
    private val source = context.caption("", 14f)
    private val result = context.caption("", 16f)
    private val status = context.caption("", 13f, Glass.blue)
    private val copy = context.caption("复制译文", 14f, Glass.blue, true)
    private val retryBtn = context.caption("重新翻译", 14f, Glass.ink, true)
    private val actionBtn = context.caption("", 14f, Color.WHITE, true)
    private val select = context.caption("划词翻译", 14f, Color.WHITE, true)
    private var currentAction: (() -> Unit)? = null

    init {
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.px(6), context.px(22), context.px(6), context.px(16))
        }
        addView(body)
        body.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(engineBadge, LinearLayout.LayoutParams(0, context.px(44), 1f))
            addView(settingsBtn, context.px(44), context.px(44))
        }, LayoutParams(MATCH_PARENT, context.px(44)))
        listOf(source, status, result, actionBtn, copy, retryBtn, select).forEach { text ->
            text.setLineSpacing(context.px(3).toFloat(), 1f)
            val height = if (text == copy || text == select || text == retryBtn || text == actionBtn) context.px(46) else WRAP_CONTENT
            body.addView(text, LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = context.px(12) })
        }
        engineBadge.gravity = Gravity.CENTER_VERTICAL
        engineBadge.setOnClickListener { callbacks.switchEngine() }
        settingsBtn.setOnClickListener { callbacks.openSettings() }
        source.setTextIsSelectable(true)
        result.setTextIsSelectable(true)
        select.gravity = Gravity.CENTER
        select.background = context.surface(Glass.blue, 16)
        select.setOnClickListener { callbacks.selectText() }
        retryBtn.gravity = Gravity.CENTER
        retryBtn.background = context.surface(Color.WHITE, 16)
        retryBtn.setOnClickListener { callbacks.retry() }
        actionBtn.gravity = Gravity.CENTER
        actionBtn.setTextColor(Glass.blue)
        actionBtn.background = context.surface(Color.WHITE, 16)
        actionBtn.setOnClickListener { currentAction?.invoke() }
        copy.gravity = Gravity.CENTER
        copy.background = context.surface(Color.WHITE, 16)
        copy.setOnClickListener {
            val txt = result.text.toString()
            if (txt.isNotBlank()) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("译文", txt))
                copy.text = "已复制"
                postDelayed({ copy.text = "复制译文" }, 1500)
            }
        }
        clear()
    }

    fun updateEngineBadge(engineLabel: String, isStreaming: Boolean = false) {
        engineBadge.text = TranslationBadgeLogic.headerTitle(engineLabel)
        if (engineLabel.isNotBlank()) {
            status.text = TranslationBadgeLogic.badgeLabel(engineLabel, isStreaming)
            status.visibility = VISIBLE
        }
        engineBadge.contentDescription = "当前引擎 ${engineLabel}，点按选择翻译引擎"
    }

    fun showActionButton(label: String, onClick: () -> Unit) {
        currentAction = onClick
        actionBtn.text = label
        actionBtn.visibility = VISIBLE
    }

    fun hideActionButton() {
        currentAction = null
        actionBtn.visibility = GONE
    }

    fun clear() {
        hideActionButton()
        show("在论文上划过文字，即可在这里查看原文和译文。", "", "")
        retryBtn.visibility = GONE
        copy.text = "复制译文"
    }

    fun show(original: String, translated: String, label: String) {
        hideActionButton()
        retryBtn.visibility = VISIBLE
        if (source.text.toString() != original) {
            scrollTo(0, 0)
            copy.text = "复制译文"
        }
        source.text = original
        result.text = translated
        status.text = label
        copy.visibility = if (translated.isBlank()) GONE else VISIBLE
        result.visibility = copy.visibility
        status.visibility = if (label.isBlank()) GONE else VISIBLE
    }

    /** Show an error state with an optional primary action button (e.g. "填入 API Key"). */
    fun showError(original: String, message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        retryBtn.visibility = VISIBLE
        if (source.text.toString() != original) {
            scrollTo(0, 0)
            copy.text = "复制译文"
        }
        source.text = original
        result.visibility = GONE
        copy.visibility = GONE
        status.text = message
        status.visibility = VISIBLE
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            showActionButton(actionLabel, onAction)
        } else {
            hideActionButton()
        }
    }
}
