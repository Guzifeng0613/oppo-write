package com.guzifeng.oppowrite.zotero

import android.content.ContentValues
import android.graphics.RectF
import android.text.TextUtils
import com.guzifeng.oppowrite.pdf.PdfEngine
import java.io.File
import com.guzifeng.oppowrite.data.*
import org.json.JSONArray

/** Apply the graph in a single transaction. Never replace a local note or resurrect a trashed record. */
internal class ZoteroWriter(private val db: IndexDatabase, private val report: ZoteroReport) {
    private val sql = db.writableDatabase
    private val docs = db.readDocuments(includeTrash = true).associateBy { it.docHash }.toMutableMap()
    private val identifiers = mutableMapOf<String, String>().apply {
        docs.values.forEach { doc -> doc.metadata.zoteroIds.forEach { put(it, doc.docHash) } }
    }
    private val deleted = db.trashItems().filter { it.kind == TrashKind.PAPER }.mapTo(hashSetOf()) { it.id }

    private fun collections(items: List<CollectionRecord>, root: Long): Map<String, List<Long>> {
        val existing = db.folders()
        require(root == 0L || existing.any { it.id == root }) { "目标目录已变更，请重新选择" }
        val byName = existing.associate { (it.parent to it.name.lowercase()) to it.id }.toMutableMap()
        val byId = items.associateBy { it.id }
        val parents = mutableMapOf<String, String>()
        items.forEach { parent -> parent.members.filter { it in byId }.forEach { parents.putIfAbsent(it, parent.id) } }
        val ids = mutableMapOf<String, Long>()
        val visiting = mutableSetOf<String>()
        fun resolve(item: CollectionRecord): Long {
            ids[item.id]?.let { return it }
            require(visiting.size < 100 && visiting.add(item.id)) { "Zotero 目录层级过深或存在循环引用" }
            val parent = parents[item.id]?.let { resolve(byId.getValue(it)) } ?: root
            val name = item.name.trim().take(120)
            val id = byName.getOrPut(parent to name.lowercase()) {
                report.collections++
                sql.insertOrThrow("folders", null, ContentValues().apply {
                    put("parent", parent)
                    put("name", name)
                })
            }
            visiting.remove(item.id)
            ids[item.id] = id
            return id
        }
        val membership = mutableMapOf<String, MutableList<Long>>()
        for (item in items) {
            val parent = resolve(item)
            for (member in item.members) {
                if (member !in byId) membership.getOrPut(member) { mutableListOf() }.add(parent)
            }
        }
        return membership
    }

    fun save(folders: List<CollectionRecord>, papers: List<StagedPaper>, parent: Long) {
        val membership = collections(folders, parent)
        val byResource = mutableMapOf<String, String>()
        val links = mutableListOf<Pair<String, String>>()
        for (paper in papers) {
            val source = paper.source
            val targets = (membership[source.id].orEmpty() + membership[paper.fileId].orEmpty())
                .ifEmpty { listOf(parent) }.filter { it != 0L }
            val hash = savePaper(paper, targets)
            if (paper.primary) {
                byResource[source.id] = hash
                source.notes.forEach { byResource[it.id] = hash }
                source.files.forEach { byResource.putIfAbsent(it.id, hash) }
            } else links.add(hash to source.id)
            paper.fileId?.let { byResource[it] = hash }
            source.related.forEach { links.add(hash to it) }
        }
        links.forEach { (hash, ref) -> byResource[ref]?.let { link(hash, it) } }
    }

    private fun link(a: String, b: String) {
        if (a != b) sql.execSQL("INSERT OR IGNORE INTO related VALUES(?,?)", arrayOf(minOf(a, b), maxOf(a, b)))
    }

