package com.guzifeng.oppowrite.translate.qwenmt

import com.guzifeng.oppowrite.pdf.ReadingFlowCore

/**
 * 从 PDF 原生文字层提取论文级上下文（不依赖 OCR、零额外 API 请求）：
 * - 提取论文摘要（Abstract）核心片段；
 * - 提取当前选句前后相邻的完整句子（按句边界截断，不切半句）；
 * - 清洗文献引用编号 [12] 与断行连字符，只保留干净英文文本用于 domains 背景描述。
 */
object PaperContextExtractor {

    private val citationPattern = Regex("""\[[0-9,\s–\-]+\]""")

    private fun cleanAcademicEnglish(raw: String): String {
        val joined = ReadingFlowCore.joinWrappedLines(raw.lines())
        return joined
            .replace(citationPattern, " ")
            .replace(Regex("\\s+"), " ")
            .filter { it.code in 32..126 }
            .trim()
    }

    /** 从第 1 页（可选第 2 页）文本中抽取 Abstract 摘要，若版式无明确标记则退化为标题后首段 */
    fun extractAbstractSnippet(page0Text: String, page1Text: String = "", maxChars: Int = 360): String {
        val combinedRaw = (page0Text + "\n" + page1Text).take(12000)
        if (combinedRaw.isBlank()) return ""
        val clean = cleanAcademicEnglish(combinedRaw)
        if (clean.isEmpty()) return ""

        val absMatch = Regex("""\bAbstract\b[—\-:.\s]*""", RegexOption.IGNORE_CASE).find(clean)
        if (absMatch != null) {
            val start = absMatch.range.last + 1
            val tail = clean.substring(start)
            val endMatch = Regex(
                """\b(?:Keywords|Key\s+words|Index\s+Terms)\b|(?:^|\s)(?:1\.?\s+I?ntroduction|I\.\s+INTRODUCTION)\b""",
                RegexOption.IGNORE_CASE
            ).find(tail)
            val body = if (endMatch != null && endMatch.range.first >= 40) tail.substring(0, endMatch.range.first) else tail
            return truncateAtSentenceBoundary(body.trim(), maxChars)
        }
        return truncateAtSentenceBoundary(clean.take(maxChars * 2), maxChars)
    }

    private fun truncateAtSentenceBoundary(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val sub = text.substring(0, maxChars)
        val lastDot = sub.lastIndexOf(". ")
        return if (lastDot >= maxChars / 3) sub.substring(0, lastDot + 1) else sub.trimEnd() + "."
    }

    /** 定位当前待译句所在页文本，返回其前后紧邻的完整句子作为语境（不切半句、清洗引用号） */
    fun extractSurroundingPassage(pageText: String, target: String, radiusChars: Int = 240): String {
        val cleanPage = cleanAcademicEnglish(pageText)
        val cleanTarget = target.replace(Regex("\\s+"), " ").replace(citationPattern, " ").trim()
        if (cleanPage.isEmpty() || cleanTarget.isBlank()) return ""

        var idx = cleanPage.indexOf(cleanTarget.take(32))
        if (idx < 0) {
            val probe = cleanTarget.take(28).lowercase()
            idx = cleanPage.lowercase().indexOf(probe)
        }
        if (idx < 0) return truncateAtSentenceBoundary(cleanPage.take(radiusChars * 2), radiusChars)

        val targetEnd = (idx + cleanTarget.length).coerceAtMost(cleanPage.length)
        // 切分整页完整句子区间（以 . / ? / ! 后跟空白或结尾为边界）
        val sentences = ArrayList<IntRange>()
        var start = 0
        val n = cleanPage.length
        var i = 0
        while (i < n) {
            val ch = cleanPage[i]
            if ((ch == '.' || ch == '?' || ch == '!') && (i == n - 1 || cleanPage[i + 1].isWhitespace())) {
                sentences.add(start until (i + 1))
                start = i + 2
                i += 2
            } else {
                i++
            }
        }
        if (start < n) sentences.add(start until n)
        if (sentences.isEmpty()) return truncateAtSentenceBoundary(cleanPage.take(radiusChars * 2), radiusChars)

        var targetSentenceIdx = sentences.indexOfFirst { idx >= it.first && idx <= it.last + 1 }.takeIf { it >= 0 } ?: 0
        // 若选句本身跨了多句，延伸到 targetEnd 所在句，保证当前整句完整包含在参考语境里
        val endSentenceIdx = sentences.indexOfFirst { targetEnd >= it.first && targetEnd <= it.last + 1 }.takeIf { it >= 0 } ?: targetSentenceIdx
        if (endSentenceIdx > targetSentenceIdx) {
            val winStart = (sentences[targetSentenceIdx].first - radiusChars * 2).coerceAtLeast(0)
            val winEnd = (sentences[endSentenceIdx].last + 1 + radiusChars).coerceAtMost(n)
            return truncateAtSentenceBoundary(cleanPage.substring(winStart, winEnd).trim(), radiusChars * 2 + 120)
        }
        val leftIdx = (targetSentenceIdx - 2).coerceAtLeast(0)
        val rightIdx = (targetSentenceIdx + 2).coerceAtMost(sentences.size - 1)
        var out = cleanPage.substring(sentences[leftIdx].first, sentences[rightIdx].last + 1).trim()
        if (out.length > radiusChars * 2 + 160) out = truncateAtSentenceBoundary(out, radiusChars * 2 + 160)
        return out
    }

