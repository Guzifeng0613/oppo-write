package com.guzifeng.oppowrite.zotero

import com.guzifeng.oppowrite.data.PaperField
import com.guzifeng.oppowrite.data.PaperField.*
import com.guzifeng.oppowrite.zotero.RdfGraph.Node
import org.jsoup.Jsoup
import java.io.InputStream

internal data class CollectionRecord(val id: String, val name: String, val members: List<String>)
internal data class FileRecord(val id: String, val title: String, val path: String, val mime: String, val url: String)
internal data class MemoRecord(val id: String, val html: String, val tags: List<String>)
internal data class PaperRecord(
    val id: String,
    val title: String,
    val fields: Map<PaperField, String>,
    val tags: List<String>,
    val related: List<String>,
    val files: List<FileRecord>,
    val notes: List<MemoRecord>,
    val highlights: List<ZoteroMark>
)
internal data class ZoteroBatch(val papers: List<PaperRecord>, val collections: List<CollectionRecord>)

/** Decode Zotero RDF as a graph, including typed containers, blank nodes and standalone memos. */
internal class ZoteroRdf private constructor(private val g: RdfGraph) {
    companion object {
        fun read(input: InputStream) = ZoteroRdf(RdfGraph.parse(input)).batch()
        private val labels = mapOf(
            "journalArticle" to "期刊论文", "book" to "图书", "bookSection" to "图书章节",
            "conferencePaper" to "会议论文", "thesis" to "学位论文", "report" to "报告",
            "preprint" to "预印本", "patent" to "专利", "webpage" to "网页", "manuscript" to "手稿",
            "newspaperArticle" to "报纸文章", "magazineArticle" to "杂志文章", "dataset" to "数据集",
            "document" to "文档", "note" to "独立笔记", "attachment" to "独立附件",
            "artwork" to "艺术作品", "audioRecording" to "录音", "bill" to "议案", "blogPost" to "博客文章",
            "case" to "判例", "computerProgram" to "计算机程序", "dictionaryEntry" to "词典条目",
            "email" to "电子邮件", "encyclopediaArticle" to "百科条目", "film" to "电影", "forumPost" to "论坛帖子",
            "hearing" to "听证会", "instantMessage" to "即时消息", "interview" to "访谈", "letter" to "信件",
            "map" to "地图", "podcast" to "播客", "presentation" to "演示文稿", "radioBroadcast" to "广播",
            "standard" to "标准", "statute" to "法规", "tvBroadcast" to "电视节目", "videoRecording" to "录像"
        )
        private val structural = setOf("organization", "person", "series", "journal", "periodical", "newspaper",
            "collection", "automatictag", "address", "seq", "bag", "uri", "lcc", "annotation", "conference", "event", "part")
        private val creatorLabels = mapOf(
            "z:translators" to "译者", "bib:contributors" to "贡献者", "z:bookauthors" to "原书作者",
            "z:serieseditors" to "丛书编辑", "z:reviewedauthors" to "被评作者", "z:recipients" to "收件人",
            "z:interviewees" to "受访者", "z:interviewers" to "采访者", "z:sponsors" to "发起人",
            "z:attorneys" to "律师", "z:directors" to "导演", "z:producers" to "制片人", "z:performers" to "表演者",
            "z:inventors" to "发明人", "z:programmers" to "程序员", "z:presenters" to "报告人",
            "z:artists" to "艺术家", "z:composers" to "作曲者", "z:cartographers" to "制图者",
            "z:podcasters" to "播客主持人", "z:hosts" to "主持人", "z:guests" to "嘉宾")
    }

    private fun Node.type() = value("z:itemtype").ifBlank { kind() }.lowercase()
    private fun Node.isNote() = type() in setOf("note", "memo")
    private fun Node.isFile() = type() == "attachment"
    private fun Node.literal() = text.ifBlank { value("rdf:value", "foaf:name", "vcard:fn") }.ifBlank { ref }
    private fun Node.tags() = g.values(this, "dc:subject", "z:tag").filter { it.kind() != "lcc" }
        .map { it.literal() }.filter { it.isNotBlank() }.distinct()
    private fun Node.file() = FileRecord(id, value("dc:title", "z:title"),
        g.pointers(this, "z:path").firstOrNull() ?: g.pointers(this, "link:link").firstOrNull()
            ?: id.takeIf { it.startsWith("files/") }.orEmpty(),
        value("link:type", "z:mimetype", "z:contenttype", "dc:format"), url())
    private fun Node.url() = value("z:url").ifBlank {
        g.values(this, "dc:identifier", "vcard:url").map { it.literal() }
            .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            ?: id.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()
    }
    private fun Node.memo() = MemoRecord(id, value("rdf:value", "z:note", "dc:description", "dc:title"), tags())
    private fun people(node: Node, vararg names: String) = g.values(node, *names).map { person ->
        val given = person.value("foaf:givenname", "foaf:firstname")
        val family = person.value("foaf:surname", "foaf:familyname", "foaf:lastname")
        if (given.isNotEmpty() && (family.firstOrNull()?.code ?: 0) in 0x3400..0x9fff) family + given
        else listOf(given, family).filter(String::isNotBlank).joinToString(" ").ifBlank { person.literal() }
    }.filter(String::isNotBlank).joinToString("；")

