package com.guzifeng.oppowrite.data

import android.graphics.PointF
import android.graphics.RectF
import java.util.UUID

/** 工具模式：荧光划词 / 圆珠笔手写 / 橡皮擦 / 划词翻译 */
enum class ToolMode { HIGHLIGHT, PEN, ERASER, TRANSLATE }

/** 批注格式：纯文本 / 富文本 / Markdown / 图片 / 手写笔迹 */
enum class NoteFormat(val key: String, val label: String) {
    TEXT("TEXT", "文本"),
    RICH("RICH", "富文本"),
    MARKDOWN("MARKDOWN", "Markdown"),
    IMAGE("IMAGE", "图片"),
    INK("INK", "手写");

    companion object {
        fun fromKey(k: String): NoteFormat = entries.firstOrNull { it.key == k } ?: TEXT
    }
}

/** 单个字符框：页面左上原点坐标，单位 pt。index 为该页字符流中的字符下标（0 起）。 */
data class CharBox(
    val index: Int,
    val ch: Char,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/** 一页 PDF 的文本层模型（坐标已统一为左上原点 pt）。 */
class PageTextModel(
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val chars: List<CharBox>,
    val text: String,
    val textHash: String = Integer.toHexString(text.hashCode())
) {
    /** 提取 [fromInclusive, toExclusive) 区间的原文文本（已规范化空白）。 */
    fun textOfRange(fromInclusive: Int, toExclusive: Int): String {
        val s = fromInclusive.coerceIn(0, chars.size)
        val e = toExclusive.coerceIn(s, chars.size)
        if (s >= e) return ""
        return chars.subList(s, e).joinToString("") { it.ch.toString() }.replace(Regex("\\s+"), " ").trim()
    }

    /** 把字符下标区间 [fromInclusive, toExclusive) 按视觉行合并成紧凑的 RectF 列表（左上原点 pt）。 */
    fun quadsForRange(fromInclusive: Int, toExclusive: Int): List<RectF> {
        val s = fromInclusive.coerceIn(0, chars.size)
        val e = toExclusive.coerceIn(s, chars.size)
        if (s >= e) return emptyList()
        val boxes = ArrayList<FloatArray>(e - s)
        for (i in s until e) {
            val c = chars[i]
            if (c.right > c.left && c.bottom > c.top) boxes.add(floatArrayOf(c.left, c.top, c.right, c.bottom))
        }
        return mergeLineBoxesPt(boxes, bridgeSelectedGaps = true)
    }

    companion object {
        /**
         * 纯数值行合并核心（便于 JVM 单测）：输入若干 [l, t, r, b]，输出按行合并后的 [l, t, r, b]。
         * 排序使用严格全序（centerY -> left），严禁两两阈值条件比较（非传递会导致 TimSort 乱序或抛异常，进而跳过字母）。
         * bridgeSelectedGaps=true 时，同一视觉行内被选中的字符之间桥接合并成整条高亮带（不挖洞跳过 a 等窄字）。
         */
        fun mergeLineBoxesPt(boxes: List<FloatArray>, bridgeSelectedGaps: Boolean = false): List<RectF> {
            if (boxes.isEmpty()) return emptyList()
            val byY = boxes.sortedWith(compareBy({ (it[1] + it[3]) * 0.5f }, { it[0] }))
            val rows = ArrayList<MutableList<FloatArray>>()
            val rowMeanY = ArrayList<Float>()
            val rowAvgH = ArrayList<Float>()
            for (b in byY) {
                val cy = (b[1] + b[3]) * 0.5f
                val h = (b[3] - b[1]).coerceAtLeast(1f)
                var target = -1
                for (rIdx in rows.indices.reversed()) {
                    val tol = maxOf(rowAvgH[rIdx] * 0.6f, h * 0.6f, 3f)
                    if (Math.abs(cy - rowMeanY[rIdx]) <= tol) { target = rIdx; break }
                    if (cy - rowMeanY[rIdx] > tol + 12f) break
                }
                if (target >= 0) {
                    val list = rows[target]
                    list.add(b)
                    val n = list.size
                    rowMeanY[target] = (rowMeanY[target] * (n - 1) + cy) / n
                    rowAvgH[target] = (rowAvgH[target] * (n - 1) + h) / n
                } else {
                    rows.add(arrayListOf(b))
                    rowMeanY.add(cy)
                    rowAvgH.add(h)
                }
            }

            val out = ArrayList<FloatArray>()
            for (rIdx in rows.indices.sortedBy { rowMeanY[it] }) {
                val row = rows[rIdx].sortedWith(compareBy({ it[0] }, { it[1] }))
                val avgH = rowAvgH[rIdx].coerceAtLeast(1f)
                val maxGap = if (bridgeSelectedGaps) avgH * 3.5f else avgH * 0.9f
                for (b in row) {
                    val cur = out.lastOrNull()
                    if (cur != null) {
                        val hOverlap = minOf(cur[3], b[3]) - maxOf(cur[1], b[1])
                        val minH = minOf(cur[3] - cur[1], b[3] - b[1]).coerceAtLeast(0.5f)
                        val gap = b[0] - cur[2]
                        if (hOverlap >= minH * 0.35f && gap <= maxGap && gap > -avgH * 2f) {
                            cur[0] = minOf(cur[0], b[0])
                            cur[1] = minOf(cur[1], b[1])
                            cur[2] = maxOf(cur[2], b[2])
                            cur[3] = maxOf(cur[3], b[3])
                            continue
                        }
                    }
                    out.add(b.copyOf())
                }
            }
            return out.map { RectF(it[0], it[1], it[2], it[3]) }
        }
    }
}

/** 手写笔画：points 单位取决于 isNormalized（false=页面 pt 坐标；true=相对画布宽高的 0..1 归一化坐标）。 */
data class InkStroke(
    val color: Int,
    val widthPt: Float,
    val points: MutableList<PointF>,
    val isNormalized: Boolean = false,
    /** 归一化笔迹书写时的画布宽高比（w/h）；0f 表示旧数据未记录，用于等比缩放防止拉伸变形 */
    val refAspect: Float = 0f
) {
    fun copyDeep(): InkStroke = InkStroke(color, widthPt, points.map { PointF(it.x, it.y) }.toMutableList(), isNormalized, refAspect)
}

/** 荧光索引（一条划词高亮及其多格式批注）。 */
data class InkIndex(
    val indexId: String = UUID.randomUUID().toString(),
    val docHash: String,
    val seqNo: Int,
    val pageIndex: Int,
    var color: Int = HighlightColors.yellow,
    var quads: List<RectF>,
    var charStart: Int = 0,
    var charEnd: Int = 0,
    var textHash: String = "",
    var quotedText: String = "",
    var prefix: String = "",
    var suffix: String = "",
    var noteText: String = "",
    var noteRichHtml: String = "",
    var noteMarkdown: String = "",
    var imagePaths: MutableList<String> = mutableListOf(),
    var inkStrokes: MutableList<InkStroke> = mutableListOf(),
    var lastFormat: NoteFormat = NoteFormat.TEXT,
    var modifiedAt: Long = System.currentTimeMillis()
) {
    fun snapshot() = copy(
        imagePaths = imagePaths.toMutableList(),
        inkStrokes = inkStrokes.map { it.copyDeep() }.toMutableList(),
        quads = quads.map { RectF(it) }
    )

    /** 只有写过任意笔记内容才返回 true —— 用于决定是否在高亮旁绘制小笔图标！ */
    fun hasAnyNote(): Boolean {
        return noteText.isNotBlank() ||
            noteRichHtml.replace(Regex("<[^>]+>"), "").isNotBlank() ||
            noteMarkdown.isNotBlank() ||
            imagePaths.isNotEmpty() ||
            inkStrokes.isNotEmpty()
    }

    /** Html.toHtml encodes CJK characters as numeric character references. */
    fun richText(): String {
        if (noteRichHtml.isBlank()) return ""
        return android.text.Html.fromHtml(noteRichHtml, android.text.Html.FROM_HTML_MODE_COMPACT)
            ?.toString()?.trim() ?: noteRichHtml.replace(Regex("<[^>]+>"), "").trim()
    }

    /** 右侧索引栏显示的批注摘要。 */
    fun notePreview(includeIcon: Boolean = true): String {
        val stripRich = richText()
        val candidates = listOf(
            lastFormat to when (lastFormat) {
                NoteFormat.TEXT -> noteText.trim()
                NoteFormat.RICH -> stripRich
                NoteFormat.MARKDOWN -> noteMarkdown.trim()
                NoteFormat.IMAGE -> if (imagePaths.isNotEmpty()) "图片批注（${imagePaths.size} 张）" else ""
                NoteFormat.INK -> if (inkStrokes.isNotEmpty()) "手写批注（${inkStrokes.size} 笔）" else ""
            },
            NoteFormat.TEXT to noteText.trim(),
            NoteFormat.RICH to stripRich,
            NoteFormat.MARKDOWN to noteMarkdown.trim(),
            NoteFormat.IMAGE to (if (imagePaths.isNotEmpty()) "图片批注（${imagePaths.size} 张）" else ""),
            NoteFormat.INK to (if (inkStrokes.isNotEmpty()) "手写批注（${inkStrokes.size} 笔）" else "")
        )
        val best = candidates.firstOrNull { it.second.isNotBlank() } ?: return "点击补充：你对这段文字的看法…"
        val prefixIcon = when (best.first) {
            NoteFormat.TEXT -> "📝 "
            NoteFormat.RICH -> "✨ "
            NoteFormat.MARKDOWN -> "⬇ "
            NoteFormat.IMAGE -> "🖼 "
            NoteFormat.INK -> "✍ "
        }
        return (if (includeIcon) prefixIcon else "") + best.second.replace(Regex("\\s+"), " ").take(60)
    }
}

/** 有 PDF 时以文件内容 SHA-256 为主键，仅题录条目使用带来源前缀的摘要。 */
data class PdfDocInfo(
    val docHash: String,
    val title: String,
    val filePath: String,
    val pageCount: Int,
    var lastPage: Int = 0,
    var lastScale: Float = 1.0f,
    var updatedAt: Long = System.currentTimeMillis(),
    val zoomFactor: Float = 1f,
    val offsetPt: Float = 0f,
    val folderId: Long = 0,
    val metadata: PaperMetadata = PaperMetadata(),
    val otherFolders: Set<Long> = emptySet(),
    val related: Set<String> = emptySet(),
    val addedAt: Long = updatedAt
) {
    val collections: Set<Long> get() = if (folderId == 0L) otherFolders else otherFolders + folderId
    val hasPdf: Boolean get() = pageCount > 0 && filePath.isNotBlank()
}

/** 荧光笔覆盖识别出的一个连续文字块。 */
data class MatchBlock(
    val fromIndex: Int,
    val toIndexExclusive: Int,
    val quotedText: String,
    val rectsPt: List<RectF>,
    val prefix: String,
    val suffix: String,
    val wholeLines: Boolean = false
)
