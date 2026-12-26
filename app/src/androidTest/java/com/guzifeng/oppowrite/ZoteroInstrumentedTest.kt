package com.guzifeng.oppowrite

import android.graphics.RectF
import android.text.Html
import android.text.style.BackgroundColorSpan
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.appendAnnotations
import com.guzifeng.oppowrite.zotero.ZoteroImporter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ZoteroInstrumentedTest {
    @Test fun importContentUriAndReadRealPdfWithEditableHighlights() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        PdfEngine.init(app)
        val key = UUID.randomUUID().toString()
        val input = File(app.cacheDir, "$key.pdf")
        val zip = File(app.filesDir, "imported_pdfs/$key.zip").apply { parentFile!!.mkdirs() }
        val db = IndexDatabase.get(app)
        val sql = db.writableDatabase
        sql.beginTransaction()
        val before = sql.libraryFiles()
        try {
            DemoPdfGenerator.generate(app, input)
            val xml = """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
               xmlns:d="http://purl.org/dc/elements/1.1/" xmlns:t="http://purl.org/dc/terms/"
               xmlns:z="http://www.zotero.org/namespaces/export#" xmlns:b="http://purl.org/net/biblio#"
               xmlns:l="http://purl.org/rss/1.0/modules/link/">
              <b:Article rdf:about="#$key"><z:itemType>journalArticle</z:itemType><d:title>$key</d:title>
                <t:isReferencedBy><b:Memo><rdf:value><![CDATA[<h2>文献精读</h2>
                  <p><span class="highlight" style="background-color:#a28ae5"
                    data-annotation='{"annotationKey":"paper-title","pageLabel":"365"}'>Attention Is All You Need</span>
                  <b>独立的批注</b></p>]]></rdf:value></b:Memo></t:isReferencedBy>
                <l:link><z:Attachment><l:type>application/pdf</l:type><z:path rdf:resource="files/1/a.pdf"/></z:Attachment></l:link>
              </b:Article>
            </rdf:RDF>"""
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("Export.rdf"))
                out.write(xml.toByteArray())
                out.closeEntry()
                out.putNextEntry(ZipEntry("files/1/a.pdf"))
                val copy = File(app.cacheDir, "$key-marked.pdf")
                try {
                    PDDocument.load(input).use { pdf ->
                        pdf.documentInformation.subject = key
                        pdf.appendAnnotations(listOf(InkIndex(docHash = key, pageIndex = 2, seqNo = 1,
                            color = HighlightColors.palette[2], quads = listOf(RectF(50f, 70f, 150f, 93f)),
                            noteText = "仅在原始 PDF 内的批注")), emptyMap())
                        pdf.save(copy)
                    }
                    copy.inputStream().use { it.copyTo(out) }
                } finally {
                    copy.delete()
                }
                out.closeEntry()
            }
            val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", zip)
            val result = ZoteroImporter.importUri(app, uri, false)
            assertEquals(result.details(), 1, result.attached)
            assertEquals(result.details(), 2, result.highlights)
            val paper = db.listDocs().single { it.title == key }
            val opened = ReaderRepository(app).open(ReaderRepository.Source.Existing(paper))
            try {
                assertEquals(4, opened.info.pageCount)
                val items = db.getIndexes(paper.docHash)
                val html = items.single { it.quads.isEmpty() }.noteRichHtml
                val rich = Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)
                assertEquals(HighlightColors.palette[4],
                    rich.getSpans(0, rich.length, BackgroundColorSpan::class.java).single().backgroundColor)
                assertTrue(items.any { it.color == HighlightColors.palette[4] && it.pageIndex == 0 && it.quads.isNotEmpty() })
                val embedded = items.single { it.pageIndex == 2 }
                assertEquals(HighlightColors.palette[2], embedded.color)
                assertTrue(embedded.richText().contains("仅在原始 PDF 内的批注"))
            } finally {
                PdfEngine.closeDoc(opened.doc)
            }
            assertEquals(0, ZoteroImporter.importUri(app, uri, false).highlights)
        } finally {
            // Roll back the test transaction and drop only the files staged for this fixture.
            val added = sql.libraryFiles() - before
            sql.endTransaction()
            app.removeOrphans(added)
            input.delete()
            zip.delete()
        }
    }
}
