package com.guzifeng.oppowrite.ui

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.translate.PaperTerms
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.*
import java.io.File

/** Reference information belongs to a paper. No network operation occurs in this editor. */
internal class PaperReferenceEditor(
    private val host: View,
    private val scope: CoroutineScope,
    private val doc: PdfDocInfo,
    private val save: (PaperReference) -> Unit
) {
    private val context get() = host.context

    fun open() {
        val panel = ReadingPreferences(context, host, "本篇翻译参考", 550)
        val before = doc.metadata.reference
        var title = before.title || !before.enabled
        var keywords = (before.keywords || !before.enabled) && doc.metadata[PaperField.KEYWORDS].isNotBlank()
        var summary = (before.abstract || !before.enabled) && doc.metadata[PaperField.ABSTRACT].isNotBlank()
        panel.section("选择要提供的题录")
        panel.toggle("标题", title) { title = it }
        if (doc.metadata[PaperField.KEYWORDS].isNotBlank()) panel.toggle("关键词", keywords) { keywords = it }
        if (doc.metadata[PaperField.ABSTRACT].isNotBlank()) panel.toggle("摘要节选", summary) { summary = it }
        panel.section("本篇术语库")
        var job: Job? = null
        val form = context.column()
        val status = context.caption("匹配自定义术语和内置词表，提取全文高频词。", 13f, Glass.muted)
        val text = form.field("每行一个关键词，或按 原词 = 译词 填写", PaperTerms.format(before.terms),
            "attention = 注意力", multiline = true)
        text.minLines = 3
        val extract = context.libraryButton("一键提取全文术语") {
            if (job?.isActive == true) return@libraryButton
            job = scope.launch {
                status.text = "正在本机读取论文…"
                try {
                    val found = withContext(WorkThreads.io) { extract() }
                    val manual = PaperTerms.parse(text.text.toString())
                    val overrides = manual.keys.map { it.lowercase() }.toSet()
                    val combined = manual + found.filterKeys { it.lowercase() !in overrides }.entries
                        .take(300 - manual.size).associate { it.toPair() }
                    text.setText(PaperTerms.format(combined))
                    status.text = if (found.isEmpty()) "未找到可提取的术语，可手工补充。"
                        else "已读 ${doc.pageCount} 页，找到 ${found.size} 个候选词。可直接编辑或删去不需要的词。"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status.text = "提取失败，请检查 PDF 和术语格式。手工输入已保留。"
                }
            }
        }
        form.addView(extract, 0, LinearLayout.LayoutParams(MATCH_PARENT, context.px(44)).apply { topMargin = context.px(8) })
        form.addView(status, 1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.px(8) })
        panel.content(form)
        panel.section("使用范围")
        panel.statusNote("提取在本机完成。应用后，混元在本机参考所选信息。使用千问 MT 时，所选题录和相关术语随译文请求发送，不上传 PDF 文件。")
        if (before.enabled) panel.action("清除本篇翻译参考") { panel.dismiss(); save(PaperReference()) }
        panel.confirm("应用到翻译") {
            require(job?.isActive != true) { "请等待提取完成" }
            save(PaperReference(title, summary, keywords, PaperTerms.parse(text.text.toString())))
        }
        panel.setOnDismissListener { job?.cancel() }
        panel.show()
    }

    private suspend fun extract(): Map<String, String> {
        val terms = PaperTerms(QwenMtContextStore.getCustomTerms(context))
        val db = IndexDatabase.get(context)
        var pdf: com.guzifeng.oppowrite.pdf.PdfDoc? = null
        try {
            for (p in 0 until doc.pageCount) {
                currentCoroutineContext().ensureActive()
                val text = db.cached(doc.docHash, "text:$p") ?: run {
                    val source = pdf ?: PdfEngine.open(File(doc.filePath), warmPages = 0).also { pdf = it }
                    val value = PdfEngine.pageText(source, p).text
                    synchronized(source.session.textCache) { source.session.textCache.remove(p) }
                    if (value.length <= 300_000) db.cache(doc.docHash, "text:$p", value)
                    value
                }
                terms.accept(text)
            }
        } finally {
            pdf?.let(PdfEngine::closeDoc)
        }
        return terms.suggest()
    }
}
