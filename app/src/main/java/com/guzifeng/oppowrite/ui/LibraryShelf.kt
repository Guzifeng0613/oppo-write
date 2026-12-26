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

/** A floating library. The activity owns the document lifecycle and delete confirmation. */
internal class LibraryShelf(
    context: Context,
    onImport: () -> Unit,
    onDemo: () -> Unit,
    private val onOpen: (PdfDocInfo) -> Unit,
    private val onDelete: (PdfDocInfo) -> Unit,
    onClose: () -> Unit,
    private val onSettings: () -> Unit = {}
) : FrameLayout(context) {
    private val panel = LinearLayout(context)
    private val search = EditText(context)
    private val list = ListView(context)
    private val section = context.caption("最近阅读", 14f, bold = true)
    private val total = context.caption("", 13f, Glass.muted)
    private val empty = context.caption("", 14f, Glass.muted)
    private var documents: List<PdfDocInfo> = emptyList()
    private var results: List<PdfDocInfo> = emptyList()
    private var current: String? = null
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

    init {
        visibility = GONE
        setBackgroundColor(0x40203551)
        setOnClickListener { onClose() }
        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusableInTouchMode = true
            frost(26, overlay = true)
            setPadding(px(16), px(10), px(16), px(10))
        }
        ViewCompat.setAccessibilityPaneTitle(panel, "文献库")
        addView(panel, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.START))
        panel.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), 0, 0, 0)
            addView(context.caption("文献库", 23f, bold = true), RowParams(0, WRAP_CONTENT, 1f))
            addView(context.icon(R.drawable.ic_settings_2, "阅读设置") { onSettings() }, px(48), px(48))
            addView(context.icon(R.drawable.ic_x, "关闭文献库", onClose), px(48), px(48))
        }, MATCH_PARENT, px(56))

        val clear = context.icon(R.drawable.ic_x, "清空搜索") { search.text.clear() }.apply {
            visibility = GONE
        }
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
                list.setSelection(0)
            }
        }
        panel.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = context.surface(0x11345888, 15, Glass.line)
            addView(search, RowParams(0, MATCH_PARENT, 1f))
            addView(clear, px(48), px(48))
        }, RowParams(MATCH_PARENT, px(48)).apply { topMargin = px(6); bottomMargin = px(12) })

        // Keep actions reachable by scrolling even in a short split-screen window with IME.
        val header = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        header.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                background = ripple(Glass.blue, 15)
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_plus)
                    setColorFilter(Color.WHITE)
                }, px(19), px(19))
                addView(context.caption("导入 PDF", 15f, Color.WHITE, true).apply { setPadding(px(6), 0, 0, 0) })
                isFocusable = true
                setOnClickListener { onImport() }
            }, RowParams(0, MATCH_PARENT, 1.2f))
            addView(context.caption("演示论文", 15f, Glass.blue, true).apply {
                gravity = Gravity.CENTER
                background = ripple(Glass.soft, 15)
                isFocusable = true
                setOnClickListener { onDemo() }
            }, RowParams(0, MATCH_PARENT, 1f).apply { marginStart = px(10) })
        }, MATCH_PARENT, px(48))
        header.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(8), px(4), 0)
            addView(section, RowParams(0, WRAP_CONTENT, 1f))
            addView(total)
        }, MATCH_PARENT, px(50))
        empty.gravity = Gravity.CENTER
        empty.setPadding(px(12), px(30), px(12), px(30))
        header.addView(empty, MATCH_PARENT, WRAP_CONTENT)
        list.apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = px(8)
            isVerticalScrollBarEnabled = false
            addHeaderView(header, null, false)
            adapter = rows
        }
        panel.addView(list, RowParams(MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            val ime = (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom - bottom).coerceAtLeast(0)
            if (keyboard != ime) {
                keyboard = ime
                requestLayout()
            }
            insets
        }
    }

    private fun px(dp: Int) = context.px(dp)

    private fun ripple(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) = RippleDrawable(
        ColorStateList.valueOf(0x24215aab), context.surface(fill, radius, border), null
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val sizes = ReaderSizing.calculate(w, h, resources.displayMetrics.density)
        val gap = sizes.gutter
        val lp = panel.layoutParams as LayoutParams
        lp.width = sizes.shelf
        lp.height = (h - keyboard - 2 * gap).coerceAtLeast(0)
        lp.setMargins(gap, gap, gap, gap)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(docs: List<PdfDocInfo>, currentHash: String?) {
        documents = docs
        current = currentHash
        filter()
    }

    private fun filter() {
        val query = search.text.toString().trim()
        results = if (query.isEmpty()) documents else documents.filter { it.title.contains(query, ignoreCase = true) }
        section.text = if (query.isEmpty()) "最近阅读" else "搜索结果"
        total.text = "${results.size} 篇"
        empty.visibility = if (results.isEmpty()) VISIBLE else GONE
        empty.text = if (query.isEmpty()) "导入第一篇 PDF，开始阅读" else "没有找到匹配的文献"
        rows.notifyDataSetChanged()
    }

    fun open() {
        animate().cancel()
        panel.animate().cancel()
        visibility = VISIBLE
        panel.requestFocus()
        search.text.clear()
        list.setSelection(0)
        alpha = 0f
        panel.translationX = -px(30).toFloat()
        animate().alpha(1f).setDuration(160).start()
        panel.animate().translationX(0f).setDuration(210).start()
    }

    private fun endSearch() {
        if (!search.hasFocus()) return
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        panel.requestFocus()
    }

    fun close() {
        if (visibility != VISIBLE) return
        endSearch()
        panel.animate().translationX(-px(24).toFloat()).setDuration(140).start()
        animate().alpha(0f).setDuration(140).withEndAction { visibility = GONE }.start()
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
                orientation = VERTICAL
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
                menu.add("删除记录").setOnMenuItemClickListener { onDelete(selection); true }
                show()
            }
        }
    }
}
