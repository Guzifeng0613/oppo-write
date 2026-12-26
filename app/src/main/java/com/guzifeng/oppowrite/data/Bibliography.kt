package com.guzifeng.oppowrite.data

import org.json.JSONArray
import org.json.JSONObject

/** The display order is shared by the editor, item inspector and citation preview. */
enum class PaperField(val label: String, val multiline: Boolean = false) {
    TITLE("标题", true), AUTHOR("作者", true), DATE("日期"), PUBLICATION("出版物"), TYPE("条目类型"),
    DOI("DOI"), KEYWORDS("关键词", true), ABSTRACT("摘要", true), VOLUME("卷次"), ISSUE("期号"),
    PAGES("页码"), PUBLISHER("出版社"), PLACE("出版地点"), URL("网址"), CITATION("引用", true),
    LANGUAGE("语言"), ISSN("ISSN"), ISBN("ISBN"), SERIES("丛书"), EDITOR("编辑"), EXTRA("备注", true)
}

/** Explicit, per-paper choices. No credentials or transient translation results live here. */
data class PaperReference(
    val title: Boolean = false,
    val abstract: Boolean = false,
    val keywords: Boolean = false,
    val terms: Map<String, String> = emptyMap()
) {
    val enabled get() = title || abstract || keywords || terms.isNotEmpty()
}

/** Additional local files supplied by a library import. Names never become filesystem paths. */
data class PaperAttachment(val name: String, val type: String, val path: String, val digest: String)

data class PaperMetadata(
    val fields: Map<PaperField, String> = emptyMap(),
    val tags: List<String> = emptyList(),
    val reference: PaperReference = PaperReference(),
    val extracted: Boolean = false,
    val zoteroIds: List<String> = emptyList(),
    val attachments: List<PaperAttachment> = emptyList(),
    val demo: Boolean = false
) {
    operator fun get(field: PaperField): String = fields[field].orEmpty()
    fun encode(): String {
        val values = JSONObject()
        fields.forEach { (field, value) ->
            if (field != PaperField.TITLE && value.isNotBlank()) values.put(field.name, value.trim())
        }
        return JSONObject()
            .put("fields", values)
            .put("tags", JSONArray(tags))
            .put("zoteroIds", JSONArray(zoteroIds))
            .put("attachments", JSONArray(attachments.map { asset -> JSONObject()
                .put("name", asset.name).put("type", asset.type)
                .put("path", asset.path).put("sha256", asset.digest) }))
            .put("extracted", extracted)
            .put("demo", demo)
            .put("reference", JSONObject()
                .put("title", reference.title)
                .put("abstract", reference.abstract)
                .put("keywords", reference.keywords)
                .put("terms", JSONObject(reference.terms)))
            .toString()
    }

    companion object {
        fun decode(encoded: String): PaperMetadata {
            val json = JSONObject(encoded)
            val fields = json.optJSONObject("fields") ?: JSONObject()
            val ref = json.optJSONObject("reference") ?: JSONObject()
            val terms = ref.optJSONObject("terms") ?: JSONObject()
            val tags = json.optJSONArray("tags") ?: JSONArray()
            return PaperMetadata(
                PaperField.entries.filter { it != PaperField.TITLE && fields.has(it.name) }
                    .associateWith { fields.getString(it.name) },
                (0 until tags.length()).map { tags.getString(it) },
                PaperReference(ref.optBoolean("title"), ref.optBoolean("abstract"), ref.optBoolean("keywords"),
                    terms.keys().asSequence().associateWith { terms.getString(it) }),
                json.optBoolean("extracted"),
                json.optJSONArray("zoteroIds")?.strings().orEmpty(),
                json.optJSONArray("attachments")?.let { assets ->
                    List(assets.length()) { i ->
                        val asset = assets.getJSONObject(i)
                        PaperAttachment(asset.getString("name"), asset.getString("type"),
                            asset.getString("path"), asset.getString("sha256"))
                    }
                }.orEmpty(),
                json.optBoolean("demo")
            )
        }

        /** A slash denotes a path. A parent tag also finds its descendants. */
        fun parseTags(input: String): List<String> = input.split(',', '，', ';', '；', '\n')
            .map { tag -> tag.split('/').map { it.trim().removePrefix("#").trim() }
                .filter(String::isNotBlank).joinToString("/") }
            .filter(String::isNotBlank).distinctBy { it.lowercase() }
    }

    fun matchesTag(tag: String) = tags.any { it.equals(tag, true) || it.startsWith("$tag/", true) }
}

fun PdfDocInfo.fields() = metadata.fields + (PaperField.TITLE to title)

fun PdfDocInfo.citation(): String {
    val m = metadata
    if (m[PaperField.CITATION].isNotBlank()) return m[PaperField.CITATION]
    val issue = m[PaperField.ISSUE].takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()
    val publication = listOf(m[PaperField.PUBLICATION].ifBlank { m[PaperField.PUBLISHER] },
        m[PaperField.DATE], m[PaperField.VOLUME] + issue, m[PaperField.PAGES])
        .filter { it.isNotBlank() }.joinToString(", ")
    return listOf(m[PaperField.AUTHOR], title, publication, m[PaperField.DOI].takeIf(String::isNotBlank)
        ?.let { "https://doi.org/$it" } ?: m[PaperField.URL]).filter(String::isNotBlank).joinToString(". ")
}

internal enum class TrashKind(val label: String) {
    PAPER("文献"), FOLDER("目录"), NOTE("批注"), IMAGE("图片"), SEARCH("搜索")
}

internal data class TrashItem(
    val kind: TrashKind, val id: String, val document: String, val label: String, val deletedAt: Long
)

internal data class LibraryData(
    val documents: List<PdfDocInfo>,
    val folders: List<Folder>,
    val trash: List<TrashItem>,
    val notes: Map<String, Int>,
    val searches: List<SavedSearch>
)

internal data class SavedSearch(val name: String, val query: String, val tags: List<String>, val folder: Long)
