package com.guzifeng.oppowrite.ui.popup

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.StrikethroughSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import android.graphics.Typeface

/** Markdown 片段类型。 */
enum class MarkdownSpanType {
    H1, H2, H3, BOLD, ITALIC, STRIKE, CODE, CODE_BLOCK,
    BULLET, ORDERED, QUOTE, LINK
}

/** 纯 Kotlin 区间描述：[start, end) 下标基于原始 Markdown 字符串。 */
data class SpanSpec(
    val start: Int,
    val end: Int,
    val type: MarkdownSpanType,
    val payload: String? = null
)

/**
 * 纯 Kotlin Markdown 结构解析核心：只输出区间与类型，不依赖任何 Android 图形类，
 * 便于在 JVM 单测中断言区间准确。
 */
object MarkdownCore {

    private val codeInline = Regex("`([^`]+)`")
    private val bold = Regex("\\*\\*([^*]+?)\\*\\*")
    private val strike = Regex("~~([^~]+?)~~")
    private val link = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")
    private val italic = Regex("\\*([^*\\s][^*]*?)\\*")
    private val orderedItem = Regex("^\\s*\\d+\\.\\s+")
    private val bulletItem = Regex("^\\s*[-*]\\s+")

    fun computeSpans(markdown: String): List<SpanSpec> {
        if (markdown.isEmpty()) return emptyList()
        val specs = mutableListOf<SpanSpec>()
        val lines = markdown.split("\n")
        var offset = 0
        var inFence = false

        for (rawLine in lines) {
            val lineStart = offset
            val lineEnd = offset + rawLine.length
            val trimmed = rawLine.trimStart()

            if (trimmed.startsWith("```")) {
                inFence = !inFence
                offset = lineEnd + 1
                continue
            }

            if (inFence) {
                if (rawLine.isNotEmpty()) {
                    specs.add(SpanSpec(lineStart, lineEnd, MarkdownSpanType.CODE_BLOCK))
                }
                offset = lineEnd + 1
                continue
            }

            // 标题
            val headingLevel = when {
                trimmed.startsWith("### ") -> 3
                trimmed.startsWith("## ") -> 2
                trimmed.startsWith("# ") -> 1
                else -> 0
            }
            if (headingLevel > 0) {
                val markerLen = trimmed.indexOfFirst { it != '#' } + 1
                val contentStart = lineStart + (rawLine.length - trimmed.length) + markerLen
                val type = when (headingLevel) {
                    1 -> MarkdownSpanType.H1
                    2 -> MarkdownSpanType.H2
                    else -> MarkdownSpanType.H3
                }
                if (contentStart < lineEnd) specs.add(SpanSpec(contentStart, lineEnd, type))
                offset = lineEnd + 1
                continue
            }

            // 引用
            if (trimmed.startsWith("> ")) {
                val contentStart = lineStart + (rawLine.length - trimmed.length) + 2
                if (contentStart < lineEnd) specs.add(SpanSpec(contentStart, lineEnd, MarkdownSpanType.QUOTE))
                addInline(lineStart, rawLine, specs, contentStart)
                offset = lineEnd + 1
                continue
            }

            // 列表
            val bulletMatch = bulletItem.find(rawLine)
            if (bulletMatch != null) {
                specs.add(SpanSpec(lineStart, lineEnd, MarkdownSpanType.BULLET))
                addInline(lineStart, rawLine, specs, bulletMatch.range.last + 1)
                offset = lineEnd + 1
                continue
            }
            val orderedMatch = orderedItem.find(rawLine)
            if (orderedMatch != null) {
                specs.add(SpanSpec(lineStart, lineEnd, MarkdownSpanType.ORDERED))
                addInline(lineStart, rawLine, specs, orderedMatch.range.last + 1)
                offset = lineEnd + 1
                continue
            }

            addInline(lineStart, rawLine, specs, null)
            offset = lineEnd + 1
        }
        return specs
    }

