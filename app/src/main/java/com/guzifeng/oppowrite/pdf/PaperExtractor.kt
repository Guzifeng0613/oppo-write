package com.guzifeng.oppowrite.pdf

import android.util.Xml
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.data.PaperField
import com.guzifeng.oppowrite.data.PaperField.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import kotlin.concurrent.withLock
import kotlin.math.abs

/** Local only. Prefer embedded bibliographic fields over front matter. Never use the file mtime as a publication date. */
internal object PaperExtractor {
    private val doi = Regex("""(?i)\b10\.\d{4,9}/[-._;()/:a-z0-9]+""")
    private val date = Regex("""(?:19|20)\d{2}(?:[年./-]\d{1,2}(?:[月./-]\d{1,2}日?)?)?""")
    private val abstractStart = Regex("""(?im)^\s*(?:abstract\b|摘\s*要)\s*[:：.—–-]?\s*""")
    private val abstractEnd = Regex("""(?im)(?:^|\s)(?:key\s*words?|index terms|关\s*键\s*词|关键词|(?:1|I)[.、]?\s*(?:introduction|引言|绪论)|引言|introduction\b)""")
    private val metadataKeysByName = mapOf(
        "title" to TITLE, "author" to AUTHOR, "authors" to AUTHOR, "journal" to PUBLICATION,
        "publicationname" to PUBLICATION, "publication" to PUBLICATION, "journalname" to PUBLICATION,
        "doi" to DOI, "publisher" to PUBLISHER, "place" to PLACE, "volume" to VOLUME,
        "number" to ISSUE, "issue" to ISSUE, "pages" to PAGES, "keywords" to KEYWORDS,
        "abstract" to ABSTRACT, "url" to URL, "issn" to ISSN, "isbn" to ISBN, "language" to LANGUAGE,
        "publicationdate" to DATE, "date" to DATE, "year" to DATE, "citation" to CITATION,
        "bibliographiccitation" to CITATION, "editor" to EDITOR, "series" to SERIES
    )
    private val labels = mapOf(
        TITLE to "title|标题|题名", AUTHOR to "authors?|作者", PUBLICATION to "journal|publication|期刊|出版物|刊名",
        KEYWORDS to "key\\s*words?|index terms|关\\s*键\\s*词", CITATION to "citation|cite as|引用格式|引用",
        PLACE to "place|出版地(?:点)?|出版社地点", PUBLISHER to "publisher|出版社",
        DATE to "published(?: online)?|publication date|date|出版日期|发表日期|日期", URL to "网址|url",
        VOLUME to "volume|vol\\.?|卷次|卷", ISSUE to "issue|no\\.?|期号|期", PAGES to "pages|页码",
        LANGUAGE to "language|语言", TYPE to "type|条目类型", EDITOR to "editor|编辑", SERIES to "series|丛书"
    ).mapValues { Regex("""(?im)^\s*(?:${it.value})\s*[:：—–-]\s*(.+)$""") }

    fun extract(doc: PdfDoc): Map<PaperField, String> {
        val embedded = doc.session.lock.withLock {
            doc.session.obtainPdfBoxDoc()?.let { runCatching { embedded(it) }.getOrNull() }.orEmpty()
        }
        val pages = (0 until minOf(doc.pageCount, 2)).mapNotNull { page ->
            runCatching { PdfEngine.pageText(doc, page) }.getOrNull()
        }
        val lines = pages.flatMap { pageLines(it) }
        val result = parse(lines.joinToString("\n") { it.first }, embedded).toMutableMap()
        if (TITLE !in result && lines.isNotEmpty()) {
            val candidates = lines.take(12).takeWhile { !abstractStart.containsMatchIn(it.first) }
            val largest = candidates.maxOfOrNull { it.second } ?: 0f
            val median = lines.map { it.second }.sorted()[lines.size / 2]
            if (largest >= median * 1.17f) {
                val title = candidates.dropWhile { it.second < largest * .9f }.takeWhile { it.second >= largest * .9f }
                    .take(4).map { it.first }
                val text = ReadingFlowCore.joinWrappedLines(title)
                if (text.length in 5..450 && text.count { it.isLetter() } >= 4) result[TITLE] = text
            }
        }
        return result
    }

    private fun pageLines(page: PageTextModel): List<Pair<String, Float>> = buildList {
        val line = StringBuilder()
        var baseline = 0f
        var height = 0f
        fun finish() {
            val text = line.toString().trim()
            if (text.isNotEmpty()) add(text to height)
            line.clear()
            height = 0f
        }
        for (box in page.chars.take(24_000)) {
            if (box.ch.isWhitespace()) {
                if (line.isNotEmpty() && line.last() != ' ') line.append(' ')
                continue
            }
            if (line.isNotEmpty() && abs(box.bottom - baseline) > maxOf(height * .75f, 4f)) finish()
            if (line.isEmpty()) baseline = box.bottom
            height = maxOf(height, box.bottom - box.top)
            line.append(box.ch)
        }
        finish()
    }

