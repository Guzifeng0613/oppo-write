package com.guzifeng.oppowrite.data

/**
 * 笔记分类纯逻辑：UI 上只保留「手写」和「富文本」两种格式。
 * - 手写：含手写笔迹（lastFormat==INK 或存在 inkStrokes 且无文字笔记）
 * - 富文本：富文本 HTML、普通文本（旧 TEXT/MARKDOWN 兼容归入富文本展示）、以及纯荧光条目在「全部」下的引用卡
 * 绝不出现「清空」或多余文本格式筛选标签。
 */
object NoteClassifier {

    enum class NoteFilter { ALL, INK, RICH }

    /** 纯文本/Markdown 内容判断（不计高亮引文）。 */
    fun hasTextNote(item: InkIndex): Boolean {
        return item.noteText.isNotBlank() ||
            item.noteMarkdown.isNotBlank() ||
            item.noteRichHtml.replace(Regex("<[^>]+>"), "").trim().isNotBlank()
    }

    /** 有图片批注也视为非纯手写笔记。 */
    fun isHandwriting(item: InkIndex): Boolean {
        if (item.inkStrokes.isEmpty()) return false
        if (item.lastFormat == NoteFormat.INK) return true
        return !hasTextNote(item)
    }

    /** 真正写过富文本/文本内容的笔记（纯荧光标注不算富文本笔记）。 */
    fun hasRichNote(item: InkIndex): Boolean = !isHandwriting(item) && hasTextNote(item)

    fun badgeLabel(item: InkIndex): String = if (isHandwriting(item)) "手写" else "富文本"

    /** 去掉 HTML 标签与转义实体的纯 Kotlin 清洗（可在 JVM 单测中直接验证）。 */
    fun stripHtml(html: String): String {
        return html
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    /** 富文本/文本预览正文（不显示 emoji 前缀，也不显示「手写批注（N笔）」这类机械占位文案）。 */
    fun richPreviewText(item: InkIndex): String {
        val rich = stripHtml(item.noteRichHtml)
        if (rich.isNotBlank()) return rich
        if (item.noteText.isNotBlank()) return item.noteText.trim()
        if (item.noteMarkdown.isNotBlank()) return item.noteMarkdown.trim()
        return ""
    }

    /**
     * 预览卡片过滤：
     * - ALL：全部批注与笔记条目（手写笔记显示手写预览图，富文本显示富文本预览，纯荧光条目显示引用供回溯）
     * - INK：仅手写笔记条目
     * - RICH：仅富文本/文本笔记条目（不含纯荧光无笔记、不含手写）
     * 再叠加页面与标签二级筛选。
     */
    fun filter(
        items: Collection<InkIndex>,
        filter: NoteFilter,
        pageIndex: Int? = null,
        tagId: String? = null,
        tagOf: (InkIndex) -> String? = { null }
    ): List<InkIndex> {
        return items.asSequence()
            .filter { item ->
                when (filter) {
                    NoteFilter.ALL -> true
                    NoteFilter.INK -> isHandwriting(item)
                    NoteFilter.RICH -> hasRichNote(item)
                }
            }
            .filter { pageIndex == null || it.pageIndex == pageIndex }
            .filter { tagId == null || tagOf(it) == tagId }
            .sortedWith(compareBy<InkIndex> { it.pageIndex }.thenBy { it.quads.firstOrNull()?.top ?: 0f })
            .toList()
    }
}
