package com.guzifeng.oppowrite

import android.content.Context
import android.graphics.PointF
import com.guzifeng.oppowrite.data.FolderTree
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.LibraryEdit
import com.guzifeng.oppowrite.data.PdfDocInfo
import com.guzifeng.oppowrite.gpu.GpuDriverStore
import com.guzifeng.oppowrite.pdf.appendAnnotations
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
class ReaderStorageTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun v1LibrarySurvivesUpgradeAndFolderManagement() {
        IndexDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
        app.openOrCreateDatabase("oppo_write.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("""CREATE TABLE documents (doc_hash TEXT PRIMARY KEY, title TEXT NOT NULL,
                file_path TEXT NOT NULL, page_count INTEGER NOT NULL, last_page INTEGER NOT NULL,
                last_scale REAL NOT NULL, updated_at INTEGER NOT NULL)""")
            legacy.execSQL("INSERT INTO documents VALUES ('abc', 'Paper', 'paper.pdf', 15, 9, 2.75, 1)")
            legacy.version = 1
        }
        val db = IndexDatabase.get(app)
        val original = db.listDocs().single()
        assertEquals(9, original.lastPage)
        assertEquals(1f, original.zoomFactor, 0f)
        assertEquals(2.75f, original.lastScale, 0f)
        db.changeLibrary(LibraryEdit.Name(null, 0, "课程"))
        val top = db.folders().single().id
        db.changeLibrary(LibraryEdit.Name(null, top, "论文"))
        val nested = db.folders().single { it.parent == top }.id
        db.changeLibrary(LibraryEdit.Name(nested, top, "本周论文"))
        db.changeLibrary(LibraryEdit.Move("abc", nested))
        assertThrows(IllegalArgumentException::class.java) { db.changeLibrary(LibraryEdit.Delete(top)) }
        db.upsertDoc(PdfDocInfo("b", "new", "b.pdf", 1))
        val tree = FolderTree(db.folders())
        assertEquals("课程 / 本周论文", tree.entries.last().path)
        assertEquals("abc", tree.select(top, db.listDocs()).single().docHash)
        assertEquals("b", tree.select(0, db.listDocs()).single().docHash)
        db.changeLibrary(LibraryEdit.Delete(nested))
        assertEquals(top, db.getDoc("abc")!!.folderId)
        db.changeLibrary(LibraryEdit.Delete(top))
        assertEquals(original, db.getDoc("abc"))
    }

    @Test fun rotatedCroppedInkOnlyPageRetainsGeometry() {
        PDDocument().use { pdf ->
            val page = PDPage(PDRectangle.A4).apply {
                cropBox = PDRectangle(20f, 40f, 300f, 400f)
                rotation = 90
            }
            pdf.addPage(page)
            val pen = InkStroke(0xffee7733.toInt(), 3f, mutableListOf(PointF(20f, 50f), PointF(30f, 66f)))
            pdf.appendAnnotations(emptyList(), mapOf(0 to listOf(pen)))
            val file = File(app.cacheDir, "rotated.pdf")
            pdf.save(file)
            PDDocument.load(file).use {
                val ink = it.getPage(0).annotations.single() as PDAnnotationMarkup
                assertEquals("Ink", ink.subtype)
                assertArrayEquals(floatArrayOf(70f, 60f, 86f, 70f), ink.inkList.single(), .01f)
                assertNotNull(ink.normalAppearanceStream)
            }
        }
    }

    @Test fun bundledDriverPackagesUnpackAndVerifyWithoutLoadingNativeLibraries() {
        val store = GpuDriverStore
        val bundled = store.listBundledAssets(app)
        assertEquals(3, bundled.size)
        for (asset in bundled) {
            assertTrue(asset.isBundled)
            val driver = runBlocking {
                store.installFromAsset(app, asset, object : GpuDriverStore.ProgressListener {
                    override suspend fun onStage(stage: String, percent: Int) = Unit
                })
            }
            assertTrue(File(driver.soPath).length() > 0)
            assertTrue(File(driver.icdJsonPath).isFile)
            assertEquals(driver.realSha256, store.getInstalledByKey(app, driver.key)!!.realSha256)
            assertFalse(driver.probeVerified)
            store.deleteInstalled(app, driver.key)
            assertNull(store.getInstalledByKey(app, driver.key))
        }
    }
}
