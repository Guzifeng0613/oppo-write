package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as RowParams
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.data.LibraryCatalog.Companion.ALL
import com.guzifeng.oppowrite.data.LibraryCatalog.Companion.TRASH
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The full-window library is a distinct destination. The reader stays mounted beneath it. */
internal class LibraryShelf(
    context: Context,
    private val scope: CoroutineScope,
    onImport: () -> Unit,
    onZotero: () -> Unit,
    private val onMaterials: (PdfDocInfo) -> Unit,
    onDemo: () -> Unit,
    private val onOpen: (PdfDocInfo) -> Unit,
    private val onDelete: (PdfDocInfo) -> Unit,
    private val mutate: LibraryWrite,
    private val searchContents: suspend (String) -> Set<String>,
    private val onReference: (PdfDocInfo) -> Unit,
    onSettings: () -> Unit,
    onBackup: () -> Unit,
    onClose: () -> Unit
) : FrameLayout(context) {
    private fun dp(n: Int) = context.px(n)
    private val rail = context.column().apply { frost() }
    private val panel = context.column().apply { frost(); isFocusableInTouchMode = true }
    private val details = context.column().apply { frost() }
    private val infoScroll = ScrollView(context)
    private val list = ListView(context)
    private val search = EditText(context)
    private val title = context.caption("全部文献", 20f, bold = true)
    private val count = context.caption("", 12.5f, Glass.muted)
    private val empty = context.caption("", 15f, Glass.muted)
    private val commands = context.line()
    private val browser = context.line()
    private val close = context.icon(R.drawable.ic_x, "返回阅读", onClose)
    private val chooser = context.icon(R.drawable.ic_panel_left, "切换目录") { chooseFolder() }
    private val create = context.icon(R.drawable.ic_plus, "新建目录") { dialogs.nameFolder(importFolder) }
    private val manage = context.icon(R.drawable.ic_ellipsis, "目录操作") {
        catalog.entries[selected]?.folder?.let(dialogs::manage)
    }
    private val settings = context.icon(R.drawable.ic_settings_2, "文库设置", onSettings)
    private val backup = context.icon(R.drawable.ic_backup, "备份与还原", onBackup)
    private val save = context.icon(R.drawable.ic_save_search, "保存搜索") {
        dialogs.saveFilter(selected, query, tags)
    }
    private val sort = context.icon(R.drawable.ic_sort, "排序") { chooseOrder() }
    private val filters = context.caption("", 13f, Glass.blue)
    private val purge = context.libraryButton("清空回收站", destructive = true) { dialogs.purge(catalog.data.trash) }
    private var catalog = LibraryCatalog.empty()
    private val dialogs = LibraryDialogs(this, { catalog }, mutate)
    private val rows = LibraryRows(::read, ::inspect, dialogs::trash)
    private val tags = linkedSetOf<String>()
    private val folded = mutableSetOf<Long>()
    private var selected = ALL
    private var order = PaperOrder.RECENT
    private var textSearch: Job? = null
    private var textHits = emptySet<String>()
    private val query get() = search.text.toString().trim()
    val importFolder get() = selected.coerceAtLeast(0)
    private var keyboard = 0
    private val tree = makeRail {}

    init {
        visibility = GONE
        isClickable = true
        setBackgroundResource(R.drawable.reader_backdrop)
        ViewCompat.setAccessibilityPaneTitle(this, "文献库")
        addView(rail)
        addView(panel)
        addView(details)
        rail.setPadding(dp(12), dp(10), dp(12), dp(10))
        rail.addView(context.line().apply {
            addView(context.libraryGlyph(R.drawable.ic_library, Glass.blue), RowParams(dp(25), dp(25)).apply {
                marginStart = dp(8); marginEnd = dp(10)
            })
            addView(context.caption("文献库", 21f, bold = true), flexWidth())
        }, MATCH_PARENT, dp(56))
        rail.addView(ScrollView(context).apply { addView(tree) }, flexHeight())
        rail.addView(context.line().apply {
            addView(context.icon(R.drawable.ic_backup, "打开备份与还原", onBackup), dp(42), dp(44))
            addView(context.caption("备份与还原", 14f, Glass.blue), flexWidth())
            setOnClickListener { onBackup() }
        }, MATCH_PARENT, dp(46))
        details.setPadding(dp(16), dp(10), dp(16), dp(12))
        details.addView(context.caption("条目信息", 17f, bold = true), MATCH_PARENT, dp(52))
        details.addView(infoScroll, flexHeight())
        panel.setPadding(dp(14), dp(10), dp(14), dp(10))
        panel.addView(context.line().apply {
            addView(chooser, dp(42), dp(46))
            title.setSingleLine()
            title.ellipsize = TextUtils.TruncateAt.END
            title.setPadding(dp(5), 0, 0, 0)
            addView(title, flexWidth())
            listOf(create, manage, settings, close).forEach { addView(it, dp(42), dp(46)) }
        }, MATCH_PARENT, dp(52))

        val clear = context.icon(R.drawable.ic_x, "清空搜索") { search.text.clear() }.apply { visibility = GONE }
        search.apply {
            hint = "搜索标题、作者、标签、正文或批注"
            textSize = 14f
            setSingleLine()
            setTextColor(Glass.ink)
            setHintTextColor(Glass.muted)
            background = null
            setPadding(dp(12), 0, 0, 0)
            val lens = context.getDrawable(R.drawable.ic_search)?.mutate()
            lens?.setBounds(0, 0, dp(18), dp(18))
            lens?.setTint(Glass.muted)
            setCompoundDrawables(lens, null, null, null)
            compoundDrawablePadding = dp(7)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEARCH) endSearch()
                action == EditorInfo.IME_ACTION_SEARCH
            }
            doAfterTextChanged {
                clear.visibility = if (it.isNullOrEmpty()) GONE else VISIBLE
                beginSearch()
            }
        }
        panel.addView(context.line().apply {
            background = context.surface(0x11345888, 15, Glass.line)
            addView(search, flexWidth())
            addView(clear, dp(42), dp(44))
            addView(save, dp(42), dp(44))
        }, RowParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(5); bottomMargin = dp(10) })
        filters.apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(8), 0)
            background = context.libraryRipple(Glass.soft)
            setOnClickListener { toggleTag("") }
        }
        panel.addView(filters, RowParams(MATCH_PARENT, dp(36)).apply { bottomMargin = dp(8) })
        commands.addView(context.libraryButton("导入 PDF", true) { endSearch(); onImport() }, flexWidth())
        commands.addView(context.libraryButton("导入 Zotero") { endSearch(); onZotero() },
            flexWidth().apply { marginStart = dp(6); weight = 1.3f })
        commands.addView(context.libraryButton("演示论文") { endSearch(); onDemo() },
            flexWidth().apply { marginStart = dp(6) })
        for (index in 0 until commands.childCount) {
            val item = commands.getChildAt(index) as android.widget.TextView
            item.setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        commands.addView(backup, RowParams(dp(44), dp(44)).apply { marginStart = dp(4) })
        panel.addView(commands, MATCH_PARENT, dp(44))
        browser.addView(count, flexWidth())
        browser.addView(sort, dp(44), dp(44))
        browser.addView(purge, dp(108), dp(38))
        browser.setPadding(dp(5), 0, 0, 0)
        panel.addView(browser, MATCH_PARENT, dp(50))
        empty.gravity = Gravity.CENTER
        empty.setPadding(dp(12), dp(34), dp(12), dp(26))
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = dp(7)
        panel.addView(empty, MATCH_PARENT, WRAP_CONTENT)
        list.adapter = rows
        panel.addView(list, flexHeight())
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom -
                insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom).coerceAtLeast(0)
            if (keyboard != ime) { keyboard = ime; requestLayout() }
            insets
        }
        bind(catalog, null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val gap = ReaderSizing.calculate(w, h, resources.displayMetrics.density).gutter
        val wide = w >= dp(650)
        val inspector = w >= dp(1000) && selected != TRASH
        val side = if (wide) (w * .216f).toInt().coerceIn(dp(208), dp(315)) else 0
        val right = if (inspector) (w * .293f).toInt().coerceIn(dp(300), dp(426)) else 0
        rail.visibility = if (wide) VISIBLE else GONE
        details.visibility = if (inspector) VISIBLE else GONE
        chooser.visibility = if (wide) GONE else VISIBLE
        backup.visibility = if (wide) GONE else VISIBLE
        commands.visibility = if (selected != TRASH && (keyboard == 0 || h - keyboard >= dp(315))) VISIBLE else GONE
        fun position(view: View, x: Int, width: Int) {
            val lp = view.layoutParams as LayoutParams
            lp.width = width.coerceAtLeast(0)
            lp.height = (h - keyboard - 2 * gap).coerceAtLeast(0)
            lp.setMargins(x, gap, gap, gap)
        }
        position(rail, gap, side)
        val start = if (wide) side + 2 * gap else gap
        val end = w - gap - right
        position(panel, start, end - start - if (inspector) gap else 0)
        position(details, end, right)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun makeRail(leave: () -> Unit) = LibraryRail(context, folded,
        select = { leave(); select(it) },
        addFolder = { leave(); dialogs.nameFolder(0) },
        applySearch = { saved ->
            leave()
            tags.clear()
            tags.addAll(saved.tags)
            select(saved.folder, keepFilters = true)
            search.setText(saved.query)
        },
        removeSearch = { saved ->
            leave()
            confirmLibraryAction("移除搜索？", "「${saved.name}」将移至回收站，文献不受影响。", "移至回收站", true) {
                mutate { trashSearch(saved) }
            }
        },
        toggleTag = { leave(); toggleTag(it) })

    private fun chooseFolder() {
        val sheet = ReadingPreferences(context, this, "文献库")
        sheet.content(makeRail(sheet::dismiss).apply { bind(catalog, selected, tags) })
        sheet.show()
    }

    private fun chooseOrder() {
        val sheet = ReadingPreferences(context, this, "排序")
        sheet.section("文献列表")
        PaperOrder.entries.forEach { value ->
            sheet.action(value.label, if (value == order) "当前" else "") {
                sheet.dismiss()
                order = value
                filter()
            }
        }
        sheet.show()
    }

    fun bind(library: LibraryCatalog, current: String?, reset: Boolean = false) {
        catalog = library
        if (reset) {
            tags.clear()
            search.text.clear()
            folded.clear()
            selected = ALL
            rows.selected = null
        }
        folded.retainAll(catalog.branchIds)
        tags.removeAll { !catalog.tags.containsKey(it) }
        if (rows.current != current) rows.selected = current
        rows.current = current
        rows.notes = catalog.data.notes
        close.visibility = if (current == null) GONE else VISIBLE
        select(if (selected > 0 && selected !in catalog.entries) ALL else selected, keepFilters = true)
    }

    private fun select(id: Long, keepFilters: Boolean = false) {
        selected = id
        if (!keepFilters) {
            tags.clear()
            search.text.clear()
        }
        title.text = when (id) {
            ALL -> "全部文献"
            TRASH -> "回收站"
            0L -> "未分类"
            else -> catalog.entries[id]?.folder?.name
        }
        title.tooltipText = catalog.entries[id]?.path ?: title.text
        manage.visibility = if (id > 0) VISIBLE else GONE
        create.visibility = if (id == TRASH) GONE else VISIBLE
        create.contentDescription = if (id > 0) "新建子目录" else "新建目录"
        create.tooltipText = create.contentDescription
        sort.visibility = if (id == TRASH) GONE else VISIBLE
        purge.visibility = if (id == TRASH && catalog.data.trash.isNotEmpty()) VISIBLE else GONE
        search.hint = if (id == TRASH) "搜索已删除内容" else "搜索标题、作者、标签、正文或批注"
        tree.bind(catalog, selected, tags)
        beginSearch()
        requestLayout()
    }

    private fun toggleTag(tag: String) {
        val existing = tags.find { it.equals(tag, true) }
        if (tag.isEmpty()) tags.clear() else if (existing != null) tags.remove(existing) else tags.add(tag)
        select(if (selected == TRASH) ALL else selected, keepFilters = true)
    }

    private fun beginSearch() {
        textSearch?.cancel()
        textHits = emptySet()
        val term = query
        filter()
        if (term.isEmpty() || selected == TRASH) return
        textSearch = scope.launch {
            delay(180)
            val hits = try {
                searchContents(term)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, "暂时无法搜索正文", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (query == term && hits.isNotEmpty()) {
                textHits = hits
                filter()
            }
        }
    }

    private fun filter() {
        val term = query
        val trash = selected == TRASH
        rows.docs = if (trash) emptyList() else catalog.search(selected, tags, term, textHits, order)
        rows.trash = if (trash) catalog.data.trash.filter { it.label.contains(term, true) } else emptyList()
        count.text = if (trash) "${rows.count} 项" else "${order.label}   ·   ${rows.count} 篇"
        save.visibility = if (!trash && (term.isNotEmpty() || tags.isNotEmpty())) VISIBLE else GONE
        filters.visibility = if (tags.isEmpty()) GONE else VISIBLE
        filters.text = "清除筛选   ×    " + tags.joinToString("   ·   ") { "#$it" }
        empty.visibility = if (rows.count == 0) VISIBLE else GONE
        empty.text = when {
            trash && term.isEmpty() -> "回收站为空"
            trash -> "没有匹配的回收站项目"
            term.isNotEmpty() || tags.isNotEmpty() -> "没有找到匹配的文献"
            else -> "导入 PDF、Zotero 文库或打开演示论文"
        }
        val choice = rows.docs.firstOrNull { it.docHash == rows.selected } ?: rows.docs.firstOrNull()
        showInspector(choice)
        list.setSelection(0)
    }

    private fun showInspector(doc: PdfDocInfo?) {
        rows.selected = doc?.docHash
        rows.notifyDataSetChanged()
        infoScroll.removeAllViews()
        if (doc == null) {
            infoScroll.addView(context.caption("选择文献后可编辑题录、管理标签和关联其他论文。", 14f, Glass.muted))
        } else infoScroll.addView(inspector(doc) {})
        infoScroll.scrollTo(0, 0)
    }

    private fun inspector(doc: PdfDocInfo, leave: () -> Unit) =
        PaperInspector(context, doc, catalog, dialogs, leave, { read(doc) }, { onDelete(doc) }, { tag ->
            tags.clear()
            tags.add(tag)
            search.text.clear()
            select(ALL, true)
        }, { other ->
            select(ALL)
            inspect(other)
            list.setSelection(rows.docs.indexOf(other) + list.headerViewsCount)
        }, { onReference(doc) }, { onMaterials(doc) })

    private fun inspect(doc: PdfDocInfo) {
        endSearch()
        showInspector(doc)
        if (details.visibility != VISIBLE) {
            val panel = ReadingPreferences(context, this, "条目信息", 500)
            panel.content(inspector(doc, panel::dismiss))
            panel.show()
        }
    }

    private fun read(doc: PdfDocInfo) {
        endSearch()
        when {
            doc.hasPdf -> onOpen(doc)
            (catalog.data.notes[doc.docHash] ?: 0) > 0 || doc.metadata.attachments.isNotEmpty() -> onMaterials(doc)
            else -> inspect(doc)
        }
    }

    fun open() {
        visibility = VISIBLE
        panel.requestFocus()
    }

    private fun endSearch() {
        if (!search.hasFocus()) return
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        panel.requestFocus()
    }

    fun close() {
        textSearch?.cancel()
        endSearch()
        visibility = GONE
    }
}
