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
        return mergeLineBoxesPt(boxes)
    }

    companion object {
        /** 纯数值行合并核心（便于 JVM 单测）：输入若干 [l, t, r, b]，输出按行合并后的 [l, t, r, b]。 */
        fun mergeLineBoxesPt(boxes: List<FloatArray>): List<RectF> {
            if (boxes.isEmpty()) return emptyList()
            val sorted = boxes.sortedWith { a, b ->
                val lineThreshold = minOf(a[3] - a[1], b[3] - b[1]) * 0.5f
                if (Math.abs(a[1] - b[1]) <= lineThreshold) a[0].compareTo(b[0]) else a[1].compareTo(b[1])
            }
            val out = ArrayList<FloatArray>()
            for (b in sorted) {
                val cur = out.lastOrNull()
                if (cur != null) {
                    val hOverlap = minOf(cur[3], b[3]) - maxOf(cur[1], b[1])
                    val minH = minOf(cur[3] - cur[1], b[3] - b[1]).coerceAtLeast(0.5f)
                    val gap = b[0] - cur[2]
                    val avgH = (minH + maxOf(cur[3] - cur[1], b[3] - b[1])) * 0.5f
                    if (hOverlap >= minH * 0.5f && gap <= avgH * 0.9f && gap > -minH * 1.5f) {
                        cur[0] = minOf(cur[0], b[0])
                        cur[1] = minOf(cur[1], b[1])
                        cur[2] = maxOf(cur[2], b[2])
                        cur[3] = maxOf(cur[3], b[3])
                        continue
                    }
                }
                out.add(b.copyOf())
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
    val isNormalized: Boolean = false
) {
    fun copyDeep(): InkStroke = InkStroke(color, widthPt, points.map { PointF(it.x, it.y) }.toMutableList(), isNormalized)
}

/** 荧光索引（一条划词高亮及其多格式批注）。 */
data class InkIndex(
    val indexId: String = UUID.randomUUID().toString(),
    val docHash: String,
    val seqNo: Int,
    val pageIndex: Int,
    var color: Int = 0xFFFFD54F.toInt(),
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
    /** 只有写过任意笔记内容才返回 true —— 用于决定是否在高亮旁绘制小笔图标！ */
    fun hasAnyNote(): Boolean {
        return noteText.isNotBlank() ||
            noteRichHtml.replace(Regex("<[^>]+>"), "").isNotBlank() ||
            noteMarkdown.isNotBlank() ||
            imagePaths.isNotEmpty() ||
            inkStrokes.isNotEmpty()
    }

    /** 右侧索引栏显示的批注摘要。 */
    fun notePreview(): String {
        val stripRich = noteRichHtml.replace(Regex("<[^>]+>"), "").trim()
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
        return prefixIcon + best.second.replace(Regex("\\s+"), " ").take(60)
    }
}

/** 文献记录：以文件内容 SHA-256 作为主键 docHash。 */
data class PdfDocInfo(
    val docHash: String,
    val title: String,
    val filePath: String,
    val pageCount: Int,
    var lastPage: Int = 0,
    var lastScale: Float = 1.0f,
    var updatedAt: Long = System.currentTimeMillis()
)

/** 荧光笔覆盖识别出的一个连续文字块。 */
data class MatchBlock(
    val fromIndex: Int,
    val toIndexExclusive: Int,
    val quotedText: String,
    val rectsPt: List<RectF>,
    val prefix: String,
    val suffix: String
)
