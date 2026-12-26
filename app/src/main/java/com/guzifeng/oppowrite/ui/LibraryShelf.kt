package com.guzifeng.oppowrite.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as RowParams
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.PdfDocInfo
import android.app.AlertDialog
import android.widget.ScrollView
import com.guzifeng.oppowrite.data.Folder
import com.guzifeng.oppowrite.data.FolderTree
import com.guzifeng.oppowrite.data.LibraryEdit

/** Full-window library. Keep the selection when returning from a document. */
internal class LibraryShelf(
    context: Context,
    onImport: () -> Unit,
    onDemo: () -> Unit,
    private val onOpen: (PdfDocInfo) -> Unit,
    private val onDelete: (PdfDocInfo) -> Unit,
    private val onEdit: (LibraryEdit) -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit
) : FrameLayout(context) {
    private val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; frost() }
    private val rail = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; frost() }
    private val treeList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val search = EditText(context)
    private val list = ListView(context)
    private val section = context.caption("全部文献", 20f, bold = true)
    private val total = context.caption("", 13f, Glass.muted)
    private val empty = context.caption("", 15f, Glass.muted)
    private val close = context.icon(R.drawable.ic_x, "返回阅读", onClose)
    private val chooser = context.icon(R.drawable.ic_panel_left, "切换目录") { chooseFolder() }
    private val create = context.icon(R.drawable.ic_plus, "新建目录") { nameFolder(null, importFolder) }
    private val manage = context.icon(R.drawable.ic_ellipsis, "目录操作") { folderMenu() }
    private var documents: List<PdfDocInfo> = emptyList()
    private var results: List<PdfDocInfo> = emptyList()
    private var tree = FolderTree(emptyList())
    private var current: String? = null
    private var selected = -1L
    val importFolder get() = selected.coerceAtLeast(0)
    private var keyboard = 0

    private val rows = object : BaseAdapter() {
        override fun getCount() = results.size
        override fun getItem(position: Int) = results[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? DocumentRow ?: DocumentRow()
            row.bind(getItem(position))
            return row
        }
    }

    private fun px(dp: Int) = context.px(dp)
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun flex() = RowParams(0, MATCH_PARENT, 1f)
    private fun ripple(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) = RippleDrawable(
        ColorStateList.valueOf(0x24215aab), context.surface(fill, radius, border), null
    )

    init {
        visibility = GONE
        isClickable = true
        setBackgroundResource(R.drawable.reader_backdrop)
        addView(rail)
        addView(panel)
        rail.setPadding(px(12), px(14), px(12), px(12))
        panel.setPadding(px(14), px(12), px(14), px(10))
        panel.isFocusableInTouchMode = true
        ViewCompat.setAccessibilityPaneTitle(this, "文献库")
        rail.addView(context.caption("文献库", 24f, bold = true).apply {
            setPadding(px(12), 0, 0, 0)
        }, MATCH_PARENT, px(54))
        rail.addView(ScrollView(context).apply { addView(treeList) }, RowParams(MATCH_PARENT, 0, 1f))
        rail.addView(row().apply {
            addView(context.icon(R.drawable.ic_plus, "新建一级目录") { nameFolder(null, 0) }, px(46), px(46))
            addView(context.caption("新建一级目录", 14f, Glass.blue), flex())
            setOnClickListener { nameFolder(null, 0) }
        }, MATCH_PARENT, px(48))

        panel.addView(row().apply {
            addView(chooser, px(42), px(46))
            section.setSingleLine()
            section.ellipsize = TextUtils.TruncateAt.END
            section.setPadding(px(6), 0, 0, 0)
            addView(section, flex())
            addView(context.icon(R.drawable.ic_settings_2, "阅读设置", onSettings), px(42), px(46))
            addView(create, px(42), px(46))
            addView(manage, px(42), px(46))
            addView(close, px(42), px(46))
        }, MATCH_PARENT, px(52))

        val clear = context.icon(R.drawable.ic_x, "清空搜索") { search.text.clear() }.apply { visibility = GONE }
        search.apply {
            hint = "搜索文献标题"
            textSize = 15f
            setSingleLine()
            setTextColor(Glass.ink)
            setHintTextColor(Glass.muted)
            background = null
            setPadding(px(14), 0, px(4), 0)
            val lens = context.getDrawable(android.R.drawable.ic_menu_search)?.mutate()
            lens?.setBounds(0, 0, px(20), px(20))
            lens?.setTint(Glass.muted)
            setCompoundDrawables(lens, null, null, null)
            compoundDrawablePadding = px(8)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                endSearch()
                results.singleOrNull()?.let(onOpen)
                true
            }
            doAfterTextChanged {
                clear.visibility = if (it.isNullOrEmpty()) GONE else VISIBLE
                filter()
            }
        }
        panel.addView(row().apply {
            background = context.surface(0x11345888, 15, Glass.line)
            addView(search, flex())
            addView(clear, px(48), px(48))
        }, RowParams(MATCH_PARENT, px(48)).apply { topMargin = px(6); bottomMargin = px(12) })

        val header = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun button(label: String, primary: Boolean, action: () -> Unit) =
            context.caption(label, 15f, if (primary) Color.WHITE else Glass.blue, true).apply {
                gravity = Gravity.CENTER
                isFocusable = true
                background = ripple(if (primary) Glass.blue else Glass.soft, 15)
                setOnClickListener { endSearch(); action() }
            }
        header.addView(row().apply {
            addView(button("导入 PDF", true, onImport), flex())
            addView(button("演示论文", false, onDemo), flex().apply { marginStart = px(10) })
        }, MATCH_PARENT, px(48))
        header.addView(row().apply {
            setPadding(px(6), 0, px(6), 0)
            addView(context.caption("最近阅读", 14f, bold = true), flex())
            addView(total)
        }, MATCH_PARENT, px(46))
        empty.gravity = Gravity.CENTER
        empty.setPadding(px(12), px(36), px(12), px(30))
        header.addView(empty, MATCH_PARENT, WRAP_CONTENT)
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = px(8)
        list.addHeaderView(header, null, false)
        list.adapter = rows
        panel.addView(list, RowParams(MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom -
                insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom).coerceAtLeast(0)
            if (keyboard != ime) { keyboard = ime; requestLayout() }
            insets
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val gap = ReaderSizing.calculate(w, h, resources.displayMetrics.density).gutter
        val wide = w >= px(670)
        val side = if (wide) (w * .26f).toInt().coerceIn(px(210), px(360)) else 0
        rail.visibility = if (wide) VISIBLE else GONE
        chooser.visibility = if (wide) GONE else VISIBLE
        fun position(view: View, x: Int, width: Int) {
            val lp = view.layoutParams as LayoutParams
            lp.width = width.coerceAtLeast(0)
            lp.height = (h - keyboard - 2 * gap).coerceAtLeast(0)
            lp.setMargins(x, gap, gap, gap)
        }
        position(rail, gap, side)
        val start = if (wide) side + 2 * gap else gap
        position(panel, start, w - start - gap)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(docs: List<PdfDocInfo>, currentHash: String?, folders: List<Folder>) {
        documents = docs
        current = currentHash
        tree = FolderTree(folders)
        select(if (selected > 0 && folders.none { it.id == selected }) -1 else selected)
        close.visibility = if (current == null) GONE else VISIBLE
    }

    private fun select(id: Long) {
        selected = id
        treeList.removeAllViews()
        fun entry(key: Long, text: String, level: Int = 0) {
            val active = key == selected
            if (active) section.text = text
            treeList.addView(context.caption(text, 15f, if (active) Glass.blue else Glass.ink, active).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                setPadding(px(12 + 14 * level.coerceAtMost(6)), 0, px(6), 0)
                isSelected = active
                background = ripple(if (active) Glass.soft else Color.TRANSPARENT, 14)
                setOnClickListener { select(key) }
            }, MATCH_PARENT, px(48))
        }
        entry(-1, "全部文献")
        entry(0, "未分类")
        treeList.addView(context.caption("我的目录", 13f, Glass.muted, true).apply {
            setPadding(px(12), 0, 0, 0)
        }, MATCH_PARENT, px(46))
        tree.entries.forEach { entry(it.folder.id, it.folder.name, it.level) }
        manage.visibility = if (id > 0) VISIBLE else GONE
        create.contentDescription = if (id > 0) "新建子目录" else "新建目录"
        create.tooltipText = create.contentDescription
        filter()
    }

    private fun chooseFolder(doc: PdfDocInfo? = null) {
        val ids = buildList {
            if (doc == null) add(-1L to "全部文献")
            add(0L to "未分类")
            tree.entries.forEach { add(it.folder.id to it.path) }
        }
        AlertDialog.Builder(context).setTitle(if (doc == null) "选择目录" else "移动到目录")
            .setItems(ids.map { it.second }.toTypedArray()) { _, index ->
                val id = ids[index].first
                if (doc == null) select(id) else onEdit(LibraryEdit.Move(doc.docHash, id))
            }.show()
    }

    private fun nameFolder(folder: Folder?, parent: Long) {
        val field = EditText(context).apply { hint = "目录名称"; setSingleLine(); setText(folder?.name.orEmpty()) }
        AlertDialog.Builder(context)
            .setTitle(if (folder != null) "重命名" else if (parent == 0L) "新建目录" else "新建子目录")
            .setView(field).setPositiveButton("保存") { _, _ ->
                onEdit(LibraryEdit.Name(folder?.id, parent, field.text.toString()))
            }.setNegativeButton("取消", null).show()
    }

    private fun folderMenu() {
        val folder = tree.entries.firstOrNull { it.folder.id == selected }?.folder ?: return
        PopupMenu(context, manage).apply {
            menu.add("重命名").setOnMenuItemClickListener { nameFolder(folder, folder.parent); true }
            menu.add("删除目录").setOnMenuItemClickListener {
                AlertDialog.Builder(context).setTitle("删除「${folder.name}」？")
                    .setMessage("文献和笔记将保留，文献移至上级目录或未分类。")
                    .setPositiveButton("删除") { _, _ -> onEdit(LibraryEdit.Delete(folder.id)) }
                    .setNegativeButton("取消", null).show()
                true
            }
            show()
        }
    }

    private fun filter() {
        val query = search.text.toString().trim()
        results = tree.select(selected, documents).filter { it.title.contains(query, ignoreCase = true) }
        total.text = "${results.size} 篇"
        empty.visibility = if (results.isEmpty()) VISIBLE else GONE
        empty.text = if (query.isEmpty()) "从这里导入 PDF，或打开演示论文" else "没有找到匹配的文献"
        rows.notifyDataSetChanged()
        list.setSelection(0)
    }

    fun open() {
        visibility = VISIBLE
        panel.requestFocus()
        search.text.clear()
    }

    private fun endSearch() {
        if (!search.hasFocus()) return
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        panel.requestFocus()
    }

    fun close() {
        endSearch()
        visibility = GONE
    }

    private inner class DocumentRow : LinearLayout(this@LibraryShelf.context) {
        private val title = context.caption("", 15f, bold = true)
        private val details = context.caption("", 12f, Glass.muted)
        private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
        private lateinit var doc: PdfDocInfo
        private val more = context.icon(R.drawable.ic_ellipsis, "文献操作") { showMenu() }

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(13), px(2), px(13))
            isFocusable = true
            addView(ImageView(context).apply {
                background = context.surface(Color.WHITE, 11, Glass.line)
                setImageResource(R.drawable.ic_book_open_text)
                setPadding(px(9), px(9), px(9), px(9))
                setColorFilter(Glass.blue)
            }, px(40), px(48))
            title.maxLines = 2
            title.ellipsize = TextUtils.TruncateAt.END
            details.setPadding(0, px(4), 0, px(6))
            // System progress bars can add vertical insets larger than this compact track.
            val fill = ClipDrawable(context.surface(Glass.blue, 2), Gravity.START, ClipDrawable.HORIZONTAL)
            bar.progressDrawable = LayerDrawable(arrayOf(context.surface(Glass.line, 2), fill)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            bar.progressTintList = ColorStateList.valueOf(Glass.blue)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(title, MATCH_PARENT, WRAP_CONTENT)
                addView(details, MATCH_PARENT, WRAP_CONTENT)
                addView(bar, MATCH_PARENT, px(4))
            }, RowParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(12) })
            addView(more, px(48), px(48))
            setOnClickListener { onOpen(doc) }
        }

        fun bind(value: PdfDocInfo) {
            doc = value
            val active = doc.docHash == current
            val pages = doc.pageCount.coerceAtLeast(1)
            val page = (doc.lastPage + 1).coerceIn(1, pages)
            background = if (active) ripple(Glass.soft, 17, 0x44246ed9) else ripple(0xc9ffffff.toInt(), 17, Color.WHITE)
            title.text = doc.title
            title.setTextColor(if (active) Glass.blue else Glass.ink)
            details.text = if (active) "正在阅读  ·  $page / $pages 页" else "读至 $page / $pages 页"
            bar.max = pages
            bar.progress = page
            more.contentDescription = "《${doc.title}》的操作"
        }

        private fun showMenu() {
            val selection = doc
            PopupMenu(context, more).apply {
                menu.add("继续阅读").setOnMenuItemClickListener { onOpen(selection); true }
                menu.add("移动到目录").setOnMenuItemClickListener { chooseFolder(selection); true }
                menu.add("删除记录").setOnMenuItemClickListener { onDelete(selection); true }
                show()
            }
        }
    }
}