    /** A later import of files/ can turn a metadata-only entry into a paper without losing edits. */
    private fun attach(old: PdfDocInfo, hash: String) {
        val from = old.docHash
        check(!old.hasPdf && hash != from)
        val related = sql.rawQuery("SELECT first_hash,second_hash FROM related WHERE first_hash=? OR second_hash=?",
            arrayOf(from, from)).use { c -> buildList {
            while (c.moveToNext()) add(if (c.getString(0) == from) c.getString(1) else c.getString(0))
        } }
        sql.delete("related", "first_hash=? OR second_hash=?", arrayOf(from, from))
        related.forEach { link(hash, it) }
        if (hash in docs) {
            sql.execSQL("UPDATE ink_index SET seq_no=seq_no+? WHERE doc_hash=?",
                arrayOf<Any>(db.nextSeqNo(hash) - 1, from))
        }
        for (table in listOf("ink_index", "trash")) {
            sql.execSQL("UPDATE $table SET doc_hash=? WHERE doc_hash=?", arrayOf(hash, from))
        }
        sql.execSQL("UPDATE OR IGNORE term_pairs SET doc_hash=? WHERE doc_hash=?", arrayOf(hash, from))
        sql.delete("term_pairs", "doc_hash=?", arrayOf(from))
        sql.delete("memberships", "doc_hash=?", arrayOf(from))
        sql.delete("documents", "doc_hash=?", arrayOf(from))
        docs.remove(from)
        old.metadata.zoteroIds.forEach { identifiers[it] = hash }
    }

    private fun savePaper(paper: StagedPaper, targets: List<Long>): String {
        val item = paper.source
        val originalKey = paper.original?.let { "pdf:$it" }
        val fromRdf = docs[identifiers[paper.key]]
        val fromPdf = docs[identifiers[originalKey]] ?: docs[paper.digest]
        val previous = fromRdf ?: fromPdf
        if (previous?.docHash in deleted || fromPdf?.docHash in deleted) {
            report.recycled++
            return if (previous?.docHash in deleted) checkNotNull(previous).docHash else checkNotNull(fromPdf).docHash
        }
        // Zotero may keep the same RDF item ID when its PDF is replaced. Never put geometry from
        // a different edition on an existing page. The original file ID survives PDFBox re-saves.
        if (fromRdf?.hasPdf == true && paper.digest != null && fromPdf?.docHash != fromRdf.docHash &&
            paper.digest != fromRdf.docHash && originalKey != null && originalKey !in fromRdf.metadata.zoteroIds) {
            val version = stableId("${paper.key}:version:$originalKey")
            if (version !in identifiers && fromPdf == null) report.revisions++
            val revised = savePaper(paper.copy(key = version, title = "${paper.title} · 其他版本"), targets)
            link(fromRdf.docHash, revised)
            return revised
        }
        val hash = when {
            fromRdf?.hasPdf == true -> fromRdf.docHash
            fromPdf != null -> fromPdf.docHash
            paper.digest != null -> paper.digest
            else -> paper.key
        }
        if (fromRdf != null && !fromRdf.hasPdf && fromRdf.docHash != hash) attach(fromRdf, hash)
        val saved = docs[hash]
        val before = previous?.metadata ?: PaperMetadata()
        val others = saved?.metadata ?: PaperMetadata()
        val ids = (before.zoteroIds + others.zoteroIds + listOfNotNull(paper.key, originalKey)).distinct()
        val assets = (before.attachments + others.attachments).distinctBy { it.digest to it.name }
            .associateByTo(linkedMapOf()) { it.digest to it.name }
        for (asset in paper.assets) {
            val key = asset.digest to asset.name
            val old = assets[key]
            if (old == null || !File(old.path).isFile) {
                assets[key] = asset
                if (old == null) report.attachments++ else report.repaired++
            }
        }
        val metadata = before.copy(
            fields = item.fields + others.fields + before.fields,
            tags = (before.tags + others.tags + item.tags).distinctBy { it.lowercase() },
            reference = if (before.reference.enabled) before.reference else others.reference,
            extracted = others.extracted, zoteroIds = ids, attachments = assets.values.toList(), demo = before.demo || others.demo
        )
        require(metadata.encode().toByteArray().size <= 1_600_000) { "条目信息超出本机存储限制，请拆分后重试" }
        val groups = (previous?.collections.orEmpty() + saved?.collections.orEmpty() + targets).toList()
        // This key also ties the page geometry, handwriting and archive checksums to the PDF.
        // A missing file may be repaired only by an identical reading copy.
        val path = saved?.filePath.orEmpty()
        val pdfPath = when {
            path.isBlank() -> paper.pdf?.file?.absolutePath.orEmpty()
            paper.pdf != null && paper.digest == hash && !File(path).isFile -> {
                report.repaired++
                paper.pdf.file.absolutePath
            }
            else -> path
        }
        val doc = (saved ?: previous ?: PdfDocInfo(hash, paper.title, "", 0)).copy(
            docHash = hash, title = previous?.title ?: paper.title, metadata = metadata,
            filePath = pdfPath,
            pageCount = saved?.pageCount?.takeIf { it > 0 } ?: paper.pdf?.pages ?: 0,
            folderId = groups.firstOrNull() ?: 0, otherFolders = groups.drop(1).toSet()
        )
        db.upsertDoc(doc)
        sql.setCollections(hash, groups)
        docs[hash] = doc
        ids.forEach { identifiers[it] = hash }
        if (previous != null) report.existing++ else report.added++
        if (saved?.hasPdf != true && doc.hasPdf) report.attached++

        saveNotes(paper, doc)
        if (saved?.hasPdf != true && paper.pdf != null) {
            for ((page, strokes) in paper.pdf.ink) {
                db.savePageInk(hash, page, strokes)
                report.strokes += strokes.size
            }
        }
        return hash
    }

