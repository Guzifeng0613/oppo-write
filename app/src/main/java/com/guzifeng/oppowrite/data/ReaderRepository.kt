package com.guzifeng.oppowrite.data

import android.content.Context
import android.net.Uri
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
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
        val strokesMap: Map<Int, MutableList<InkStroke>>
    )

    fun open(source: Source): OpenDocument {
        val existing = when (source) {
            Source.Recent -> db.listDocs().firstOrNull { File(it.filePath).isFile }
            is Source.Existing -> source.info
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
            val hash = PdfEngine.computeSha256(input)
            val saved = db.getDoc(hash)
            val local = if (source is Source.Import && saved != null && File(saved.filePath).isFile)
                File(saved.filePath) else input
            val doc = PdfEngine.open(local)
            try {
                val count = doc.pageCount
                val info = PdfDocInfo(
                    docHash = hash,
                    title = saved?.title?.takeIf { it.isNotBlank() } ?: title,
                    filePath = local.absolutePath,
                    pageCount = count,
                    lastPage = (saved?.lastPage ?: 0).coerceIn(0, count - 1),
                    lastScale = saved?.lastScale ?: 1f,
                    zoomFactor = (saved?.zoomFactor ?: 1f).coerceIn(0.6f, 3.2f),
                    offsetPt = saved?.offsetPt ?: 0f,
                    folderId = saved?.folderId ?: (source as? Source.Import)?.folderId ?: 0L
                )
                val sizes = Array(count) { page -> PdfEngine.pageSizePt(doc, page) }
                val result = OpenDocument(doc, info, db.getIndexes(hash), sizes, db.getDocumentInk(hash))
                db.upsertDoc(info)
                if (local == input) discardCopy = false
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
