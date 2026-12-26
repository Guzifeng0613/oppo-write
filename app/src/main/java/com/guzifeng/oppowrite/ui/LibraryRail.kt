package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.LibraryCatalog
import com.guzifeng.oppowrite.data.LibraryCatalog.Companion.ALL
import com.guzifeng.oppowrite.data.LibraryCatalog.Companion.TRASH
import com.guzifeng.oppowrite.data.SavedSearch

/** Both the left column and the narrow-screen chooser use this navigation tree. */
internal class LibraryRail(
    context: Context,
    private val folded: MutableSet<Long>,
    private val select: (Long) -> Unit,
    private val addFolder: () -> Unit,
    private val applySearch: (SavedSearch) -> Unit,
    private val removeSearch: (SavedSearch) -> Unit,
    private val toggleTag: (String) -> Unit
) : LinearLayout(context) {
    init { orientation = VERTICAL }

    private fun dp(n: Int) = context.px(n)
    private fun heading(label: String) = context.line().apply {
        addView(context.caption(label, 12.5f, Glass.muted, true).apply {
            setPadding(dp(9), 0, 0, 0)
        }, flexWidth())
        this@LibraryRail.addView(this, MATCH_PARENT, dp(44))
    }

    private fun entry(icon: Int, label: String, active: Boolean, count: Int? = null,
                      depth: Int = 0, branch: Long? = null, action: () -> Unit): LinearLayout {
        val color = if (active) Glass.blue else Glass.ink
        val row = context.line().apply {
            background = context.libraryRipple(if (active) Glass.soft else Color.TRANSPARENT)
            isSelected = active
            setOnClickListener { action() }
            setPadding(dp(8 + depth.coerceAtMost(6) * 12), 0, dp(6), 0)
            addView(context.libraryGlyph(icon, if (active) Glass.blue else Glass.muted), dp(18), dp(18))
            addView(context.caption(label, 14f, color, active).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(9), 0, dp(4), 0)
            }, flexWidth())
            if (count != null) addView(context.caption(count.toString(), 12f, if (active) color else Glass.muted))
            if (branch != null) addView(context.icon(R.drawable.ic_chevron_right,
                if (branch in folded) "展开$label" else "折叠$label") {
                if (!folded.add(branch)) folded.remove(branch)
                redraw?.invoke()
            }.apply {
                rotation = if (branch in folded) 0f else 90f
                setPadding(dp(9), dp(9), dp(9), dp(9))
            }, dp(34), dp(40))
        }
        addView(row, MATCH_PARENT, dp(43))
        return row
    }

    private var redraw: (() -> Unit)? = null

    fun bind(catalog: LibraryCatalog, selected: Long, tags: Set<String>) {
        redraw = { bind(catalog, selected, tags) }
        removeAllViews()
        entry(R.drawable.ic_library, "全部文献", selected == ALL, catalog.data.documents.size) { select(ALL) }
        entry(R.drawable.ic_book_open_text, "未分类", selected == 0L, catalog.counts[0] ?: 0) { select(0) }
        entry(R.drawable.ic_trash, "回收站", selected == TRASH, catalog.data.trash.size) { select(TRASH) }
        heading("我的目录").addView(context.icon(R.drawable.ic_plus, "新建一级目录", addFolder), dp(42), dp(42))
        val hidden = mutableSetOf<Long>()
        catalog.tree.entries.forEach { (folder, level, path) ->
            val id = folder.id
            if (folder.parent in folded || folder.parent in hidden) hidden.add(id)
            else entry(R.drawable.ic_folder, folder.name, selected == id, catalog.counts[id] ?: 0,
                level, id.takeIf { it in catalog.branchIds }) { select(id) }.tooltipText = path
        }
        if (catalog.tree.entries.isEmpty()) addView(context.caption("新建目录", 14f, Glass.blue).apply {
            gravity = Gravity.CENTER
            background = context.libraryRipple(0x7fffffff)
            setOnClickListener { addFolder() }
        }, MATCH_PARENT, dp(42))
        if (catalog.data.searches.isNotEmpty()) {
            heading("已保存的搜索")
            catalog.data.searches.forEach { search ->
                entry(R.drawable.ic_search, search.name, false) { applySearch(search) }
                    .addView(context.icon(R.drawable.ic_x, "移除搜索${search.name}") { removeSearch(search) }, dp(38), dp(40))
            }
        }
        if (catalog.tags.isNotEmpty()) {
            heading("索引标签").apply {
                if (tags.isNotEmpty()) addView(context.caption("清除", 13f, Glass.blue).apply {
                    gravity = Gravity.CENTER
                    setOnClickListener { toggleTag("") }
                }, dp(48), dp(42))
            }
            catalog.tags.forEach { (tag, count) ->
                entry(R.drawable.ic_tag, tag.substringAfterLast('/'), tags.any { it.equals(tag, true) }, count,
                    tag.count { it == '/' }) { toggleTag(tag) }.tooltipText = tag
            }
        }
    }
}