    private fun saveNotes(paper: StagedPaper, doc: PdfDocInfo) {
        var sequence = db.nextSeqNo(doc.docHash)
        fun insert(key: String, title: String, html: String, images: List<String>, color: Int,
                   page: Int = 0, quads: List<RectF> = emptyList()) {
            val id = "z-" + stableId("${paper.key}:$key")
            val original = sql.rawQuery("SELECT images_json,quads_json FROM ink_index WHERE index_id=?", arrayOf(id))
                .use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
            if (original != null) {
                // Supply previously missing data, without touching user edits to the rich text or colour.
                if (images.isNotEmpty() && !imageWasRemoved(id)) {
                    val old = JSONArray(original.first).strings()
                    val present = old.filter { File(it).isFile }
                    val digests = present.mapTo(hashSetOf()) { PdfEngine.computeSha256(File(it)) }
                    val added = images.filter { digests.add(PdfEngine.computeSha256(File(it))) }
                    if (added.isNotEmpty()) {
                        val restored = added.iterator()
                        val updated = old.map { path ->
                            if (path !in present && restored.hasNext()) {
                                report.repaired++
                                restored.next()
                            } else path
                        } + restored.asSequence().toList()
                        sql.execSQL("UPDATE ink_index SET images_json=? WHERE index_id=?",
                            arrayOf(JSONArray(updated).toString(), id))
                    }
                }
                if (quads.isNotEmpty() && original.second == "[]") {
                    sql.execSQL("UPDATE ink_index SET page_index=?, quads_json=? WHERE index_id=?",
                        arrayOf<Any>(page, IndexDatabase.encodeQuads(quads), id))
                    report.highlights++
                }
                return
            }
            require(html.toByteArray().size < 1_500_000) { "单条富文本笔记过长，请在 Zotero 中拆分后重试" }
            db.upsertIndex(InkIndex(indexId = id, docHash = doc.docHash, seqNo = sequence++, pageIndex = page,
                color = color, quads = quads, quotedText = title, noteRichHtml = html,
                imagePaths = images.toMutableList(), lastFormat = NoteFormat.RICH))
            if (quads.isNotEmpty()) report.highlights++ else report.notes++
        }
        for ((memo, images) in paper.notes) {
            insert("memo:${memo.id}", memo.title, memo.html, images, memo.marks.firstOrNull()?.color ?: HighlightColors.yellow)
        }
        for (mark in paper.pdf?.highlights.orEmpty()) {
            if (mark.page !in 0 until doc.pageCount) continue
            val text = mark.quote.ifBlank { if (mark.quads.isEmpty()) "第 ${mark.page + 1} 页批注" else "荧光标记" }
            val html = if (mark.comment.isEmpty()) "" else "<p>${TextUtils.htmlEncode(mark.comment).replace("\n", "<br>")}</p>"
            insert("mark:${mark.key}", text, html, emptyList(), mark.color, mark.page, mark.quads)
        }
        val included = paper.notes.flatMap { it.memo.marks }.mapTo(hashSetOf()) { it.key }
        for (mark in paper.marks) {
            report.unplaced++
            if (mark.key in included && mark.comment.isBlank()) continue
            val text = mark.quote.ifBlank { "Zotero 摘录" }
            val html = "<blockquote>${TextUtils.htmlEncode(text)}</blockquote><p>${TextUtils.htmlEncode(mark.comment)}</p>"
            insert("mark:${mark.key}", text, html, emptyList(), mark.color)
        }
    }

    private fun imageWasRemoved(id: String) = sql.rawQuery(
        "SELECT 1 FROM trash WHERE kind='IMAGE' AND instr(payload,?)>0 LIMIT 1", arrayOf(id)
    ).use { it.moveToFirst() }
}
