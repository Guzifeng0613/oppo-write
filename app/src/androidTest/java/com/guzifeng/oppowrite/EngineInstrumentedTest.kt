package com.guzifeng.oppowrite

import android.graphics.Color
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.guzifeng.oppowrite.data.IndexDatabase
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.NoteFormat
import com.guzifeng.oppowrite.pdf.DemoPdfGenerator
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.pdf.StrokeTextRecognizer
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class EngineInstrumentedTest {
    private val TAG = "InkIndexIT"

    @Test
    fun fullPdfHighlightAndExportPipelineOnAndroidRuntime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PdfEngine.init(context)

        // 1. 生成真实 4 页英文论文 PDF
        val pdfFile = File(context.cacheDir, "it_demo_paper.pdf")
        DemoPdfGenerator.generate(context, pdfFile)
        assertTrue("演示 PDF 文件必须存在且非空", pdfFile.exists() && pdfFile.length() > 1000)

        val doc = PdfEngine.open(pdfFile)
        assertEquals("演示 PDF 应为 4 页", 4, doc.pageCount)

        val contentHash = PdfEngine.computeSha256(pdfFile)
        assertEquals(64, contentHash.length)
        // A fixture must never delete annotations for a document in the user's library.
        val hash1 = "instrumentation-$contentHash"

        // 2. 渲染第 1 页并检查像素确实画出了文字（非纯白）
        val wTarget = 1000
        val bmp = PdfEngine.renderPage(doc, 0, wTarget, 1f)
        assertEquals(wTarget, bmp.width)
        val rowW = bmp.width
        val sampleH = (bmp.height * 0.5f).toInt()
        val pixels = IntArray(rowW * sampleH)
        bmp.getPixels(pixels, 0, rowW, 0, 0, rowW, sampleH)
        val darkCount = pixels.count { Color.red(it) < 150 }
        Log.i(TAG, "RENDER_PAGE0 width=${bmp.width} height=${bmp.height} darkPixels=$darkCount")
        assertTrue("渲染出的 PDF 页面必须包含大量文字笔画像素，darkPixels=$darkCount", darkCount > 2000)

        // 3. 提取第 1 页文字层并验证坐标在左上原点页面范围内
        val model = PdfEngine.pageText(doc, 0)
        Log.i(TAG, "TEXT_MODEL chars=${model.chars.size} textLength=${model.text.length} pageSize=${model.pageWidthPt}x${model.pageHeightPt}")
        Log.i(TAG, "TEXT_SAMPLE " + model.text.take(220))
        assertTrue("必须提取出真实论文文字层", model.text.contains("Attention") || model.text.contains("Transformer"))
        assertEquals(model.text.length, model.chars.size)

        var validBoxes = 0
        for (c in model.chars.take(500)) {
            if (c.right > c.left && c.bottom > c.top &&
                c.left >= -1f && c.right <= model.pageWidthPt + 1f &&
                c.top >= -1f && c.bottom <= model.pageHeightPt + 1f
            ) validBoxes++
        }
        assertTrue("字符外接框坐标必须在页面尺寸范围内且宽高为正", validBoxes > model.chars.take(500).size * 0.95f)

        // 打印前 30 个非空格字符的坐标用于验证 top 单调性（阅读顺序从上到下）
        val sampleNonSpace = model.chars.filter { it.ch != ' ' }.take(12)
        Log.i(TAG, "SAMPLE_BOXES " + sampleNonSpace.joinToString { "${it.ch}@(${it.left.toInt()},${it.top.toInt()})" })

        // 4. 在真实提取出的正文中划一条荧光轨迹，验证识别出的文字块
        // 字体和换行在不同 Android 版本上可略有差异，按正文内容定位完整英文单词。
        val word = "Transformer"
        val start = model.text.indexOf(word)
        assertTrue(start >= 0)
        val startBox = model.chars[start]
        val yCenter = (startBox.top + startBox.bottom) / 2f
        val endX = model.chars[start + word.lastIndex].right
        val points = listOf(PointF(startBox.left, yCenter), PointF(endX, yCenter))
        val block = StrokeTextRecognizer.recognizeBlock(model, points, strokeWidthPt = 12f)
        assertNotNull("划过一行正文中间，必须识别出对应的文字块", block)
        block!!
        Log.i(TAG, "RECOGNIZED_BLOCK from=${block.fromIndex} to=${block.toIndexExclusive} text='${block.quotedText}' quads=${block.rectsPt.size}")
        assertTrue("完整单词应在选区中：${block.quotedText}", block.quotedText.contains(word))
        assertTrue(block.rectsPt.isNotEmpty())
        PdfEngine.closeDoc(doc)

        // 5. SQLite 持久化与多格式批注独立存储（重启重读验证一一对应）
        val db = IndexDatabase.get(context)
        val seq = db.nextSeqNo(hash1)
        val item = InkIndex(
            docHash = hash1,
            seqNo = seq,
            pageIndex = 0,
            color = 0xFFFFD54F.toInt(),
            quads = block.rectsPt,
            charStart = block.fromIndex,
            charEnd = block.toIndexExclusive,
            quotedText = block.quotedText,
            textHash = Integer.toHexString(block.quotedText.hashCode()),
            prefix = block.prefix,
            suffix = block.suffix
        )
        assertFalse("未写笔记的高亮 hasAnyNote 必须为 false（不显示小笔图标）", item.hasAnyNote())
        try {
            db.upsertIndex(item)

            // 分别写入文本和 Markdown 批注，验证互不覆盖
            item.noteText = "这篇论文的核心贡献是用自注意力取代循环结构。"
            item.lastFormat = NoteFormat.TEXT
            db.upsertIndex(item)
            assertTrue(item.hasAnyNote())

            item.noteMarkdown = "**Key idea**: replace recurrence with *self-attention*."
            item.lastFormat = NoteFormat.MARKDOWN
            db.upsertIndex(item)

            val reloaded = db.getIndexes(hash1).firstOrNull { it.indexId == item.indexId }
            assertNotNull(reloaded)
            reloaded!!
            assertEquals(item.seqNo, reloaded.seqNo)
            assertEquals(item.quotedText, reloaded.quotedText)
            assertEquals("这篇论文的核心贡献是用自注意力取代循环结构。", reloaded.noteText)
            assertEquals("**Key idea**: replace recurrence with *self-attention*.", reloaded.noteMarkdown)
            assertEquals(NoteFormat.MARKDOWN, reloaded.lastFormat)
            assertTrue("重新读取后 quad 数量一致，坐标锚点不丢失", reloaded.quads.size == block.rectsPt.size)
            Log.i(TAG, "DB_PERSIST_OK id=${reloaded.indexId} seq=${reloaded.seqNo} quads=${reloaded.quads.size}")

            // 6. 导出 PDF 并验证写入了标准 /Highlight 注释（一一对应）
            val outFile = File(context.filesDir, "exports/it_export_test.pdf")
            val exportDoc = PdfEngine.open(pdfFile)
            try {
                PdfEngine.exportAnnotatedPdf(context, exportDoc, listOf(item), emptyMap(), outFile)
            } finally {
                PdfEngine.closeDoc(exportDoc)
            }
            assertTrue(outFile.exists() && outFile.length() > 1000)

            PDDocument.load(outFile).use { exported ->
                assertEquals(4, exported.numberOfPages)
                val annots = exported.getPage(0).annotations
                val highlights = annots.filterIsInstance<PDAnnotationTextMarkup>().filter { it.subtype == "Highlight" }
                Log.i(TAG, "EXPORTED_ANNOTS total=${annots.size} highlights=${highlights.size} contents=${highlights.firstOrNull()?.contents}")
                assertTrue("导出的 PDF 第 1 页必须包含我们写入的标准 Highlight 批注", highlights.isNotEmpty())
                val found = highlights.firstOrNull { it.contents?.contains("自注意力") == true || it.contents?.contains("#${item.seqNo}") == true }
                assertNotNull("导出批注的 /Contents 必须与我们的索引一一对应", found)
                assertTrue(found!!.quadPoints!!.size >= 8)
            }

        } finally {
            db.writableDatabase.delete("ink_index", "doc_hash=? AND index_id=?", arrayOf(hash1, item.indexId))
        }
        Log.i(TAG, "ALL_INSTRUMENTED_ASSERTIONS_PASSED")
    }

}
