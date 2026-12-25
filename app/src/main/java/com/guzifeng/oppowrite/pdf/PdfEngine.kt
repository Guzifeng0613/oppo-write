package com.guzifeng.oppowrite.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import java.io.File

/** PDF 文档句柄（由 feat/pdf-engine 实现内部字段与打开/渲染/关闭/导出）。 */
class PdfDoc(
    val path: String,
    val pageCount: Int
) {
    internal var internalHandle: Any? = null
}

object PdfEngine {
    fun open(file: File): PdfDoc = PdfDoc(file.absolutePath, 0)
    fun open(context: Context, uri: Uri): PdfDoc = open(File(uri.path ?: ""))
    fun computeSha256(file: File): String = ""
    fun pageSizePt(doc: PdfDoc, pageIndex: Int): Pair<Float, Float> = 612f to 792f
    fun renderPage(doc: PdfDoc, pageIndex: Int, widthPx: Int, scale: Float = 1f): Bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
    fun pageText(doc: PdfDoc, pageIndex: Int): com.guzifeng.oppowrite.data.PageTextModel = com.guzifeng.oppowrite.data.PageTextModel(612f, 792f, emptyList(), "")
    fun exportAnnotatedPdf(context: Context, doc: PdfDoc, indexes: List<InkIndex>, pageInks: Map<Int, List<InkStroke>>, outFile: File) {}
    fun close(doc: PdfDoc) {}
}
