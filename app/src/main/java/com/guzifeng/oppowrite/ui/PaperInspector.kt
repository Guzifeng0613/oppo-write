package com.guzifeng.oppowrite.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Toast
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.*
import java.text.DateFormat
import java.util.Date

/** One details view shared by the tablet inspector and the compact item sheet. */
internal class PaperInspector(
    context: Context,
    doc: PdfDocInfo,
    catalog: LibraryCatalog,
    dialogs: LibraryDialogs,
    private val leave: () -> Unit,
    read: () -> Unit,
    delete: () -> Unit,
    tag: (String) -> Unit,
    related: (PdfDocInfo) -> Unit,
    reference: () -> Unit,
    materials: () -> Unit
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        val meta = doc.metadata
        addView(context.caption(doc.title, 18f, bold = true).apply {
            setLineSpacing(context.px(2).toFloat(), 1f)
            setTextIsSelectable(true)
        })
        val modified = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(doc.addedAt))
        val media = if (doc.hasPdf) "${doc.pageCount} 页" else meta[PaperField.TYPE].ifBlank { "题录" }
        val notes = catalog.data.notes[doc.docHash] ?: 0
        addView(context.caption("$media   ·   $notes 条笔记与批注   ·   $modified 加入", 12f, Glass.muted)
            .apply { setPadding(0, context.px(6), 0, context.px(14)) })
        addView(context.line().apply {
            addView(context.libraryButton(if (doc.hasPdf) "打开阅读" else "笔记与附件", true) {
                leave()
                if (doc.hasPdf) read() else materials()
            }, flexWidth())
            addView(context.libraryButton("编辑条目") { leave(); dialogs.metadata(doc) },
                flexWidth().apply { marginStart = context.px(8) })
        }, MATCH_PARENT, context.px(43))

        if (doc.hasPdf) action(R.drawable.ic_notebook_pen,
            "笔记与附件  ·  $notes 条  ·  ${meta.attachments.size} 个附件", block = materials)
        val fields = context.column().apply {
            background = context.surface(0xaaffffff.toInt(), 15, Color.WHITE)
            setPadding(context.px(12), context.px(5), context.px(12), context.px(9))
        }
        fun detail(field: PaperField) {
            val value = meta[field]
            if (value.isBlank()) return
            val row = context.line()
            row.addView(context.caption(field.label, 12f, Glass.muted), context.px(64), WRAP_CONTENT)
            row.addView(context.caption(value, 13.5f).apply {
                setTextIsSelectable(true)
            }, flexWidth(WRAP_CONTENT))
            row.setPadding(0, context.px(6), 0, context.px(6))
            fields.addView(row)
        }
        val common = listOf(PaperField.AUTHOR, PaperField.DATE, PaperField.PUBLICATION, PaperField.TYPE,
            PaperField.DOI, PaperField.KEYWORDS)
        common.forEach(::detail)
        if (fields.childCount == 0) fields.addView(context.libraryLabel("暂无题录，可在编辑条目中补充"))
        val rest = meta.fields.keys.filter { it !in common && meta[it].isNotBlank() }
        if (rest.isNotEmpty()) {
            val before = fields.childCount
            rest.forEach(::detail)
            for (i in before until fields.childCount) fields.getChildAt(i).visibility = GONE
            val expand = if (PaperField.ABSTRACT in rest) "摘要与更多信息" else "更多信息"
            fields.addView(context.caption(expand, 13f, Glass.blue, true).apply {
                minimumHeight = context.px(40)
                setOnClickListener {
                    isSelected = !isSelected
                    text = if (isSelected) "收起" else expand
                    for (i in before until fields.childCount - 1) fields.getChildAt(i).visibility = if (isSelected) VISIBLE else GONE
                }
            })
        }
        addView(fields, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.px(14) })

        action(R.drawable.ic_notebook_pen, "复制引用") {
            val clip = ClipData.newPlainText("文献引用", doc.citation())
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            Toast.makeText(context, "引用已复制", Toast.LENGTH_SHORT).show()
        }
        if (doc.hasPdf) action(R.drawable.ic_languages, if (meta.reference.enabled) "翻译参考 · 已启用" else "翻译参考", block = reference)
        action(R.drawable.ic_folder, "所属目录") { dialogs.collections(doc) }
        val paths = doc.collections.mapNotNull { catalog.entries[it]?.path }
        addView(context.caption(paths.joinToString("\n").ifBlank { "未分类" }, 13f, Glass.muted).apply {
            setPadding(context.px(30), 0, 0, context.px(5))
        })
        action(R.drawable.ic_tag, "索引标签") { dialogs.metadata(doc) }
        meta.tags.forEach { label -> link("# $label") { tag(label) } }
        action(R.drawable.ic_link, "关联文献") { dialogs.relations(doc) }
        doc.related.mapNotNull { catalog.documents[it] }.forEach { other -> link(other.title) { related(other) } }
        action(R.drawable.ic_trash, "移至回收站", danger, delete)
    }

    private fun link(label: String, action: () -> Unit) {
        addView(context.caption(label, 13f, Glass.blue).apply {
            setPadding(context.px(12), context.px(8), context.px(10), context.px(8))
            minimumHeight = context.px(38)
            background = context.libraryRipple(Glass.soft, 10)
            setOnClickListener { leave(); action() }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.px(5) })
    }

    private fun action(icon: Int, title: String, color: Int = Glass.ink, block: () -> Unit) {
        addView(context.line().apply {
            background = context.libraryRipple(Color.TRANSPARENT)
            addView(context.libraryGlyph(icon, color), context.px(18), context.px(18))
            addView(context.caption(title, 14f, color, true).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                setPadding(context.px(10), 0, 0, 0)
            }, flexWidth())
            addView(context.libraryGlyph(R.drawable.ic_chevron_right), context.px(16), context.px(16))
            setOnClickListener { leave(); block() }
        }, MATCH_PARENT, context.px(46))
    }
}
