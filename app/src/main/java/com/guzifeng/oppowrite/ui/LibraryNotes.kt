package com.guzifeng.oppowrite.ui

import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.ui.popup.NoteEditor
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Rich notes can be read and edited even when a Zotero item has no PDF attachment. */
internal class LibraryNotes(
    private val host: View, private val scope: CoroutineScope, private val mutate: LibraryWrite,
    private val pickImage: (NoteEditor) -> Unit, private val saveAsset: (String, PaperAttachment) -> Unit
) {
    private val context = host.context
    private var editor: NoteEditor? = null
    private var active: ReadingPreferences? = null

    fun saveDraft() = editor?.saveDraft()
    fun close() {
        editor?.dismissSilently()
        active?.dismiss()
        editor = null
        active = null
    }

    fun open(doc: PdfDocInfo) {
        scope.launch {
            val items = try {
                withContext(WorkThreads.storage) { IndexDatabase.get(context).getIndexes(doc.docHash) }
            } catch (_: android.database.SQLException) {
                Toast.makeText(context, "暂时无法读取笔记", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!doc.hasPdf && items.size == 1 && doc.metadata.attachments.isEmpty()) {
                edit(items.single())
                return@launch
            }
            val panel = ReadingPreferences(context, host, "笔记与附件", 510)
            panel.section(doc.title)
            panel.action("新建富文本笔记") {
                panel.dismiss()
                edit(InkIndex(docHash = doc.docHash, seqNo = 0, pageIndex = 0, quads = emptyList(),
                    quotedText = "条目笔记", lastFormat = NoteFormat.RICH))
            }
            if (doc.metadata.attachments.isNotEmpty()) {
                panel.section("附加文件 · 点击另存")
                for (asset in doc.metadata.attachments) {
                    panel.action(asset.name, asset.type.substringAfter('/').uppercase().take(12)) {
                        saveAsset(doc.docHash, asset)
                    }
                }
            }
            if (items.isNotEmpty()) {
                panel.section("笔记与批注 · " + items.size)
                val list = context.column()
                var shown = 0
                fun more() {
                    val end = minOf(shown + 32, items.size)
                    while (shown < end) {
                        val item = items[shown++]
                        val row = context.line().apply {
                            background = context.libraryRipple(0xcfffffff.toInt(), 12, Glass.line)
                            setPadding(context.px(12), context.px(10), context.px(12), context.px(10))
                        }
                        row.addView(View(context).apply { background = context.surface(item.color, 5) },
                            context.px(9), context.px(36))
                        val text = context.column().apply {
                            setPadding(context.px(12), 0, 0, 0)
                            addView(context.caption(item.quotedText.ifBlank { "条目笔记" }, 14f, bold = true).apply {
                                maxLines = 2
                            })
                            addView(context.caption(if (item.hasAnyNote()) item.notePreview(false)
                                else "荧光标记", 13f, Glass.muted).apply { maxLines = 3 })
                        }
                        row.addView(text, flexWidth(android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                        row.setOnClickListener { panel.dismiss(); edit(item) }
                        list.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2).apply {
                            topMargin = context.px(6)
                        })
                    }
                    if (shown < items.size) list.addView(context.libraryButton("显示更多笔记") {
                        list.removeViewAt(list.childCount - 1)
                        more()
                    }, -1, context.px(46))
                }
                more()
                panel.content(list)
            } else panel.statusNote(if (doc.hasPdf) "尚无笔记或批注" else "此条目未附带可阅读的 PDF，仍可编辑题录和笔记。")
            panel.show()
        }
    }

    private fun edit(item: InkIndex) {
        val panel = ReadingPreferences(context, host, "编辑笔记", 570)
        val box = FrameLayout(context)
        panel.editorContent(box)
        active = panel
        val view = NoteEditor(context, box, object : NoteEditor.Callbacks {
            override fun onSave(index: InkIndex) {
                val copy = index.snapshot()
                if (copy.seqNo == 0 && !copy.hasAnyNote()) return
                mutate {
                    if (getDoc(copy.docHash) != null) {
                        val existing = readableDatabase.rawQuery(
                            "SELECT seq_no FROM ink_index WHERE index_id=? AND index_id NOT IN " +
                                "(SELECT item_id FROM trash WHERE kind='NOTE')", arrayOf(copy.indexId)
                        ).use { if (it.moveToFirst()) it.getInt(0) else null }
                        if (existing != null || copy.seqNo == 0) {
                            upsertIndex(copy.copy(seqNo = existing ?: nextSeqNo(copy.docHash)))
                        }
                    }
                }
            }
            override fun onDelete(index: InkIndex) {
                val copy = index.snapshot()
                mutate {
                    writableDatabase.transaction {
                        if (copy.seqNo != 0) upsertIndex(copy)
                        deleteIndex(copy.indexId)
                    }
                }
            }
            override fun onTranslateText(text: String) = Unit
            override fun onDismissed(index: InkIndex) {
                if (active === panel) {
                    active = null
                    editor = null
                }
                panel.dismiss()
            }
        }, inLibrary = true)
        view.onRequestPickImage = pickImage
        editor = view
        panel.setOnDismissListener { if (view.isShowing()) view.dismiss() }
        panel.show()
        view.show(item)
    }
}
