package com.guzifeng.oppowrite.translate

import com.guzifeng.oppowrite.translate.qwenmt.QwenMtRequestBuilder
import java.util.Locale

/** A page at a time: never retain or transmit the whole PDF to build a glossary. */
internal class PaperTerms(custom: List<Pair<String, String>>) {
    private val dictionary = (custom + QwenMtRequestBuilder.BUILTIN_TERMS)
        .distinctBy { it.first.lowercase(Locale.ROOT) }
        .filter { it.first.isNotBlank() && it.second.isNotBlank() }
        .map { (source, target) ->
            val escaped = Regex.escape(source.trim())
            val pattern = if (source.any { it in '一'..'龥' }) escaped else "(?<![A-Za-z0-9])$escaped(?![A-Za-z0-9])"
            Triple(source, target, Regex(pattern, RegexOption.IGNORE_CASE))
        }
    private val frequencies = mutableMapOf<String, Int>()
    private val hits = mutableMapOf<String, Int>()
    private val names = mutableMapOf<String, String>()
    private val words = Regex("""[a-zA-Z][a-zA-Z0-9-]{2,44}|[\u4e00-\u9fff]{2,10}""")
    private val common = setOf("the", "and", "this", "that", "from", "also", "when", "using", "more", "with",
        "between", "these", "which", "than", "are", "such", "their", "our", "have", "been", "into", "were",
        "where", "for", "table", "figure", "each", "only", "there", "those", "other", "after", "over", "well",
        "can", "but", "how", "they", "proposed", "will", "then", "either", "both", "show", "does", "most",
        "used", "through", "paper", "first", "result", "results", "using", "some", "not", "was", "www", "https")

    fun accept(text: String) {
        val clean = text.replace(Regex("""\s+"""), " ")
        for ((source, _, pattern) in dictionary) {
            val count = pattern.findAll(clean).count()
            if (count > 0) hits[source] = (hits[source] ?: 0) + count
        }
        for (match in words.findAll(clean)) {
            val word = match.value.trim('-')
            val key = word.lowercase(Locale.ROOT)
            if (key in common || (key.length < 5 && !word.all { it.isUpperCase() } && !word.first().isIdeographic())) continue
            if (frequencies.size >= 20_000 && key !in frequencies) continue
            names.putIfAbsent(key, word)
            frequencies[key] = (frequencies[key] ?: 0) + 1
        }
    }

    private fun Char.isIdeographic() = this in '一'..'龥'

    /** Empty target denotes a topical keyword. Do not invent a target or constrain the translation. */
    fun suggest(): Map<String, String> {
        val terms = linkedMapOf<String, String>()
        dictionary.filter { it.first in hits }.sortedByDescending { hits[it.first] }.take(60)
            .forEach { (source, target) -> terms[source] = target }
        val used = terms.keys.map { it.lowercase(Locale.ROOT) }.toSet()
        frequencies.asSequence().filter { it.value >= 3 && it.key !in used }
            .sortedByDescending { it.value }.take(12).forEach { terms[names.getValue(it.key)] = "" }
        return terms
    }

    companion object {
        fun parse(lines: String): Map<String, String> {
            val entries = linkedMapOf<String, Pair<String, String>>()
            for (line in lines.lineSequence()) {
                if (line.isBlank() || line.trimStart().startsWith('#')) continue
                val parts = line.split(Regex("""\s*(?:=|＝|->|\t|：)\s*"""), limit = 2)
                val source = parts[0].trim()
                val target = parts.getOrNull(1)?.trim().orEmpty()
                require(source.length in 1..80 && target.length <= 120) { "原词最多 80 字，译词最多 120 字" }
                entries[source.lowercase(Locale.ROOT)] = source to target
                require(entries.size <= 300) { "每篇最多设置 300 条术语" }
            }
            return entries.values.toMap()
        }

        fun format(terms: Map<String, String>) = terms.entries.joinToString("\n") { (s, t) ->
            if (t.isBlank()) s else "$s = $t"
        }
    }
}
