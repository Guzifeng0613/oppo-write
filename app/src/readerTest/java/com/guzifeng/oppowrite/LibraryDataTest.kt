package com.guzifeng.oppowrite

import android.graphics.RectF
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.data.PaperField.*
import com.guzifeng.oppowrite.pdf.PaperExtractor
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], shadows = [ReaderPdfShadow::class, PageShadow::class])
class LibraryDataTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db get() = IndexDatabase.get(app)

    @Before fun isolate() {
        IndexDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        PdfEngine.init(app)
    }

    private fun create(name: String, parent: Long = 0): Long {
        db.changeLibrary(LibraryEdit.Name(null, parent, name))
        return db.folders().single { it.name == name && it.parent == parent }.id
    }

    @Test fun folderPromotionMultipleMembershipAndBidirectionalLinks() {
        val top = create("阅读")
        val middle = create("模型", top)
        val leaf = create("笔记", middle)
        val other = create("笔记", top)
        db.upsertDoc(PdfDocInfo("a", "试验", "a", 1, folderId = middle))
        db.upsertDoc(PdfDocInfo("b", "方法", "b", 1))
        db.changeLibrary(LibraryEdit.Collections("a", listOf(middle, other)))
        db.changeLibrary(LibraryEdit.Relate("a", "b", true))
        assertEquals(setOf("a"), db.getDoc("b")!!.related)
        assertEquals(setOf("b"), db.getDoc("a")!!.related)
        val tree = FolderTree(db.folders())
        assertEquals(listOf("a"), tree.select(top, db.listDocs()).map { it.docHash })
        assertEquals("a", tree.select(other, db.listDocs()).single().docHash)
        assertThrows(IllegalArgumentException::class.java) { db.changeLibrary(LibraryEdit.Reparent(top, leaf)) }
        db.changeLibrary(LibraryEdit.Delete(middle, true))
        assertEquals(setOf(top, other), db.getDoc("a")!!.collections)
        assertEquals(top, db.folders().single { it.id == leaf }.parent)
        assertEquals(2, db.folders().filter { it.parent == top }.map { it.name }.distinct().size)
        db.restoreItem(db.trashItems().single())
        assertEquals(middle, db.folders().single { it.id == leaf }.parent)
        assertEquals(setOf(middle, other), db.getDoc("a")!!.collections)
        db.changeLibrary(LibraryEdit.Relate("b", "a", false))
        assertTrue(db.getDoc("a")!!.related.isEmpty())
    }

    @Test fun paperNotesAndImagesRemainRecoverableUntilExplicitPurge() {
        val image = File(app.filesDir, "note_images/pic.jpg").apply { parentFile!!.mkdirs(); writeText("img") }
        val paper = File(app.filesDir, "imported_pdfs/object.pdf").apply { parentFile!!.mkdirs(); writeText("pdf") }
        db.upsertDoc(PdfDocInfo("a", "文献", paper.path, 1))
        val item = InkIndex(docHash = "a", seqNo = 1, pageIndex = 0, quads = listOf(RectF(0f, 0f, 20f, 10f)),
            noteText = "备注", imagePaths = mutableListOf(image.path))
        db.upsertIndex(item)
        db.upsertIndex(item.copy(imagePaths = mutableListOf()))
        db.deleteIndex(item.indexId)
        db.deleteDoc("a")
        assertTrue(db.listDocs().isEmpty())
        assertTrue(db.getIndexes("a").isEmpty())
        assertEquals(3, db.trashItems().size)
        db.restoreItem(db.trashItems().single { it.kind == TrashKind.IMAGE })
        assertEquals("文献", db.listDocs().single().title)
        assertEquals("备注", db.getIndexes("a").single().noteText)
        assertEquals(image.path, db.getIndexes("a").single().imagePaths.single())
        db.deleteDoc("a")
        assertTrue(image.exists() && paper.exists())
        db.purgeItems(app, db.trashItems())
        assertFalse(image.exists() || paper.exists())
        assertTrue(db.getIndexes("a").isEmpty())
    }

    @Test fun customFieldsArePreservedOnReopenAndDemoHasAnAbstract() {
        val repository = ReaderRepository(app)
        val demo = repository.open(ReaderRepository.Source.Demo)
        val info = demo.info
        PdfEngine.closeDoc(demo.doc)
        assertTrue(info.metadata[ABSTRACT].contains("sequence transduction"))
        val changed = PaperMetadata(PaperField.entries.filter { it != TITLE }.associateWith { it.label + "值" },
            PaperMetadata.parseTags("模型/训练, 实验；模型 / 训练"), PaperReference(true, true, true, mapOf("training" to "训练")), true)
        db.changeLibrary(LibraryEdit.Details(info.docHash, "人工校正", changed))
        val expected = changed.copy(demo = true)
        assertEquals(expected, db.getDoc(info.docHash)!!.metadata)
        val opened = repository.open(ReaderRepository.Source.Existing(info))
        try {
            assertEquals(expected, opened.info.metadata)
            assertEquals("人工校正", opened.info.title)
            assertEquals(2, opened.info.metadata.tags.size)
            assertTrue(opened.info.metadata.matchesTag("模型"))
            assertEquals(info.addedAt, opened.info.addedAt)
            assertNotNull(db.cached(info.docHash, "geometry:1"))
        } finally { PdfEngine.closeDoc(opened.doc) }
    }

    @Test fun embeddedInformationXmpAndBilingualFrontMatter() {
        val file = File(app.filesDir, "data.pdf")
        PDDocument().use { pdf ->
            pdf.addPage(PDPage())
            pdf.documentInformation.title = "Embedded title"
            pdf.documentInformation.setCustomMetadataValue("DOI", "10.1234/article.12")
            pdf.documentCatalog.metadata = PDMetadata(pdf).apply {
                importXMPMetadata("""<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                    xmlns:dc="http://purl.org/dc/elements/1.1/"><rdf:Description><dc:creator>
                    <rdf:Seq><rdf:li>A. Smith</rdf:li><rdf:li>B. Chen</rdf:li></rdf:Seq>
                    </dc:creator></rdf:Description></rdf:RDF>""".toByteArray())
            }
            pdf.save(file)
        }
        val doc = PdfEngine.open(file)
        val values = try { PaperExtractor.extract(doc) } finally { PdfEngine.closeDoc(doc) }
        assertEquals("Embedded title", values[TITLE])
        assertEquals("10.1234/article.12", values[DOI])
        assertEquals("A. Smith; B. Chen", values[AUTHOR])
        val fields = PaperExtractor.parse("""标题：测试论文
            |作者：张三、李四
            |出版物：物理学报
            |第 72 卷 第 8 期
            |发表日期：2023-04-01
            |DOI: 10.1234/Test.88.
            |摘要：这是一个研究案例。
            |关键词：波长；光学
            |引用格式：期刊论文引用
        """.trimMargin())
        assertEquals("张三、李四", fields[AUTHOR])
        assertEquals("72", fields[VOLUME])
        assertEquals("8", fields[ISSUE])
        assertEquals("2023-04-01", fields[DATE])
        assertEquals("10.1234/Test.88", fields[DOI])
        assertEquals("这是一个研究案例。", fields[ABSTRACT])
        assertEquals("波长；光学", fields[KEYWORDS])
        assertEquals("期刊论文引用", fields[CITATION])
    }
}