    /** 解析行内格式；[skipPrefix] 之前为列表/引用标记，不作为行内样式区间。 */
    private fun addInline(
        lineStart: Int,
        line: String,
        specs: MutableList<SpanSpec>,
        skipPrefix: Int?
    ) {
        // 行内代码优先：代码内部不再解析其它行内语法
        val codeRanges = codeInline.findAll(line).map { it.range }.toList()
        for (m in codeInline.findAll(line)) {
            val content = m.groupValues[1]
            specs.add(
                SpanSpec(
                    lineStart + m.groups[1]!!.range.first,
                    lineStart + m.groups[1]!!.range.last + 1,
                    MarkdownSpanType.CODE,
                    content
                )
            )
        }

        fun insideCode(rel: IntRange): Boolean =
            codeRanges.any { rel.first >= it.first && rel.last <= it.last }

        fun accepted(m: MatchResult): Boolean {
            if (skipPrefix != null && m.range.first < skipPrefix) return false
            return !insideCode(m.range)
        }

        for (m in bold.findAll(line)) {
            if (!accepted(m)) continue
            val g = m.groups[1]!!
            specs.add(SpanSpec(lineStart + g.range.first, lineStart + g.range.last + 1, MarkdownSpanType.BOLD))
        }
        for (m in strike.findAll(line)) {
            if (!accepted(m)) continue
            val g = m.groups[1]!!
            specs.add(SpanSpec(lineStart + g.range.first, lineStart + g.range.last + 1, MarkdownSpanType.STRIKE))
        }
        for (m in link.findAll(line)) {
            if (!accepted(m)) continue
            val text = m.groups[1]!!
            val url = m.groups[2]!!.value
            specs.add(
                SpanSpec(
                    lineStart + text.range.first,
                    lineStart + text.range.last + 1,
                    MarkdownSpanType.LINK,
                    url
                )
            )
        }
        for (m in italic.findAll(line)) {
            if (!accepted(m)) continue
            val g = m.groups[1]!!
            specs.add(SpanSpec(lineStart + g.range.first, lineStart + g.range.last + 1, MarkdownSpanType.ITALIC))
        }
    }
}

/** 轻量纯 Kotlin Markdown 渲染器：解析成 SpanSpec 后映射为 Android span。零三方依赖。 */
object MarkdownRenderer {

    private val codeBg = Color.parseColor("#F1F5F9")
    private val codeBlockBg = Color.parseColor("#F8FAFC")
    private val linkColor = Color.parseColor("#4F46E5")
    private val quoteColor = Color.parseColor("#64748B")

    fun render(markdown: String): CharSequence {
        if (markdown.isEmpty()) return ""
        val specs = MarkdownCore.computeSpans(markdown)
        val ssb = SpannableStringBuilder(markdown)
        val density = android.content.res.Resources.getSystem().displayMetrics.scaledDensity

        for (spec in specs) {
            if (spec.start < 0 || spec.end > markdown.length || spec.start >= spec.end) continue
            when (spec.type) {
                MarkdownSpanType.H1 -> {
                    ssb.setSpan(AbsoluteSizeSpan((20 * density).toInt(), true), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.H2 -> {
                    ssb.setSpan(AbsoluteSizeSpan((17 * density).toInt(), true), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.H3 -> {
                    ssb.setSpan(AbsoluteSizeSpan((15 * density).toInt(), true), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(StyleSpan(Typeface.BOLD), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.BOLD -> ssb.setSpan(StyleSpan(Typeface.BOLD), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                MarkdownSpanType.ITALIC -> ssb.setSpan(StyleSpan(Typeface.ITALIC), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                MarkdownSpanType.STRIKE -> ssb.setSpan(StrikethroughSpan(), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                MarkdownSpanType.CODE -> {
                    ssb.setSpan(BackgroundColorSpan(codeBg), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(TypefaceSpan("monospace"), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.CODE_BLOCK -> {
                    ssb.setSpan(BackgroundColorSpan(codeBlockBg), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(TypefaceSpan("monospace"), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.QUOTE -> {
                    ssb.setSpan(StyleSpan(Typeface.ITALIC), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(quoteColor), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.LINK -> {
                    ssb.setSpan(URLSpan(spec.payload), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(linkColor), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(UnderlineSpan(), spec.start, spec.end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                MarkdownSpanType.BULLET, MarkdownSpanType.ORDERED -> Unit
            }
        }
        return ssb
    }
}