    private fun embedded(pdf: PDDocument): Map<PaperField, String> = buildMap {
        val info = pdf.documentInformation
        info.metadataKeys.forEach { key ->
            val field = metadataKeysByName[key.lowercase().replace(" ", "")] ?: return@forEach
            val value = info.getCustomMetadataValue(key)?.trim().orEmpty()
            if (value.isNotEmpty()) put(field, value)
        }
        val xmp = runCatching { pdf.documentCatalog.metadata?.exportXMPMetadata()?.use { xmpFields(it) } }.getOrNull()
        if (xmp != null) putAll(xmp)
    }

    /** Accommodate both attributes and nested Dublin Core RDF lists. Ignore external references. */
    private fun xmpFields(input: InputStream): Map<PaperField, String> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(input, null)
        val values = mutableMapOf<PaperField, MutableSet<String>>()
        val stack = mutableListOf<PaperField?>()
        fun field(prefix: String?, name: String): PaperField? = when {
            prefix == "dc" && name == "creator" -> AUTHOR
            prefix == "dc" && name == "description" -> ABSTRACT
            prefix == "dc" && name == "subject" -> KEYWORDS
            prefix == "dc" && name == "identifier" -> DOI
            prefix == "dc" && name == "type" -> TYPE
            else -> metadataKeysByName[name.lowercase()]
        }
        fun add(key: PaperField?, value: String?) {
            if (key == null || value.isNullOrBlank()) return
            val rows = values.getOrPut(key) { linkedSetOf() }
            if (rows.size < 100 && (rows.isEmpty() || key == KEYWORDS || key == AUTHOR)) rows.add(value.trim().take(8000))
        }
        var events = 0
        while (parser.eventType != XmlPullParser.END_DOCUMENT && events++ < 20000) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    stack.add(field(parser.prefix, parser.name) ?: stack.lastOrNull())
                    for (i in 0 until parser.attributeCount) {
                        add(field(parser.getAttributePrefix(i), parser.getAttributeName(i)), parser.getAttributeValue(i))
                    }
                }
                XmlPullParser.TEXT -> add(stack.lastOrNull(), parser.text)
                XmlPullParser.END_TAG -> stack.removeAt(stack.lastIndex)
            }
            parser.next()
        }
        return values.mapValues { it.value.joinToString("; ") }
    }

    fun parse(raw: String, embedded: Map<PaperField, String> = emptyMap()): Map<PaperField, String> {
        val text = raw.take(48000).replace('\r', '\n')
        val front = text.substringBefore("\nReferences").substringBefore("\n参考文献").take(12000)
        val values = embedded.filterValues { it.isNotBlank() }.toMutableMap()
        if (values[TITLE]?.matches(Regex("""(?i)(untitled|document\d*|microsoft word.*|未命名.*)""")) == true) values.remove(TITLE)
        fun fill(field: PaperField, value: String?) {
            if (!value.isNullOrBlank()) values.putIfAbsent(field, value.trim())
        }
        labels.forEach { (key, pattern) -> fill(key, pattern.find(front)?.groupValues?.get(1)) }
        val id = doi.find(values[DOI].orEmpty()) ?: doi.find(front)
        values.remove(DOI)
        if (id != null) {
            val cleaned = id.value.trimEnd('.', ',', ';').let {
                if (it.count { c -> c == ')' } > it.count { c -> c == '(' }) it.trimEnd(')') else it
            }
            values[DOI] = cleaned
            fill(URL, "https://doi.org/$cleaned")
        }
        val heading = front.take(2500)
        fill(VOLUME, Regex("""(?i)\bvol(?:ume)?\.?\s*(\d+)|第\s*(\d+)\s*卷""").find(heading)?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank))
        fill(ISSUE, Regex("""(?i)\b(?:issue|no\.?)\s*(\d+)|第\s*(\d+)\s*期""").find(heading)?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank))
        fill(ISSN, Regex("""(?i)\bISSN[\s:：]+(\d{4}-?[\dX]{4})""").find(heading)?.groupValues?.get(1))
        fill(ISBN, Regex("""(?i)\bISBN(?:-1[03])?[\s:：]+([\dX-]{10,18})""").find(heading)?.groupValues?.get(1))
        fill(DATE, Regex("""(?i)(?:published(?: online)?|出版|发表|©)\s*[:：]?\s*((?:19|20)\d{2}[年./\d月日-]*)""").find(heading)?.groupValues?.get(1))
        values[DATE]?.let { if ('T' in it) date.find(it)?.let { m -> values[DATE] = m.value } }
        abstractStart.find(front)?.let { match ->
            val body = front.substring(match.range.last + 1)
            fill(ABSTRACT, ReadingFlowCore.joinWrappedLines(body.take(abstractEnd.find(body)?.range?.first ?: 4000).lines()))
        }
        if (ISBN in values) fill(TYPE, "图书")
        else if (ISSN in values || PUBLICATION in values || VOLUME in values) fill(TYPE, "期刊论文")
        return values.mapValues { (key, value) -> value.replace(Regex("""\s+"""), " ").take(if (key == ABSTRACT) 12000 else 2000) }
    }
}
