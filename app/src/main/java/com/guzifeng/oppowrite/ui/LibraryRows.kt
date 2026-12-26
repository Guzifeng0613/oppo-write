package com.guzifeng.oppowrite.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.LinearLayout
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.*
import java.text.DateFormat
import java.util.Date

internal class LibraryRows(
    private val read: (PdfDocInfo) -> Unit,
    private val inspect: (PdfDocInfo) -> Unit,
    private val recover: (TrashItem) -> Unit
) : BaseAdapter() {
    var docs = emptyList<PdfDocInfo>()
    var trash = emptyList<TrashItem>()
    var notes = emptyMap<String, Int>()
    var selected: String? = null
    var current: String? = null
    private val format = DateFormat.getDateInstance(DateFormat.MEDIUM)

    override fun getCount() = docs.size + trash.size
    override fun getItem(position: Int): Any = if (docs.isEmpty()) trash[position] else docs[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView as? Row ?: Row(parent.context)
        if (docs.isNotEmpty()) row.paper(docs[position]) else row.deleted(trash[position])
        return row
    }

    private inner class Row(context: Context) : LinearLayout(context) {
        private fun dp(n: Int) = context.px(n)
        private val icon = context.libraryGlyph(R.drawable.ic_book_open_text, Glass.blue)
        private val title = context.caption("", 15.5f, bold = true)
        private val byline = context.caption("", 13f, Glass.muted)
        private val detail = context.caption("", 12f, Glass.muted)
        private val more = context.icon(R.drawable.ic_info, "条目信息") {}

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(3), dp(12))
            icon.background = context.surface(0xeaffffff.toInt(), 11, Glass.line)
            icon.setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(icon, dp(38), dp(48))
            addView(context.column().apply {
                title.maxLines = 2
                title.ellipsize = TextUtils.TruncateAt.END
                addView(title, MATCH_PARENT, WRAP_CONTENT)
                for (label in listOf(byline, detail)) {
                    label.setSingleLine()
                    label.ellipsize = TextUtils.TruncateAt.END
                    label.setPadding(0, dp(4), 0, 0)
                    addView(label, MATCH_PARENT, WRAP_CONTENT)
                }
            }, flexWidth(WRAP_CONTENT).apply { marginStart = dp(10) })
            addView(more, dp(44), dp(48))
        }

        private fun style(active: Boolean) {
            background = if (active) context.libraryRipple(Glass.soft, 16, 0x55246ed9)
                else context.libraryRipple(0xd9ffffff.toInt(), 16, 0xeaffffff.toInt())
            isSelected = active
            title.setTextColor(if (active) Glass.blue else Glass.ink)
        }

        fun paper(doc: PdfDocInfo) {
            val hash = doc.docHash
            style(hash == selected)
            icon.setImageResource(if (doc.hasPdf) R.drawable.ic_book_open_text else R.drawable.ic_notebook_pen)
            title.text = doc.title
            val meta = doc.metadata
            byline.text = listOf(meta[PaperField.AUTHOR], meta[PaperField.DATE], meta[PaperField.PUBLICATION])
                .filter(String::isNotBlank).joinToString("  ·  ")
            byline.visibility = if (byline.text.isNotEmpty()) VISIBLE else GONE
            val page = (doc.lastPage + 1).coerceIn(1, doc.pageCount.coerceAtLeast(1))
            val status = if (hash == current) "正在阅读  ·  " else ""
            val tag = meta.tags.firstOrNull()?.let { "  ·  #$it" }.orEmpty()
            val location = if (doc.hasPdf) "$status$page / ${doc.pageCount} 页" else meta[PaperField.TYPE].ifBlank { "题录" }
            val noun = if (doc.hasPdf) "批注" else "笔记"
            detail.text = "$location  ·  ${notes[hash] ?: 0} 条$noun$tag"
            more.contentDescription = "《${doc.title}》的条目信息"
            more.tooltipText = "条目信息"
            more.setOnClickListener { inspect(doc) }
            setOnClickListener { read(doc) }
            setOnLongClickListener { inspect(doc); true }
        }

        fun deleted(item: TrashItem) {
            style(false)
            icon.setImageResource(R.drawable.ic_trash)
            title.text = item.label
            byline.visibility = GONE
            detail.text = "${item.kind.label}  ·  ${format.format(Date(item.deletedAt))} 删除"
            more.contentDescription = "还原或永久删除"
            more.tooltipText = more.contentDescription
            more.setOnClickListener { recover(item) }
            setOnClickListener { recover(item) }
            setOnLongClickListener(null)
            isLongClickable = false
        }
    }
}
