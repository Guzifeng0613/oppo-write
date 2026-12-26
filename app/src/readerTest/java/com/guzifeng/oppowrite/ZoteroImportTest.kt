package com.guzifeng.oppowrite

import android.graphics.RectF
import android.text.Html
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.data.PaperField.*
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.appendAnnotations
import com.guzifeng.oppowrite.zotero.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ZoteroImportTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db get() = IndexDatabase.get(app)
    private val zip get() = File(app.cacheDir, "export.zip")
    private val rdf get() = File(app.cacheDir, "export.rdf").apply { writeText(ZoteroFixture.rdf) }

    @Before fun isolate() {
        IndexDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        PdfEngine.init(app)
    }

    @After fun close() = db.close()

    @Test fun graphReferencesRdfContainersInlineNodesAndHtml() {
        val batch = ZoteroRdf.read(ZoteroFixture.rdf.byteInputStream())
        assertEquals(2, batch.papers.size)
        assertEquals(2, batch.collections.size)
        val article = batch.papers.first()
        assertEquals("Learning & Memory", article.title)
        assertEquals(2, article.files.size)
        assertEquals("王明；Ada North", article.fields[AUTHOR])
        assertEquals("期刊论文", article.fields[TYPE])
        assertEquals("示例出版社", article.fields[PUBLISHER])
        assertEquals("上海", article.fields[PLACE])
        assertEquals("Journal of Learning", article.fields[PUBLICATION])
        assertEquals("21", article.fields[VOLUME])
        assertEquals("6", article.fields[ISSUE])
        assertEquals("1–10", article.fields[PAGES])
        assertEquals("1800-0001", article.fields[ISSN])
        assertEquals("10.1234/sample", article.fields[DOI])
        assertEquals("如何复习", article.fields[ABSTRACT])
        assertEquals("https://example.org/journal", article.fields[URL])
        assertEquals(listOf("认知/学习", "记忆"), article.tags)
        val memo = ZoteroNotes.convert(article.notes.single())
        assertFalse(memo.html.contains("javascript") || memo.html.contains("blocked"))
        val spanned = Html.fromHtml(memo.html, Html.FROM_HTML_MODE_COMPACT)
        assertTrue(spanned.getSpans(0, spanned.length, StyleSpan::class.java).size >= 2)
        assertEquals(HighlightColors.palette[3],
            spanned.getSpans(0, spanned.length, BackgroundColorSpan::class.java).single().backgroundColor)
        assertEquals("Study design", memo.marks.single().quote)
        val standalone = batch.papers.last()
        assertEquals("独立笔记", standalone.fields[TYPE])
        assertTrue(standalone.notes.single().html.contains("<h2>独立研究笔记"))
    }

    @Test fun numberedCreatorsAndSeriesDetailsAreRetainedWithRichText() {
        val xml = ZoteroFixture.rdf
            .replace(Regex("<bib:authors>[\\s\\S]*?</bib:authors>"), """
                <bib:authors rdf:nodeID="people"/>
                <z:translators><rdf:Seq><rdf:li rdf:nodeID="author"/></rdf:Seq></z:translators>
                <z:seriesEditors><rdf:Seq><rdf:li><foaf:Person><foaf:name>课程组</foaf:name></foaf:Person></rdf:li></rdf:Seq></z:seriesEditors>
                <z:extra>项目编号 027</z:extra>""")
            .replace("</bib:Journal>", """
                <dcterms:isPartOf rdf:resource="#series"/></bib:Journal>
                <bib:Series rdf:about="#series"><dc:title>认知科学</dc:title>
                <dc:identifier>12</dc:identifier><dc:description>特别篇</dc:description></bib:Series>
                <rdf:Description rdf:nodeID="people">
                <rdf:type rdf:resource="http://www.w3.org/1999/02/22-rdf-syntax-ns#Seq"/>
                <rdf:_2 rdf:nodeID="author"/>
                <rdf:_1><foaf:Person><foaf:name>研究小组</foaf:name></foaf:Person></rdf:_1></rdf:Description>""")
        val source = ZoteroFixture.zip(zip, xml)
        ZoteroImporter.importFile(app, source)
        val item = db.listDocs().single { it.hasPdf }
        assertEquals("研究小组；Ada North", item.metadata[AUTHOR])
        assertEquals("认知科学", item.metadata[SERIES])
        val extras = item.metadata[EXTRA].lines()
        for (entry in listOf("译者  Ada North", "丛书编辑  课程组", "丛书编号  12", "丛书说明  特别篇", "项目编号 027"))
            assertEquals(extras.toString(), 1, extras.count { entry in it })
        assertTrue(db.getIndexes(item.docHash).any { it.richText().contains("研究问题") })
    }

    @Test fun xmlLiteralRichNotesKeepTheirBodyPaletteAndPublisherLocation() {
        val xml = ZoteroFixture.rdf
            .replace("<dc:publisher>", "<dc:coverage>藏书室 B</dc:coverage><dc:publisher>")
            .replace("<dc:identifier>ISSN 1800-0001</dc:identifier>", "")
            .replace(Regex("<rdf:value>&lt;h2&gt;独立研究笔记.*?</rdf:value>"), """
                <dc:title>另附标题</dc:title><rdf:value rdf:parseType="Literal">
                <div xmlns="http://www.w3.org/1999/xhtml"><p>首段 <b>正文</b></p>
                <p><span class="highlight" style="background-color: #e56eee80">导入色 &amp; 注释</span></p>
                <script>blocked()</script><img src="files/2/chart.png" onerror="blocked()"/></div></rdf:value>""")
        val batch = ZoteroRdf.read(xml.byteInputStream())
        val fields = batch.papers.first().fields
        assertEquals("上海", fields[PLACE])
        assertTrue(fields[EXTRA].orEmpty().contains("藏书室 B"))
        assertEquals("1800-0001", fields[ISSN])
        val standalone = batch.papers.last()
        assertEquals("另附标题", standalone.title)
        val memo = ZoteroNotes.convert(standalone.notes.single())
        assertEquals(listOf("files/2/chart.png"), memo.images)
        assertFalse(memo.html.contains("blocked"))
        val text = Html.fromHtml(memo.html, Html.FROM_HTML_MODE_COMPACT)
        assertTrue(text.contains("首段 正文"))
        assertTrue(text.contains("导入色 & 注释"))
        assertTrue(text.getSpans(0, text.length, StyleSpan::class.java).isNotEmpty())
        assertEquals(HighlightColors.palette[5],
            text.getSpans(0, text.length, BackgroundColorSpan::class.java).single().backgroundColor)
    }

    @Test fun aPrintedPageLabelIsResolvedOnlyByThePdfLabelMap() {
        val paper = File(app.cacheDir, "paginated.pdf")
        PDDocument().use { pdf ->
            repeat(2) { pdf.addPage(com.tom_roush.pdfbox.pdmodel.PDPage()) }
            val labels = com.tom_roush.pdfbox.pdmodel.common.PDPageLabels(pdf)
            labels.setLabelItem(0, com.tom_roush.pdfbox.pdmodel.common.PDPageLabelRange().apply {
                style = com.tom_roush.pdfbox.pdmodel.common.PDPageLabelRange.STYLE_DECIMAL
                start = 364
            })
            pdf.documentCatalog.pageLabels = labels
            pdf.save(paper)
        }
        val quotation = """<span class="highlight" data-annotation='{"pageLabel":"365","color":"#ff6666",
            "position":{"rects":[[45,200,122,220]]}}'>Citation</span>"""
        val mark = ZoteroNotes.convert(MemoRecord("a", quotation, emptyList())).marks.single()
        assertNull(mark.page)
        val unresolved = mark.copy(key = "b", pageLabel = "1")
        val imported = ZoteroPdf.read(paper, { error("PDF with no embedded marks must not be rewritten") },
            listOf(mark, unresolved))
        assertEquals(1, imported.highlights.single().page)
        assertEquals(HighlightColors.palette[1], imported.highlights.single().color)
        assertEquals(listOf(unresolved), imported.unplaced)
    }

    @Test fun replacingAnAttachmentDoesNotReanchorOrOverwriteThePreviousEdition() {
        val initialBytes = ZoteroFixture.pdf()
        ZoteroImporter.importFile(app, ZoteroFixture.zip(zip, paper = initialBytes))
        val original = db.listDocs().single { it.hasPdf }
        val localMark = db.getIndexes(original.docHash).single { it.pageIndex == 1 }
        db.upsertIndex(localMark.copy(noteRichHtml = "<b>初版页边批注</b>"))
        val revision = java.io.ByteArrayOutputStream().also { out ->
            PDDocument().use { pdf ->
                pdf.addPage(com.tom_roush.pdfbox.pdmodel.PDPage())
                pdf.save(out)
            }
        }.toByteArray()
        val updated = ZoteroFixture.rdf.replace("Study design", "New chapter")
        val incoming = ZoteroFixture.zip(zip, updated, revision)
        val result = ZoteroImporter.importFile(app, incoming)
        assertEquals(result.details(), 1, result.revisions)
        val other = db.listDocs().single { it.pageCount == 1 }
        assertTrue(other.docHash in db.getDoc(original.docHash)!!.related)
        assertEquals(original.collections, other.collections)
        assertEquals("初版页边批注", db.getIndexes(original.docHash).single { it.pageIndex == 1 }.richText())
        assertFalse(db.getIndexes(original.docHash).any { "New chapter" in it.quotedText })
        assertTrue(db.getIndexes(other.docHash).single { it.quads.isNotEmpty() }.quotedText == "New chapter")
        val repeated = ZoteroImporter.importFile(app, incoming)
        assertEquals(0, repeated.added + repeated.revisions + repeated.highlights + repeated.notes)
        val oldAgain = ZoteroImporter.importFile(app, ZoteroFixture.zip(zip, paper = initialBytes))
        assertEquals(0, oldAgain.added + oldAgain.highlights + oldAgain.notes)
        assertEquals(2, db.listDocs().count { it.hasPdf })
    }

    @Test fun zipConvertsMarksWithoutDoublingAndSurvivesFullRestore() {
        val file = ZoteroFixture.zip(zip)
        val result = ZoteroImporter.importFile(app, file)
        assertEquals(result.details(), 2, result.added)
        assertEquals(result.details(), 2, result.notes)
        assertEquals(result.details(), 1, result.attached)
        assertEquals(result.details(), 2, result.highlights)
        assertEquals(result.details(), 1, result.strokes)
        assertTrue(result.details(), result.missing.isEmpty())
        fun verify() {
            val article = db.listDocs().single { it.hasPdf }
            val note = db.listDocs().single { !it.hasPdf }
            assertEquals(setOf(note.docHash), article.related)
            assertEquals(setOf(article.docHash), note.related)
            assertEquals(db.folders().map { it.id }.toSet(), article.collections)
            assertEquals(db.folders().single { it.name == "文献阅读" }.id, note.folderId)
            assertTrue(db.getIndexes(note.docHash).single().richText().contains("步骤一 & 步骤二"))
            assertEquals(2, article.metadata.attachments.size)
            for (asset in article.metadata.attachments) assertEquals(asset.digest, PdfEngine.computeSha256(File(asset.path)))
            val original = article.metadata.attachments.single { it.name.endsWith(".pdf") }
            PDDocument.load(File(original.path)).use { assertEquals(3, it.pages.sumOf { p -> p.annotations.size }) }
            PDDocument.load(File(article.filePath)).use { assertTrue(it.pages.all { p -> p.annotations.isEmpty() }) }
            val indexes = db.getIndexes(article.docHash)
            assertEquals(3, indexes.size)
            PDDocument.load(File(article.filePath)).use { pdf ->
                pdf.appendAnnotations(indexes, db.getDocumentInk(article.docHash))
                val all = pdf.pages.flatMap { it.annotations }
                assertEquals(2, all.count { it.subtype == "Highlight" })
                assertEquals(1, all.count { it.subtype == "Ink" })
                assertTrue(all.single { it.subtype == "Text" }.contents.contains("研究问题"))
            }
            val memo = indexes.single { it.quads.isEmpty() }
            assertEquals(NoteFormat.RICH, memo.lastFormat)
            assertTrue(File(memo.imagePaths.single()).isFile)
            assertTrue(memo.noteRichHtml.contains("background-color:#2ea8e5"))
            val mark = indexes.single { it.quotedText == "Study design" }
            assertEquals(HighlightColors.palette[3], mark.color)
            assertTrue(mark.richText().contains("嵌入批注"))
            assertEquals(RectF(24f, 80f, 204f, 100f), mark.quads.single())
            val rotated = indexes.single { it.pageIndex == 1 }
            assertEquals(HighlightColors.palette[6], rotated.color)
            assertEquals(RectF(100f, 40f, 230f, 70f), rotated.quads.single())
            assertEquals(44f, db.getPageInk(article.docHash, 1).single().points.last().x, 0.01f)
        }
        verify()
        val archive = File(app.cacheDir, "backup.zip")
        val before = LibraryArchive.write(app, archive.outputStream())
        db.listDocs().forEach { db.deleteDoc(it.docHash) }
        db.purgeItems(app, db.trashItems())
        assertEquals(before, LibraryArchive.restore(app, archive))
        verify()
        val existing = db.readableDatabase.libraryFiles()
        val repeat = ZoteroImporter.importFile(app, file)
        assertEquals(0, repeat.added + repeat.notes + repeat.highlights + repeat.strokes + repeat.attachments)
        assertEquals(existing, db.readableDatabase.libraryFiles())
        verify()
    }

    @Test fun repeatedImportRepairsMissingFilesWithoutReplacingLocalWork() {
        val source = ZoteroFixture.zip(zip)
        ZoteroImporter.importFile(app, source)
        val doc = db.listDocs().single { it.hasPdf }
        // A bibliography form cannot remove files or change import IDs, even if opened
        // with metadata that predates the arrival of the attachment bundle.
        db.changeLibrary(LibraryEdit.Details(doc.docHash, "修订后的题名",
            PaperMetadata(fields = doc.metadata.fields + (AUTHOR to "本地作者"), tags = doc.metadata.tags)))
        val edited = db.getDoc(doc.docHash)!!
        assertTrue(edited.metadata.zoteroIds.isNotEmpty())
        assertEquals(doc.metadata.zoteroIds, edited.metadata.zoteroIds)
        assertEquals(doc.metadata.attachments, edited.metadata.attachments)
        val note = db.getIndexes(doc.docHash).single { it.quads.isEmpty() }
        db.upsertIndex(note.copy(noteRichHtml = "<b>本地记录</b>"))
        val ink = db.getPageInk(doc.docHash, 1).single().copy(color = 0xffaa3300.toInt())
        db.savePageInk(doc.docHash, 1, listOf(ink))
        val missing = listOf(doc.filePath, note.imagePaths.single()) + doc.metadata.attachments.map { it.path }
        missing.forEach { assertTrue(File(it).delete()) }
        val result = ZoteroImporter.importFile(app, source)
        assertEquals(result.details(), missing.size, result.repaired)
        assertEquals(0, result.attached + result.strokes + result.attachments + result.notes + result.highlights)
        val restored = db.getDoc(doc.docHash)!!
        assertEquals("修订后的题名", restored.title)
        assertEquals("本地作者", restored.metadata[AUTHOR])
        assertEquals(doc.docHash, PdfEngine.computeSha256(File(restored.filePath)))
        assertEquals(ink.color, db.getPageInk(doc.docHash, 1).single().color)
        val memo = db.getIndexes(doc.docHash).single { it.indexId == note.indexId }
        assertEquals("本地记录", memo.richText())
        assertTrue(File(memo.imagePaths.single()).isFile)
        assertEquals(2, restored.metadata.attachments.size)
        restored.metadata.attachments.forEach { assertEquals(it.digest, PdfEngine.computeSha256(File(it.path))) }
        assertTrue(db.readableDatabase.libraryFiles().none { it in missing })
        LibraryArchive.write(app, File(app.cacheDir, "recovered.zip").outputStream())
        assertEquals(0, ZoteroImporter.importFile(app, source).repaired)
    }

    @Test fun sameAnnotationNamesOnDifferentPagesKeepBothHighlights() {
        val bytes = java.io.ByteArrayOutputStream().also { out ->
            PDDocument.load(ZoteroFixture.pdf()).use { pdf ->
                for (page in pdf.pages) page.annotations.first { it.subtype == "Highlight" }.annotationName = "highlight-1"
                pdf.save(out)
            }
        }.toByteArray()
        val source = ZoteroFixture.zip(zip, paper = bytes)
        val first = ZoteroImporter.importFile(app, source)
        assertEquals(first.details(), 2, first.highlights)
        assertEquals(0, ZoteroImporter.importFile(app, source).highlights)
        val doc = db.listDocs().single { it.hasPdf }
        val marks = db.getIndexes(doc.docHash).filter { it.quads.isNotEmpty() }
        assertEquals(listOf(0, 1), marks.map { it.pageIndex }.sorted())
    }

    @Test fun rdfThenFilesRetainsLocalEditsAndTrash() {
        val first = ZoteroImporter.importFile(app, rdf)
        assertEquals(3, first.missing.size)
        assertEquals(2, db.listDocs().count { !it.hasPdf })
        val article = db.listDocs().single { it.title.startsWith("Learning") }
        val note = db.getIndexes(article.docHash).single()
        note.noteRichHtml = "<p>本地修改</p>"
        db.upsertIndex(note)
        val standalone = db.listDocs().single { it != article }
        db.deleteDoc(standalone.docHash)
        val second = ZoteroImporter.importFile(app, ZoteroFixture.zip(zip))
        assertEquals(1, second.recycled)
        val imported = db.listDocs().single()
        assertTrue(imported.hasPdf)
        assertTrue(db.isTrashed(standalone.docHash))
        assertEquals(setOf(standalone.docHash), imported.related)
        val edited = db.getIndexes(imported.docHash).single { it.indexId == note.indexId }
        assertTrue(edited.imagePaths.isNotEmpty())
        assertEquals("本地修改", edited.richText())
        db.deleteIndex(note.indexId)
        ZoteroImporter.importFile(app, zip)
        assertFalse(db.getIndexes(imported.docHash).any { it.indexId == note.indexId })
        assertEquals(2, db.readDocuments(includeTrash = true).size)
    }

    @Test fun nestedFoldersAlternatePdfAndMissingImagesAreReconciled() {
        val xml = ZoteroFixture.rdf
            .replace("""<link:link rdf:resource="#item_3"/>""","""<link:link rdf:resource="#item_3"/>
                <link:link><z:Attachment rdf:about="#appendix"><z:itemType>attachment</z:itemType>
                <dc:title>附录</dc:title><z:path rdf:resource="files/7/another.pdf"/></z:Attachment></link:link>""")
            .replace("""<img src="files/2/chart.png">""","""<img src="files/2/chart.png"><img src="files/2/extra.png">""")
            .replace("<dc:title>文献阅读</dc:title>","""<dc:title>文献阅读</dc:title>
                <dcterms:hasPart><z:Collection rdf:about="#nested">
                    <dc:title>实验复核</dc:title><dcterms:hasPart rdf:resource="#item_1"/>
                </z:Collection></dcterms:hasPart>""")
        val second = java.io.ByteArrayOutputStream().also { stream ->
            PDDocument().use { pdf ->
                pdf.addPage(com.tom_roush.pdfbox.pdmodel.PDPage())
                pdf.save(stream)
            }
        }.toByteArray()
        val primary = ZoteroFixture.pdf()
        val files = mapOf("Zotero/files/7/another.pdf" to second)
        val first = ZoteroImporter.importFile(app, ZoteroFixture.zip(zip, xml, primary, files))
        assertEquals(first.details(), 2, first.attached)
        assertEquals(setOf("extra.png"), first.missing)
        assertEquals(3, db.folders().size)
        val doc = db.listDocs().single { it.pageCount == 2 }
        val appendix = db.listDocs().single { it.pageCount == 1 }
        assertTrue(appendix.title.endsWith("附录"))
        assertTrue(appendix.docHash in doc.related)
        assertEquals(3, doc.collections.size)
        assertEquals(doc.collections, appendix.collections)
        assertEquals(1, db.getIndexes(doc.docHash).single { it.quads.isEmpty() }.imagePaths.size)
        val extra = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(20, 20, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val merged = ZoteroImporter.importFile(app, ZoteroFixture.zip(zip, xml, primary,
            files + ("Zotero/files/2/extra.png" to extra)))
        assertTrue(merged.missing.isEmpty())
        assertEquals(0, merged.added + merged.notes + merged.highlights)
        assertEquals(2, db.getIndexes(doc.docHash).single { it.quads.isEmpty() }.imagePaths.size)
    }

    @Test fun malformedFilesNeverEscapeSelectedDirectoryOrPartiallyUpdateDb() {
        for (path in listOf("../../foo", "%2E%2E/bar", "content://other/test", "https://server/files/a", "C:\\secret.txt"))
            assertNull(path, ZoteroSource.relative(path))
        assertEquals("files/a b+c.pdf", ZoteroSource.relative("file:///legacy/files/a%20b+c.pdf"))
        val malicious = """<!DOCTYPE x [ <!ENTITY file SYSTEM "file:///private"> ]><x>&file;</x>"""
        assertTrue(runCatching { ZoteroRdf.read(malicious.byteInputStream()) }.isFailure)
        ZoteroFixture.zip(zip, extra = mapOf("../outside" to "test".toByteArray()))
        assertTrue(runCatching { ZoteroImporter.importFile(app, zip) }.isFailure)
        val cyclic = ZoteroFixture.rdf.replace("""<dcterms:hasPart rdf:resource="#item_6"/>""",
            """<dcterms:hasPart rdf:resource="#collection_1"/>""")
        ZoteroFixture.zip(zip, xml = cyclic)
        assertTrue(runCatching { ZoteroImporter.importFile(app, zip) }.isFailure)
        assertTrue(db.folders().isEmpty())
        assertTrue(db.listDocs().isEmpty())
        assertFalse(app.filesDir.walkTopDown().any { it.isFile && it.name.startsWith("zotero-") })
    }
}
