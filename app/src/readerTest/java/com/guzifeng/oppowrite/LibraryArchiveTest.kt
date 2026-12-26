package com.guzifeng.oppowrite

import android.app.job.JobScheduler
import android.graphics.PointF
import android.graphics.RectF
import com.guzifeng.oppowrite.data.*
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.translate.qwenmt.QwenMtContextStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class LibraryArchiveTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val db get() = IndexDatabase.get(app)
    private val backup get() = File(app.cacheDir, "library.zip")

    @Before fun isolate() {
        IndexDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        PdfEngine.init(app)
    }

    private fun paper(title: String = "测试论文"): PdfDocInfo {
        val file = File(app.filesDir, "imported_pdfs/$title.pdf").apply { parentFile!!.mkdirs() }
        PDDocument().use { pdf ->
            pdf.addPage(PDPage())
            pdf.documentInformation.title = title
            pdf.save(file)
        }
        val fields = (PaperField.entries - PaperField.TITLE).associateWith { it.label + " · 测试\n第二行" }
        return PdfDocInfo(PdfEngine.computeSha256(file), title, file.path, 1, offsetPt = 26.5f, zoomFactor = 1.5f,
            metadata = PaperMetadata(fields, listOf("模型/翻译"), PaperReference(true, true, true,
                mapOf("accuracy" to "准确率")), extracted = true)).also { db.upsertDoc(it) }
    }

    @Test fun portableZipRestoresAllFormatsTrashAndTranslationDataWithoutCredentials() {
        val a = paper()
        val b = paper("第二篇")
        val hash = a.docHash
        db.changeLibrary(LibraryEdit.Name(null, 0, "阅读"))
        val id = db.folders().single().id
        db.changeLibrary(LibraryEdit.Name(null, id, "主题"))
        val sub = db.folders().single { it.parent == id }.id
        db.changeLibrary(LibraryEdit.Collections(hash, listOf(id, sub)))
        db.changeLibrary(LibraryEdit.Relate(hash, b.docHash, true))
        db.saveSearch(SavedSearch("研究", "测试", listOf("模型"), sub))
        db.deleteDoc(b.docHash)
        val stroke = InkStroke(45, 1.25f, mutableListOf(PointF(1f, 4f), PointF(3.5f, 5f)))
        val image = File(app.filesDir, "note_images/附图.jpg").apply { parentFile!!.mkdirs(); writeText("image-a") }
        val removed = File(image.parent, "removed.jpg").apply { writeText("image-b") }
        val note = InkIndex(docHash = hash, seqNo = 1, pageIndex = 0, color = 0xffaabbcc.toInt(),
            quads = listOf(RectF(1f, 2f, 3f, 5f)), quotedText = "排版\n换行", noteText = "文字",
            noteRichHtml = "<i>富 文 本</i>", noteMarkdown = "**加粗**",
            inkStrokes = mutableListOf(stroke.copy(isNormalized = true, refAspect = 1.4f)),
            imagePaths = mutableListOf(image.path, removed.path), lastFormat = NoteFormat.INK)
        db.upsertIndex(note)
        note.imagePaths.remove(removed.path)
        db.upsertIndex(note)
        db.savePageInk(hash, 0, listOf(stroke))
        db.upsertIndex(note.copy(indexId = "another", seqNo = 2))
        db.deleteIndex("another")
        QwenMtContextStore.setCustomTerms(app, listOf("term" to "术语"))
        db.writableDatabase.savePairs(hash, JSONArray().put(JSONObject().put("s","source").put("t","译文")))
        db.putCachedTranslation("api", "not-exported", "test", "test")
        db.cache(hash, "text:0", "not-exported")
        app.getSharedPreferences("qwen_mt", 0).edit().putString("api_key", "not-exported").commit()
        val expected = db.libraryData()
        val result = LibraryArchive.write(app, backup.outputStream())
        assertEquals(LibraryArchive.Summary(2, 2, 2), result)
        ZipFile(backup).use { zip ->
            assertEquals(6, zip.size())
            val rows = zip.getInputStream(zip.getEntry("library.ndjson")).bufferedReader().readText()
            assertFalse(rows.contains("not-exported"))
            assertFalse(rows.contains("imported_pdfs"))
            assertFalse(rows.contains("note_images"))
        }
        db.deleteDoc(hash)
        db.purgeItems(app, db.trashItems())
        QwenMtContextStore.clearTerms(app)
        assertFalse(image.exists() || removed.exists() || File(a.filePath).exists())
        val survivor = paper("还原前")
        assertEquals(result, LibraryArchive.restore(app, backup))
        val after = db.libraryData()
        val restored = after.documents.single()
        assertEquals(expected, after.copy(documents = listOf(restored.copy(filePath = a.filePath))))
        assertNotEquals(a.filePath, restored.filePath)
        assertEquals(hash, PdfEngine.computeSha256(File(restored.filePath)))
        assertNull(db.getCachedTranslation("api"))
        assertNull(db.cached(hash, "text:0"))
        assertEquals(listOf("term" to "术语"), QwenMtContextStore.getCustomTerms(app))
        assertEquals(listOf("source" to "译文"), db.termPairs(hash))
        assertEquals(stroke, db.getPageInk(hash, 0).single())
        val index = db.getIndexes(hash).single()
        assertEquals(note, index.copy(imagePaths = note.imagePaths))
        assertEquals("image-a", File(index.imagePaths.single()).readText())
        db.restoreItem(after.trash.single { it.kind == TrashKind.IMAGE })
        assertEquals("image-b", File(db.getIndexes(hash).single().imagePaths.last()).readText())
        db.restoreItem(after.trash.single { it.kind == TrashKind.PAPER })
        assertEquals(setOf(hash), db.getDoc(b.docHash)!!.related)
        db.restoreItem(after.trash.single { it.kind == TrashKind.NOTE })
        assertEquals(2, db.getIndexes(hash).size)
        val checkpoint = LibrarySnapshots.list(app).single { it.beforeRestore }
        LibraryArchive.restore(app, checkpoint.file)
        assertEquals(survivor.docHash, db.listDocs().single().docHash)
    }

    @Test fun missingOriginalsAreRepairedByHashAndTheNewerNotesAreStillRecoverable() {
        val doc = paper()
        val attachment = File(app.filesDir, "attachments/research.txt").apply {
            parentFile!!.mkdirs()
            writeText("补充材料")
        }
        val extra = PaperAttachment(attachment.name, "text/plain", attachment.path, PdfEngine.computeSha256(attachment))
        db.upsertDoc(doc.copy(metadata = doc.metadata.copy(attachments = listOf(extra))))
        LibraryArchive.write(app, backup.outputStream())
        val note = InkIndex(docHash = doc.docHash, seqNo = 1, pageIndex = 0, quads = emptyList(),
            quotedText = "备份后写入", noteRichHtml = "<b>保留这段笔记</b>", lastFormat = NoteFormat.RICH)
        db.upsertIndex(note)
        assertTrue(File(doc.filePath).delete())
        attachment.writeText("")
        assertThrows(Exception::class.java) { LibraryArchive.write(app, java.io.ByteArrayOutputStream()) }
        LibraryArchive.restore(app, backup)
        assertTrue(db.getIndexes(doc.docHash).isEmpty())
        val restorePoint = LibrarySnapshots.list(app).single { it.beforeRestore }
        LibraryArchive.restore(app, restorePoint.file)
        val repaired = db.getDoc(doc.docHash)!!
        assertEquals(doc.docHash, PdfEngine.computeSha256(File(repaired.filePath)))
        assertEquals("补充材料", File(repaired.metadata.attachments.single().path).readText())
        assertEquals(note.noteRichHtml, db.getIndexes(doc.docHash).single().noteRichHtml)
    }

    @Test fun corruptedMissingOrInconsistentRecordsNeverReplaceTheLibrary() {
        val original = paper()
        LibraryArchive.write(app, backup.outputStream())
        val changed = paper("新文献")
        val current = db.libraryData()
        val entries = ZipFile(backup).use { zip ->
            zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() }
        }
        val file = File(app.cacheDir, "invalid.zip")
        fun reject(content: Map<String, ByteArray>) {
            ZipOutputStream(file.outputStream()).use { zip ->
                content.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            assertThrows(Exception::class.java) { LibraryArchive.restore(app, file) }
            assertEquals(current, db.libraryData())
            assertEquals(2, File(app.filesDir, "imported_pdfs").listFiles()!!.size)
            assertEquals(original.docHash, PdfEngine.computeSha256(File(original.filePath)))
            assertEquals(changed.docHash, PdfEngine.computeSha256(File(changed.filePath)))
        }
        reject(entries - "papers/${original.docHash}.pdf")
        reject(entries + ("../unexpected" to byteArrayOf(1)))
        reject(entries + ("library.ndjson" to byteArrayOf(1)))
        // A recomputed checksum must not make an invalid reference acceptable.
        val row = JSONObject(String(entries.getValue("library.ndjson"))).put("folder_id", 12345)
        val bytes = (row.toString() + "\n").toByteArray()
        val manifest = JSONObject(String(entries.getValue("manifest.json")))
        manifest.getJSONObject("files").getJSONObject("library.ndjson").put("size", bytes.size)
            .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        reject(entries + mapOf("library.ndjson" to bytes, "manifest.json" to manifest.toString().toByteArray()))
        file.writeBytes(backup.readBytes().copyOf(32))
        assertThrows(Exception::class.java) { LibraryArchive.restore(app, file) }
        assertEquals(current, db.libraryData())
    }

    @Test fun oncePerLocalDaySevenDayWindowNoPartialSnapshotsAndOneJob() {
        val today = LocalDate.of(2026, 1, 4)
        assertNull(LibrarySnapshots.daily(app, today.minusDays(10)))
        val doc = paper()
        for (days in 9L downTo 0) {
            val day = today.minusDays(days)
            assertNotNull(LibrarySnapshots.daily(app, day))
            assertNull(LibrarySnapshots.daily(app, day))
        }
        val snapshots = LibrarySnapshots.list(app, today)
        assertEquals((0L..6L).map(today::minusDays), snapshots.map { it.date })
        assertTrue(snapshots.all { it.file.isFile && !it.beforeRestore })
        File(doc.filePath).delete()
        assertThrows(Exception::class.java) { LibrarySnapshots.daily(app, today.plusDays(1)) }
        assertFalse(snapshots.first().file.parentFile!!.listFiles()!!.any { it.name.endsWith(".part") })
        repeat(2) { LibrarySnapshots.schedule(app) }
        val jobs = app.getSystemService(JobScheduler::class.java)!!.allPendingJobs
            .filter { it.service.className == LibrarySnapshotJob::class.java.name }
        assertTrue(jobs.single().isPeriodic && jobs.single().isPersisted)
    }
}