    private val abbrevTokens = setOf("e.g", "i.e", "etc", "fig", "eq", "al", "dr", "mr", "ms", "vs", "no", "vol", "inc", "ltd")

    private fun sentenceRangesOf(text: String): List<IntRange> {
        val res = ArrayList<IntRange>()
        val n = text.length
        var start = 0
        var i = 0
        while (i < n) {
            val ch = text[i]
            if (ch == '.' || ch == '?' || ch == '!') {
                if (ch == '.') {
                    var wEnd = i
                    while (wEnd > start && text[wEnd - 1].isLetter()) wEnd--
                    val prevWord = text.substring(wEnd, i).lowercase()
                    val prevIsDigit = i > 0 && text[i - 1].isDigit() && i + 1 < n && text[i + 1].isDigit()
                    if (prevWord in abbrevTokens || prevIsDigit) { i++; continue }
                }
                if (i == n - 1 || text[i + 1].isWhitespace()) {
                    res.add(start until (i + 1))
                    start = i + 1
                    while (start < n && text[start].isWhitespace()) start++
                    i = start
                    continue
                }
            }
            i++
        }
        if (start < n && text.substring(start).trim().isNotEmpty()) res.add(start until n)
        return res
    }

    /**
     * 本地混元官方 {context} 专用：只取当前待译句「之前」的连续完整英文上文句子（不含待译句本身，不切半句），
     * 从后往前取最多 maxSentences 句且总长不超过 maxChars，按原文先后顺序用空格连接。找不到目标时返回空串。
     */
    fun extractPrecedingContext(pageText: String, target: String, maxChars: Int = 680, maxSentences: Int = 4): String {
        val cleanPage = cleanAcademicEnglish(pageText)
        val cleanTarget = cleanAcademicEnglish(target)
        if (cleanPage.isEmpty() || cleanTarget.isBlank()) return ""
        var idx = cleanPage.indexOf(cleanTarget.take(32))
        if (idx < 0) idx = cleanPage.lowercase().indexOf(cleanTarget.take(24).lowercase())
        if (idx < 0) idx = cleanPage.lowercase().indexOf(cleanTarget.take(14).lowercase())
        if (idx <= 0) return ""
        val ranges = sentenceRangesOf(cleanPage)
        val before = ranges.filter { it.last + 1 <= idx + 1 }
        if (before.isEmpty()) return ""
        val picked = ArrayList<String>()
        var total = 0
        for (r in before.asReversed()) {
            if (picked.size >= maxSentences) break
            val s = cleanPage.substring(r.first, r.last + 1).trim()
            if (s.isEmpty()) continue
            val addLen = s.length + (if (picked.isEmpty()) 0 else 1)
            if (total + addLen > maxChars && picked.isNotEmpty()) break
            if (total + addLen > maxChars) {
                val cut = s.substring(s.length - (maxChars - total).coerceAtLeast(1))
                val sp = cut.indexOf(' ')
                val piece = if (sp in 0 until cut.length - 1) cut.substring(sp + 1) else cut
                picked.add(piece)
                break
            }
            picked.add(s)
            total += addLen
        }
        return picked.asReversed().joinToString(" ")
    }

    /** 跨页/当前页文字层中定位目标所在页：优先当前页，其次相邻页；找不到返回当前页原文 */
    fun selectBestPageText(pageTexts: Map<Int, String>, preferredPage: Int, target: String): Pair<Int, String> {
        val probe = target.replace(Regex("\\s+"), " ").trim().take(24).lowercase()
        if (probe.length >= 6) {
            val order = listOf(preferredPage, preferredPage - 1, preferredPage + 1, preferredPage - 2, preferredPage + 2)
            for (pg in order) {
                if (pg < 0) continue
                val t = pageTexts[pg].orEmpty()
                if (t.isNotBlank() && t.lowercase().contains(probe)) return pg to t
            }
        }
        return preferredPage to pageTexts[preferredPage].orEmpty()
    }
}