    private fun fields(node: Node, containers: List<Node>): Map<PaperField, String> {
        val result = linkedMapOf<PaperField, String>()
        fun put(key: PaperField, value: String?) {
            if (!value.isNullOrBlank()) result[key] = value.trim()
        }
        val journal = containers.firstOrNull { it.kind() !in setOf("series", "part") }
        val series = containers.firstOrNull { it.kind() == "series" }
        val publisher = g.values(node, "dc:publisher", "vcard:org").firstOrNull()
        val ids = (listOf(node) + containers).flatMap { parent ->
            g.values(parent, "dc:identifier").map { it.literal() } + parent.id
        }
        fun id(prefix: String): String {
            val marker = Regex("(?i)^($prefix|urn:$prefix)[ :]+")
            return ids.firstOrNull { marker.containsMatchIn(it) }?.replaceFirst(marker, "").orEmpty()
        }
        val kind = node.value("z:itemtype").ifBlank {
            when {
                node.isNote() -> "note"
                node.isFile() -> "attachment"
                node.kind() == "article" -> "journalArticle"
                else -> node.kind()
            }
        }
        put(TYPE, labels[kind] ?: kind)
        val creators = node.children.map { it.key }.distinct()
            .filter { it in creatorLabels || (it.startsWith("z:") && it.endsWith("s") && it != "z:authors") }
            .mapNotNull { role ->
                if (role !in creatorLabels && g.values(node, role).none { it.kind() == "person" }) return@mapNotNull null
                people(node, role).takeIf(String::isNotBlank)?.let { role to it }
            }.toMap()
        put(AUTHOR, people(node, "bib:authors", "dc:creator", "z:authors").ifBlank {
            node.value("z:author")
        }.ifBlank {
            listOf("z:inventors", "z:programmers", "z:directors", "z:presenters", "z:interviewees", "z:artists",
                "z:composers", "z:performers", "z:cartographers", "z:podcasters", "z:hosts", "z:sponsors")
                .firstNotNullOfOrNull { creators[it] }.orEmpty()
        })
        put(EDITOR, people(node, "bib:editors", "z:editors").ifBlank { journal?.let { people(it, "bib:editors") }.orEmpty() })
        put(DATE, node.value("dc:date", "dcterms:issued", "z:date", "z:issuedate"))
        put(PUBLICATION, node.value("z:publicationtitle", "z:proceedingstitle", "z:booktitle", "z:websitetitle",
            "z:conferencename").ifBlank { journal?.value("dc:title", "dcterms:alternative").orEmpty() }.ifBlank {
            g.values(node, "bib:presentedat").firstOrNull()?.value("dc:title").orEmpty()
        })
        put(DOI, node.value("z:doi", "prism:doi").ifBlank { id("DOI") }.ifBlank {
            node.url().takeIf { it.contains("doi.org/10.") }?.substringAfter("doi.org/").orEmpty()
        })
        put(ISSN, node.value("z:issn", "prism:issn").ifBlank { id("ISSN") })
        put(ISBN, node.value("z:isbn", "prism:isbn").ifBlank { id("ISBN") })
        put(ABSTRACT, node.value("dcterms:abstract", "z:abstractnote"))
        put(PUBLISHER, node.value("z:publisher", "z:institution", "z:university").ifBlank {
            publisher?.value("foaf:name", "vcard:organization-name").orEmpty().ifBlank { publisher?.literal().orEmpty() }
        })
        put(PLACE, node.value("z:place").ifBlank {
            publisher?.let { g.values(it, "vcard:adr").firstOrNull()?.value("vcard:locality", "vcard:label") }.orEmpty()
        })
        put(VOLUME, node.value("prism:volume", "z:volume").ifBlank { journal?.value("prism:volume").orEmpty() })
        put(ISSUE, node.value("prism:number", "z:issue").ifBlank { journal?.value("prism:number").orEmpty() })
        put(PAGES, node.value("bib:pages", "z:pages", "z:numpages"))
        put(SERIES, node.value("z:series", "z:seriestitle").ifBlank { series?.value("dc:title", "dcterms:alternative").orEmpty() })
        put(LANGUAGE, node.value("dc:language", "z:language"))
        put(CITATION, node.value("dcterms:bibliographiccitation", "z:citation"))
        put(KEYWORDS, node.value("z:keywords").ifBlank { node.tags().joinToString("，") })
        put(URL, node.url())
        val extras = linkedSetOf<String>()
        node.value("dc:coverage").takeIf { it.isNotBlank() }?.let { extras.add("馆藏位置  $it") }
        if (!node.isNote() && !node.isFile()) node.value("dc:description").takeIf { it.isNotBlank() }?.let(extras::add)
        node.value("z:extra").takeIf(String::isNotBlank)?.let(extras::add)
        val handled = setOf("z:path", "z:extra", "z:itemtype", "z:note", "z:displaytitle", "z:mimetype", "z:contenttype") +
            creators.keys
        for (entry in node.children + containers.flatMap { it.children }) {
            if (entry.key in handled || entry.key in setOf("dc:title", "dc:subject", "dc:description", "rdf:value")) continue
            if (entry.text.isNotBlank() && entry.text !in result.values &&
                (entry.key.startsWith("z:") || entry.key in setOf("dc:rights", "dc:type", "dc:source", "dcterms:datesubmitted",
                    "dcterms:dateaccepted", "dcterms:medium", "dcterms:alternative", "prism:edition")))
                extras.add(entry.key.substringAfter(':') + "  " + entry.text)
        }
        for ((key, names) in creators) {
            val role = creatorLabels[key] ?: key.substringAfter(':')
            extras.add("$role  $names")
        }
        fun extra(label: String, value: String?) {
            if (!value.isNullOrBlank() && value !in result.values) extras.add("$label  $value")
        }
        extra("章节", containers.firstOrNull { it.kind() == "part" }?.value("dc:title"))
        extra("丛书编号", series?.value("dc:identifier"))
        extra("丛书说明", series?.value("dc:description"))
        extra("会议名称", g.values(node, "bib:presentedat").firstOrNull()?.value("dc:title"))
        g.values(node, "dc:subject").filter { it.kind() == "lcc" }.forEach { extras.add("索书号  ${it.literal()}") }
        put(EXTRA, extras.joinToString("\n"))
        return result
    }

