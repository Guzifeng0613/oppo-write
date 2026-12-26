package com.guzifeng.oppowrite.zotero

import android.net.Uri
import com.guzifeng.oppowrite.data.HighlightColors
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Safelist

/** Rectangles are in unrotated PDF user space until a concrete attachment is available. */
internal data class ZoteroMark(
    val key: String,
    val page: Int?,
    val rects: List<List<Float>>,
    val quote: String,
    val comment: String,
    val color: Int,
    val attachment: String = ""
) {
    companion object {
        private fun position(raw: String) = runCatching { JSONObject(raw) }.getOrNull()
        private fun fromPosition(key: String, pos: JSONObject?, quote: String, comment: String, color: Int,
                                 attachment: String = "", pageNumber: Int? = null): ZoteroMark? {
            val page = pos?.optInt("pageIndex", -1)?.takeIf { it >= 0 } ?: pageNumber
            val array = pos?.optJSONArray("rects")
            val coords = buildList {
                if (array != null) for (i in 0 until minOf(5000, array.length())) {
                    val rect = array.optJSONArray(i) ?: continue
                    if (rect.length() != 4) continue
                    val box = List(4) { rect.optDouble(it).toFloat() }
                    if (box.all { it.isFinite() }) add(box)
                }
            }
            if (coords.isEmpty() && quote.isBlank() && comment.isBlank()) return null
            return ZoteroMark(key, page, coords, quote, comment, color, attachment)
        }

        fun fromRdf(id: String, positionJson: String, quote: String, comment: String, color: String) =
            fromPosition(id, position(positionJson), quote, comment,
                HighlightColors.parse(color) ?: HighlightColors.yellow)

        fun fromSpan(element: Element, id: String, style: Map<String, String>): ZoteroMark? {
            val raw = element.attr("data-annotation")
            val data = position(raw) ?: position(Uri.decode(raw))
            val pos = data?.optJSONObject("position") ?: data?.optString("position")?.let(::position)
            val color = HighlightColors.parse(data?.optString("color").orEmpty())
                ?: HighlightColors.parse(style["background-color"] ?: style["background"].orEmpty())
                ?: HighlightColors.yellow
            val label = (data?.optString("pageLabel").orEmpty().toIntOrNull() ?: 0) - 1
            val quote = data?.optString("text").orEmpty().ifBlank { element.text().trim('“', '”', '"', ' ', '«', '»') }
            return fromPosition(data?.optString("annotationKey").orEmpty().ifBlank { id }, pos,
                quote, data?.optString("comment").orEmpty(), color, data?.optString("attachmentURI").orEmpty(),
                label.takeIf { it >= 0 })
        }
    }
}

internal data class RichMemo(val id: String, val html: String, val title: String,
                             val images: List<String>, val marks: List<ZoteroMark>)

internal object ZoteroNotes {
    private val safe = Safelist.none()
        .addTags("p", "div", "br", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "li", "blockquote",
            "b", "strong", "i", "em", "u", "del", "s", "strike", "code", "tt", "sub", "sup", "a", "span")
        .addAttributes("a", "href").addProtocols("a", "href", "http", "https", "mailto")
        .addAttributes("span", "style")

    private fun hex(color: Int) = "#%06x".format(color and 0xffffff)
    private fun styles(e: Element) = e.attr("style").split(';').mapNotNull { pair ->
        if (':' !in pair) null else pair.substringBefore(':').trim().lowercase() to pair.substringAfter(':').trim()
    }.toMap()

    /** Extract coordinates before discarding active HTML. No links or images are fetched here. */
    fun convert(memo: MemoRecord): RichMemo {
        val document = Jsoup.parseBodyFragment(memo.html)
        document.outputSettings().prettyPrint(false)
        val body = document.body()
        body.select("script,style,iframe,object,embed,svg,form,template").remove()
        val marks = mutableListOf<ZoteroMark>()
        val images = mutableListOf<String>()
        for (img in body.select("img")) {
            val src = img.attr("src")
            val source = if (src.isBlank() || src.startsWith("zotero:") || src.startsWith("blob:"))
                img.attr("data-attachment-key").ifBlank { src } else src
            if (source.isNotEmpty()) images.add(source)
            img.after(Element("span").text(img.attr("alt").ifBlank { "〔图片 ${images.size}〕" }))
            img.remove()
        }
        for (span in body.select("span,mark,font")) {
            val css = styles(span)
            val annotation = span.hasAttr("data-annotation") || span.hasClass("highlight") || span.normalName() == "mark"
            val mark = if (annotation) ZoteroMark.fromSpan(span, "${memo.id}/${marks.size}", css) else null
            if (mark != null) marks.add(mark)
            val color = HighlightColors.parse(css["color"] ?: span.attr("color"))
            val background = mark?.color ?: HighlightColors.parse(css["background-color"].orEmpty())
            span.tagName("span").clearAttributes()
            val inline = listOfNotNull(color?.let { "color:${hex(it)}" },
                background?.let { "background-color:${hex(it)}" })
            if (inline.isNotEmpty()) span.attr("style", inline.joinToString(";"))
            if (css["font-weight"] == "bold" || (css["font-weight"]?.toIntOrNull() ?: 0) >= 600) span.wrap("<b></b>")
            if (css["font-style"] == "italic") span.wrap("<i></i>")
            if (css["text-decoration"]?.contains("underline") == true) span.wrap("<u></u>")
        }
        body.select("pre").forEach { it.tagName("blockquote") }
        body.select("code").forEach { it.tagName("tt") }
        body.select("tr").forEach { row ->
            row.select("td,th").dropLast(1).forEach { it.after("　|　") }
            row.tagName("p")
        }
        body.select("ol").forEach { ol ->
            ol.children().forEachIndexed { i, child -> child.tagName("p").prependText("${i + 1}. ") }
            ol.tagName("div")
        }
        if (memo.tags.isNotEmpty()) body.appendElement("p").appendElement("i")
            .text(memo.tags.joinToString(" ") { "#$it" })
        // Preserve the line breaks in plain notes exported by pre-HTML versions of Zotero.
        val content = if ('<' !in memo.html && '\n' in memo.html)
            body.html().replace("\r\n", "\n").replace("\n", "<br>") else body.html()
        val html = Jsoup.clean(content, "", safe, Document.OutputSettings().prettyPrint(false))
        val title = body.selectFirst("h1,h2,h3,p")?.text()?.takeIf(String::isNotBlank)
            ?: body.text().ifBlank { "Zotero 笔记" }
        return RichMemo(memo.id, html, title.take(140), images.distinct(), marks)
    }
}
