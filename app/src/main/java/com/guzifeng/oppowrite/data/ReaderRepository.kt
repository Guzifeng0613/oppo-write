package com.guzifeng.oppowrite.data

import android.content.Context
import android.net.Uri
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.PaperExtractor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** All entry points share one document identity and the same SQLite records. Called on IO. */
internal class ReaderRepository(context: Context) {
    private val app = context.applicationContext
    private val db = IndexDatabase.get(app)

    sealed interface Source {
        data object Recent : Source
        data object Demo : Source
        data class Existing(val info: PdfDocInfo) : Source
        data class Import(val uri: Uri, val folderId: Long = 0) : Source
    }

    class OpenDocument(
        val doc: PdfDoc,
        val info: PdfDocInfo,
        val savedIndexes: List<InkIndex>,
        val sizes: Array<Pair<Float, Float>>,
        val strokesMap: Map<Int, MutableList<InkStroke>>,
        val index: ReaderIndex
    )

    fun open(source: Source): OpenDocument {
        val existing = when (source) {
            Source.Recent -> db.listDocs().firstOrNull { File(it.filePath).isFile }
            // Restores always assign new private paths. The demo button must still reach the same notes.
            Source.Demo -> db.readDocuments(includeTrash = true).firstOrNull { it.hasPdf && it.metadata.demo }
                ?.also { require(!db.isTrashed(it.docHash)) { "演示论文在回收站中，请先还原" } }
            is Source.Existing -> requireNotNull(db.getDoc(source.info.docHash)) { "文献已移至回收站" }
            else -> null
        }
        val (input, title) = when {
            existing != null -> File(existing.filePath) to existing.title
            source is Source.Import -> PdfEngine.copyImport(app, source.uri)
            else -> {
                val demo = File(app.filesDir, "demo/attention_is_all_you_need_demo.pdf")
                // Regenerating a PDF changes its hash and detaches notes from the demo.
                if (demo.length() == 0L) DemoPdfGenerator.generate(app, demo)
                demo to "Attention Is All You Need（演示论文）"
            }
        }
        var discardCopy = source is Source.Import
        try {
            val cache = existing?.let { runCatching {
                JSONObject(db.cached(it.docHash, "geometry:1") ?: return@runCatching null)
            }.getOrNull() }?.takeIf { it.optLong("size") == input.length() && it.optLong("modified") == input.lastModified() }
            val hash = if (cache != null && existing != null) existing.docHash else PdfEngine.computeSha256(input)
            require(!db.isTrashed(hash)) { "该文献在回收站中，请先还原" }
            val saved = db.getDoc(hash)
            val local = if (source is Source.Import && saved != null && File(saved.filePath).isFile)
                File(saved.filePath) else input
            val doc = PdfEngine.open(local, warmPages = if (cache == null) 24 else 0)
            try {
                val count = doc.pageCount
                val previous = saved?.metadata ?: PaperMetadata()
                val extracted = if (previous.extracted) emptyMap()
                    else runCatching { PaperExtractor.extract(doc) }.getOrDefault(emptyMap())
                val fields = (extracted - PaperField.TITLE) + previous.fields
                val info = PdfDocInfo(
                    docHash = hash,
                    title = saved?.title?.takeIf { it.isNotBlank() }
                        ?: extracted[PaperField.TITLE]?.takeIf { source is Source.Import } ?: title,
                    filePath = local.absolutePath,
                    pageCount = count,
                    lastPage = (saved?.lastPage ?: 0).coerceIn(0, count - 1),
                    lastScale = saved?.lastScale ?: 1f,
                    zoomFactor = (saved?.zoomFactor ?: 1f).coerceIn(0.6f, 3.2f),
                    offsetPt = saved?.offsetPt ?: 0f,
                    folderId = saved?.folderId ?: (source as? Source.Import)?.folderId ?: 0L,
                    metadata = previous.copy(fields = fields, extracted = true,
                        demo = previous.demo || source == Source.Demo || local.parentFile == File(app.filesDir, "demo")),
                    addedAt = saved?.addedAt ?: System.currentTimeMillis(),
                    otherFolders = saved?.otherFolders.orEmpty(), related = saved?.related.orEmpty()
                )
                val stored = cache?.optJSONArray("pages")?.takeIf { it.length() == 2 * count }
                val sizes = Array(count) { page ->
                    if (stored != null) {
                        val size = stored.getDouble(2 * page).toFloat() to stored.getDouble(2 * page + 1).toFloat()
                        doc.session.pageSizes[page] = size
                        size
                    } else PdfEngine.pageSizePt(doc, page)
                }
                val result = OpenDocument(doc, info, db.getIndexes(hash), sizes, db.getDocumentInk(hash),
                    ReaderIndex.load(db, hash, count))
                db.upsertDoc(info)
                if (local == input) discardCopy = false
                if (stored == null && count <= 24000) runCatching {
                    val pages = JSONArray()
                    sizes.forEach { pages.put(it.first.toDouble()).put(it.second.toDouble()) }
                    db.cache(hash, "geometry:1", JSONObject().put("size", local.length())
                        .put("modified", local.lastModified()).put("pages", pages).toString())
                }
                return result
            } catch (error: Throwable) {
                PdfEngine.closeDoc(doc)
                throw error
            }
        } finally {
            if (discardCopy) input.delete()
        }
    }
}