    private fun batch(): ZoteroBatch {
        val folders = g.roots.filter { it.type() == "collection" }.map {
            CollectionRecord(it.id, it.value("dc:title", "z:title").ifBlank { "未命名目录" },
                g.pointers(it, "dcterms:haspart", "z:haspart"))
        }
        fun links(node: Node) = g.values(node, "dcterms:isreferencedby", "link:link", "z:attachment",
            "z:annotation", "bib:memo", "z:notes")
        val children = g.roots.flatMap(::links).mapTo(hashSetOf()) { it.id }
        val containers = g.roots.flatMap { g.pointers(it, "dcterms:ispartof") }.toSet()
        val records = mutableListOf<PaperRecord>()
        for (node in g.roots) {
            if (node.type() in structural) continue
            if (node.id in children && (node.isNote() || node.isFile())) continue
            if (node.id in containers && node.value("z:itemtype").isBlank()) continue
            if (!node.isFile() && !node.isNote() && node.value("z:itemtype", "dc:title", "z:title").isBlank()) continue
            val parts = mutableListOf<Node>()
            var ref = node
            while (parts.size < 5) {
                ref = g.values(ref, "dcterms:ispartof").firstOrNull() ?: break
                if (ref === node || ref in parts) break
                parts.add(ref)
            }
            val fields = fields(node, parts)
            val linked = links(node)
            val nested = (linked + linked.flatMap(::links)).distinctBy { it.id }
            val files = if (node.isFile()) listOf(node) else nested.filter { it.isFile() }
            val memos = (if (node.isNote()) listOf(node) else nested.filter { it.isNote() }).map { it.memo() } +
                files.filter { it.value("dc:description", "z:note").isNotBlank() }.map { it.memo() }
            val title = node.value("dc:title", "z:title", "z:displaytitle").ifBlank {
                memos.firstOrNull()?.let {
                    val body = Jsoup.parseBodyFragment(it.html).body()
                    (body.selectFirst("h1,h2,h3,p")?.text()?.takeIf(String::isNotBlank) ?: body.text()).take(100)
                }.orEmpty()
            }.ifBlank { files.firstOrNull()?.file()?.path?.substringAfterLast('/').orEmpty() }.ifBlank { "未命名条目" }
            val marks = nested.filter { it.type() == "annotation" }.mapNotNull { mark ->
                ZoteroMark.fromRdf(mark.id, mark.value("z:annotationposition", "z:position"),
                    mark.value("z:annotationtext", "z:text", "rdf:value"), mark.value("z:annotationcomment", "dc:description"),
                    mark.value("z:annotationcolor", "z:color"))
            }
            records.add(PaperRecord(node.id, title, fields,
                (node.tags() + memos.flatMap { it.tags } + files.flatMap { it.tags() }).distinct(),
                (listOf(node) + files + nested).flatMap { g.pointers(it, "dc:relation") }.distinct(),
                files.map { it.file() }, memos, marks))
        }
        require(records.isNotEmpty() || folders.isNotEmpty()) { "未在 RDF 中找到 Zotero 文献、笔记或目录" }
        return ZoteroBatch(records, folders)
    }
}
