package com.guzifeng.oppowrite.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.data.*

internal typealias LibraryWrite = (IndexDatabase.() -> Unit) -> Unit

/** Editors operate on drafts. Only the explicit confirmation writes to the library. */
internal class LibraryDialogs(
    private val host: View,
    private val catalog: () -> LibraryCatalog,
    private val mutate: LibraryWrite
) {
    private val context get() = host.context
    private fun panel(title: String, width: Int = 460) = ReadingPreferences(context, host, title, width)
    private fun edit(change: LibraryEdit) = mutate { changeLibrary(change) }

    fun nameFolder(parentId: Long, folder: Folder? = null) {
        var parent = parentId
        val library = catalog()
        val panel = panel(if (folder == null) "新建目录" else "重命名目录", 430)
        val form = context.column()
        val folderPreview = context.line().apply {
            background = context.surface(Glass.soft, 16)
            setPadding(context.px(16), context.px(14), context.px(16), context.px(14))
            addView(context.libraryGlyph(R.drawable.ic_folder, Glass.blue), context.px(32), context.px(32))
        }
        val location = context.caption("", 13f, Glass.muted)
        val preview = context.caption("", 17f, Glass.ink, true).apply { maxLines = 2 }
        folderPreview.addView(context.column().apply {
            addView(location)
            addView(preview)
        }, flexWidth(WRAP_CONTENT).apply { marginStart = context.px(14) })
        form.addView(folderPreview, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.px(10) })
        val name = form.field("目录名称", folder?.name.orEmpty(), "例如  机器学习")
        fun refresh() {
            location.text = library.entries[parent]?.path ?: "文献库"
            preview.text = name.text.toString().trim().ifBlank { "未命名目录" }
        }
        refresh()
        name.doAfterTextChanged { refresh() }
        if (folder == null) form.addView(context.libraryButton("选择上级目录") {
            chooseParent(null) { parent = it; refresh() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, context.px(44)).apply { topMargin = context.px(12) })
        panel.content(form)
        panel.confirm(if (folder == null) "创建目录" else "保存") {
            val value = name.text.toString().trim()
            require(value.isNotEmpty()) { "请输入目录名称" }
            require(value.length <= 120) { "目录名称最多 120 字" }
            require(library.data.folders.none { it.id != folder?.id && it.parent == parent && it.name.equals(value, true) }) {
                "同级目录名称重复"
            }
            edit(LibraryEdit.Name(folder?.id, parent, value))
        }
        panel.show()
        name.requestFocus()
        name.selectAll()
    }

    private fun chooseParent(exclude: Folder?, select: (Long) -> Unit) {
        val panel = panel("选择上级目录")
        panel.section("存放位置")
        fun add(id: Long, label: String) = panel.action(label) { panel.dismiss(); select(id) }
        add(0, "文献库根目录")
        val blocked = mutableSetOf<Long>()
        exclude?.let { blocked.add(it.id) }
        catalog().tree.entries.forEach {
            if (it.folder.parent in blocked) blocked.add(it.folder.id)
            if (it.folder.id !in blocked) add(it.folder.id, it.path)
        }
        panel.show()
    }

    fun manage(folder: Folder) {
        val panel = panel("目录操作")
        panel.section(catalog().entries.getValue(folder.id).path)
        panel.action("新建子目录") { panel.dismiss(); nameFolder(folder.id) }
        panel.action("重命名") { panel.dismiss(); nameFolder(folder.parent, folder) }
        panel.action("移动目录") {
            panel.dismiss()
            chooseParent(folder) { edit(LibraryEdit.Reparent(folder.id, it)) }
        }
        panel.action("移至回收站") {
            panel.dismiss()
            val parent = catalog().entries[folder.parent]?.path
            val destination = if (parent != null) "其中的文献和子目录将上移至「$parent」。" else
                "子目录将上移至根目录。没有其他归属的文献将放入「未分类」。"
            host.confirmLibraryAction("移除「${folder.name}」？", destination + "文献和批注都会保留。", "移至回收站", true) {
                edit(LibraryEdit.Delete(folder.id, promoteChildren = true))
            }
        }
        panel.show()
    }

    fun metadata(doc: PdfDocInfo) {
        val panel = panel("编辑条目信息", 560)
        val form = context.column()
        val fields = mutableMapOf<PaperField, EditText>()
        fun add(target: LinearLayout, field: PaperField) {
            fields[field] = target.field(field.label, if (field == PaperField.TITLE) doc.title else doc.metadata[field],
                if (field == PaperField.TYPE) "期刊论文、会议论文、图书…" else "", field.multiline)
        }
        val common = PaperField.entries.takeWhile { it != PaperField.ABSTRACT }
        common.forEach { add(form, it) }
        val tags = form.field("索引标签", doc.metadata.tags.joinToString("，"), "多个标签用逗号分隔，如 模型/翻译", true)
        add(form, PaperField.ABSTRACT)
        val extra = context.column().apply { visibility = View.GONE }
        val remaining = PaperField.entries.drop(common.size + 1)
        remaining.forEach { add(extra, it) }
        val show = "更多字段 · 卷期、出版社、网址与引用"
        form.addView(context.caption(show, 14f, Glass.blue, true).apply {
            gravity = Gravity.CENTER
            background = context.libraryRipple(Glass.soft)
            setOnClickListener {
                extra.visibility = if (extra.visibility == View.GONE) View.VISIBLE else View.GONE
                text = if (extra.visibility == View.GONE) show else "收起更多字段"
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, context.px(46)).apply { topMargin = context.px(12) })
        form.addView(extra)
        panel.content(form)
        panel.confirm("保存条目") {
            val values = fields.mapValues { it.value.text.toString().trim() }
            val title = values.getValue(PaperField.TITLE)
            require(title.isNotEmpty()) { "请输入文献标题" }
            val metadata = doc.metadata.copy(fields = (values - PaperField.TITLE).filterValues(String::isNotBlank),
                tags = PaperMetadata.parseTags(tags.text.toString()), extracted = true)
            edit(LibraryEdit.Details(doc.docHash, title, metadata))
        }
        panel.show()
    }

    fun collections(doc: PdfDocInfo) {
        val panel = panel("所属目录")
        val form = context.column()
        val selected = doc.collections.toMutableSet()
        val entries = catalog().tree.entries
        form.addView(context.libraryLabel(if (entries.isEmpty()) "还没有目录，请先新建目录" else
            "可选多个目录。全部取消后移至未分类。"))
        for (entry in entries) {
            val id = entry.folder.id
            form.choice(entry.path, id in selected) { check ->
                if (check) selected.add(id) else selected.remove(id)
            }
        }
        panel.content(form)
        if (entries.isEmpty()) panel.confirm("新建目录") { nameFolder(0) }
        else panel.confirm("保存归属") { edit(LibraryEdit.Collections(doc.docHash, selected.toList())) }
        panel.show()
    }

    fun relations(doc: PdfDocInfo) {
        val panel = panel("关联文献", 520)
        val form = context.column()
        val selected = doc.related.toMutableSet()
        val docs = catalog().data.documents.filter { it.docHash != doc.docHash }
        if (docs.isEmpty()) form.addView(context.libraryLabel("导入其他文献后即可添加双向关联"))
        else {
            val query = form.field("按标题搜索", hint = "查找关联文献")
            val options = context.column()
            fun update(filter: String) {
                options.removeAllViews()
                val matches = docs.filter { it.title.contains(filter, true) }
                matches.take(80).forEach { other ->
                    options.choice(other.title, other.docHash in selected) {
                        if (it) selected.add(other.docHash) else selected.remove(other.docHash)
                    }
                }
                if (matches.size > 80) options.addView(context.libraryLabel("请继续输入标题以缩小范围"))
            }
            form.addView(options, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.px(12) })
            update("")
            query.doAfterTextChanged { update(it.toString()) }
        }
        panel.content(form)
        if (docs.isNotEmpty()) panel.confirm("保存关联") {
            val changes = docs.filter { (it.docHash in selected) != (it.docHash in doc.related) }
            mutate {
                writableDatabase.transaction {
                    changes.forEach { changeLibrary(LibraryEdit.Relate(doc.docHash, it.docHash, it.docHash in selected)) }
                }
            }
        }
        panel.show()
    }

    fun saveFilter(folder: Long, query: String, tags: Set<String>) {
        val panel = panel("保存搜索")
        val form = context.column()
        val title = form.field("搜索名称", hint = "例如  近期精读")
        form.addView(context.libraryLabel(listOf(catalog().entries[folder]?.path ?: if (folder == 0L) "未分类" else "全部文献",
            query, tags.joinToString(" · ")).filter(String::isNotBlank).joinToString("  /  ")))
        panel.content(form)
        panel.confirm("保存搜索") {
            val name = title.text.toString().trim()
            require(name.isNotBlank()) { "请输入搜索名称" }
            require(catalog().data.searches.none { it.name.equals(name, true) }) { "搜索名称重复" }
            mutate { saveSearch(SavedSearch(name, query, tags.toList(), folder)) }
        }
        panel.show()
    }

    fun trash(item: TrashItem) {
        val panel = panel("回收站")
        panel.section(item.kind.label + "  ·  " + item.label)
        panel.action("还原") {
            panel.dismiss()
            mutate { restoreItem(item) }
        }
        panel.action("永久删除") { panel.dismiss(); purge(listOf(item)) }
        panel.show()
    }

    fun purge(items: List<TrashItem>) {
        val label = if (items.size == 1) "永久删除" else "清空回收站"
        host.confirmLibraryAction("$label？", "将删除 ${items.size} 项及其附属内容，无法再从回收站还原。", label, true) {
            mutate { purgeItems(context, items) }
        }
    }
}
