package com.guzifeng.oppowrite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.FileInputStream

/** FileProvider compares canonical paths using Android's '/' even on Windows hosts.
 * Normalize the separator before that comparison, keeping its configured roots and URI logic. */
@Implements(FileProvider::class, isInAndroidSdk = false)
class ReaderFileProviderShadow {
    companion object {
        @JvmStatic @Implementation
        fun removeTrailingSlash(path: String) = path.replace(File.separatorChar, '/').removeSuffix("/")
    }
}

/** Host JVM file descriptors lack Android's native PDFium ownership APIs.
 * Read the actual selected file through PDFBox. Production uses the platform renderer. */
@Implements(PdfRenderer::class)
class ReaderPdfShadow {
    private lateinit var pdf: PDDocument
    @Implementation fun __constructor__(fd: ParcelFileDescriptor) {
        pdf = FileInputStream(fd.fileDescriptor).use { PDDocument.load(it.readBytes()) }
    }
    @Implementation fun getPageCount() = pdf.numberOfPages
    @Implementation fun openPage(index: Int): PdfRenderer.Page {
        val page = Shadow.newInstanceOf(PdfRenderer.Page::class.java)
        Shadow.extract<PageShadow>(page).apply {
            document = pdf
            number = index
        }
        return page
    }
    @Implementation fun close() = pdf.close()
}

@Implements(PdfRenderer.Page::class)
class PageShadow {
    lateinit var document: PDDocument
    var number = 0
    private val box get() = document.getPage(number).cropBox
    @Implementation fun getWidth() = box.width.toInt()
    @Implementation fun getHeight() = box.height.toInt()
    @Implementation fun getTextContents() = emptyList<android.graphics.pdf.content.PdfPageTextContent>()
    @Implementation fun render(bitmap: Bitmap, bounds: Rect?, transform: Matrix?, mode: Int) {
        val page = PDFRenderer(document).renderImage(number, bitmap.width / box.width)
        Canvas(bitmap).drawBitmap(page, 0f, 0f, null)
        page.recycle()
    }
    @Implementation fun close() = Unit
}
