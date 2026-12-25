package com.guzifeng.oppowrite.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.content.PdfPageTextContent
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import com.guzifeng.oppowrite.data.CharBox
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.PageTextModel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * PDF 文档句柄：内部持有 PdfRenderer 会话（渲染）与按需懒加载的 PdfBox 会话（API<37 文本提取）。
 * 所有渲染操作由内部 ReentrantLock 串行化，线程安全。
 */
class PdfDoc internal constructor(
    val path: String,
    val pageCount: Int,
    internal val session: PdfSession
)

internal class PdfSession(
    val file: File,
    val pfd: ParcelFileDescriptor,
    val renderer: PdfRenderer
) {
    val lock = ReentrantLock()
    val pageSizes = HashMap<Int, Pair<Float, Float>>()
    val textCache = HashMap<Int, PageTextModel>()

    @Volatile
    private var pdfBoxDoc: PDDocument? = null
    @Volatile
    private var pdfBoxLoadTried: Boolean = false

    /** 供 API<37 分支复用同一个 PDDocument 读取文本（调用方需在 session.lock 内调用） */
    fun obtainPdfBoxDoc(): PDDocument? {
        if (pdfBoxDoc != null && !pdfBoxDoc!!.document.isClosed) return pdfBoxDoc
        if (pdfBoxLoadTried && pdfBoxDoc == null) return null
        pdfBoxLoadTried = true
        return try {
            PdfEngine.ensurePdfBoxReady()
            val d = PDDocument.load(file)
            pdfBoxDoc = d
            d
        } catch (t: Throwable) {
            null
        }
    }

    fun close() {
        lock.withLock {
            try { pdfBoxDoc?.close() } catch (_: Exception) {}
            pdfBoxDoc = null
            try { renderer.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
            textCache.clear()
            pageSizes.clear()
        }
    }
}

object PdfEngine {
    @Volatile
    private var appContext: Context? = null

    /** 关闭文档句柄及其底层 PdfRenderer / PdfBox 会话 */
    fun closeDoc(doc: PdfDoc) {
        doc.session.close()
    }

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        try {
            if (!PDFBoxResourceLoader.isReady()) {
                PDFBoxResourceLoader.init(ctx)
            }
        } catch (_: Throwable) {}
    }

    private fun ensureContextReady(): Context? {
        appContext?.let {
            try {
                if (!PDFBoxResourceLoader.isReady()) PDFBoxResourceLoader.init(it)
            } catch (_: Throwable) {}
            return it
        }
        return null
    }

    fun open(file: File): PdfDoc {
        ensureContextReady()
        if (!file.exists()) throw IllegalArgumentException("文件不存在: ${file.absolutePath}")
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = PdfRenderer(pfd)
            val count = renderer.pageCount
            if (count <= 0) {
                renderer.close()
                pfd.close()
                throw IllegalArgumentException("PDF 没有可渲染页面（文件可能损坏或已加密）")
            }
            val session = PdfSession(file, pfd, renderer)
            // 预热前若干页尺寸缓存，避免打开时读几百页拖慢速度；剩余页按需懒读取
            val warmCount = min(count, 24)
            for (p in 0 until warmCount) {
                session.lock.withLock {
                    val page = renderer.openPage(p)
                    try {
                        session.pageSizes[p] = page.width.toFloat() to page.height.toFloat()
                    } finally {
                        page.close()
                    }
                }
            }
            return PdfDoc(file.absolutePath, count, session)
        } catch (t: Throwable) {
            try { pfd.close() } catch (_: Exception) {}
            throw t
        }
    }

    fun open(context: Context, uri: Uri): PdfDoc {
        init(context)
        val ctx = context.applicationContext
        val scheme = uri.scheme
        val sourceFile = if (scheme == null || scheme == "file") {
            uri.path?.let { File(it) } ?: throw IllegalArgumentException("无法解析文件路径")
        } else null

        val targetFile = if (sourceFile != null && sourceFile.exists() && sourceFile.canRead() && sourceFile.parentFile?.let { ctx.filesDir.absolutePath.startsWith(it.absolutePath) } == true) {
            sourceFile
        } else {
            val displayName = queryDisplayName(ctx, uri)?.let { sanitizeFileName(it) } ?: "imported_${System.currentTimeMillis()}.pdf"
            val niceName = if (displayName.lowercase().endsWith(".pdf")) displayName else "$displayName.pdf"
            val dir = File(ctx.filesDir, "imported_pdfs").apply { mkdirs() }
            val out = File(dir, "${System.currentTimeMillis()}_$niceName")
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { fos -> input.copyTo(fos, bufferSize = 64 * 1024) }
            } ?: throw IllegalArgumentException("无法读取所选 PDF 内容（可能无读取权限）")
            if (out.length() == 0L) {
                out.delete()
                throw IllegalArgumentException("导入的文件为空")
            }
            out
        }
        return open(targetFile)
    }


    internal fun ensurePdfBoxReady() {
        val ctx = ensureContextReady()
        try {
            if (ctx != null && !PDFBoxResourceLoader.isReady()) {
                PDFBoxResourceLoader.init(ctx)
            }
        } catch (_: Throwable) {}
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").take(100).ifBlank { "paper.pdf" }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun pageSizePt(doc: PdfDoc, pageIndex: Int): Pair<Float, Float> {
        val idx = pageIndex.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        val s = doc.session
        s.pageSizes[idx]?.let { return it }
        s.lock.withLock {
            s.pageSizes[idx]?.let { return it }
            val page = s.renderer.openPage(idx)
            try {
                val pair = page.width.toFloat() to page.height.toFloat()
                s.pageSizes[idx] = pair
                return pair
            } finally {
                page.close()
            }
        }
    }

    fun renderPage(doc: PdfDoc, pageIndex: Int, widthPx: Int, scale: Float = 1f): Bitmap {
        val idx = pageIndex.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        val (wPt, hPt) = pageSizePt(doc, idx)
        val finalWidth = (widthPx * scale).toInt().coerceAtLeast(64)
        val finalHeight = (finalWidth.toFloat() * (hPt / wPt.coerceAtLeast(1f))).toInt().coerceAtLeast(64)

        val bitmap = Bitmap.createBitmap(finalWidth, finalHeight, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val s = doc.session
        s.lock.withLock {
            val page = s.renderer.openPage(idx)
            try {
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } finally {
                page.close()
            }
        }
        return bitmap
    }

    fun pageText(doc: PdfDoc, pageIndex: Int): PageTextModel {
        val idx = pageIndex.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        val s = doc.session
        synchronized(s.textCache) {
            s.textCache[idx]?.let { return it }
        }

        // 首选 PdfBox 逐字符精确坐标（左上原点 pt，坐标与渲染像素严格一一对应）。
        // 注意：Android 17 原生 getTextContents() 返回的是「整行/整段大矩形 bounds」而非逐字符框，
        // 按行外接框估算单字位置在复杂排版、跨行断词、上下标场景下会发生坐标漂移，导致荧光划词命中错位，
        // 因此统一把 PDFBox 精确字符流作为主路径，仅在 PDFBox 失败或返回空时回退到原生接口。
        var model: PageTextModel? = try {
            extractTextPdfBox(doc, idx)
        } catch (t: Throwable) {
            null
        }

        // 兜底：PDFBox 无法解析或扫描版无文本对象时，尝试 Android 17+ 原生文本接口
        if ((model == null || model.chars.isEmpty()) && Build.VERSION.SDK_INT >= 37) {
            model = try {
                extractTextNative37(doc, idx)
            } catch (t: Throwable) {
                null
            } ?: model
        }

        val result = model ?: run {
            val (wPt, hPt) = pageSizePt(doc, idx)
            PageTextModel(wPt, hPt, emptyList(), "")
        }
        synchronized(s.textCache) {
            s.textCache[idx] = result
        }
        return result
    }

    @RequiresApi(37)
    @SuppressLint("NewApi")
    private fun extractTextNative37(doc: PdfDoc, pageIndex: Int): PageTextModel? {
        val (wPt, hPt) = pageSizePt(doc, pageIndex)
        val contents: List<PdfPageTextContent>?
        val s = doc.session
        s.lock.withLock {
            val page = s.renderer.openPage(pageIndex)
            try {
                contents = page.getTextContents()
            } finally {
                page.close()
            }
        }
        if (contents.isNullOrEmpty()) return null

        // 防御性坐标方向检测：阅读顺序文本块对应的 bounds top 若总体单调递减，说明是 PDF 底部原点
        val rectSequence = ArrayList<RectF>()
        contents.forEach { c -> c.bounds?.let { rectSequence.addAll(it) } }
        val allBounds = rectSequence
        if (allBounds.isEmpty()) return null

        // 全局统一的 Y 轴方向判定（不能逐块各自判定：单行块 checked=0 会漏翻转，导致半页坐标上下颠倒）。
        // 阅读顺序自上而下：若后一个文本块的首个 bounds.top 普遍小于前一个，则坐标原点在页面底部，需要整体翻转。
        var bottomOriginVotes = 0
        var checked = 0
        val firstBoundsInOrder = ArrayList<Float>()
        contents.forEach { c ->
            val first = c.bounds?.firstOrNull()
            if (first != null) firstBoundsInOrder.add(first.top)
            val bl = c.bounds
            if (bl != null) {
                for (i in 1 until bl.size) {
                    if (abs(bl[i].top - bl[i - 1].top) > 2f) {
                        checked++
                        if (bl[i].top < bl[i - 1].top) bottomOriginVotes++
                    }
                }
            }
        }
        for (i in 1 until firstBoundsInOrder.size) {
            if (abs(firstBoundsInOrder[i] - firstBoundsInOrder[i - 1]) > 2f) {
                checked++
                if (firstBoundsInOrder[i] < firstBoundsInOrder[i - 1]) bottomOriginVotes++
            }
        }
        val isBottomOrigin = checked > 0 && bottomOriginVotes * 2 > checked

        fun toTopOrigin(r: RectF): RectF =
            if (isBottomOrigin) RectF(r.left, hPt - r.bottom, r.right, hPt - r.top)
            else RectF(r.left, r.top, r.right, r.bottom)

        // 组装所有文本块的字符流：按逻辑行拆分文本与行 bounds 一一对应，避免跨行截断均分
        val rawChars = ArrayList<Triple<Char, FloatArray, Int>>()
        var groupId = 0
        for (content in contents) {
            val rawText = content.text ?: continue
            val bList = content.bounds?.map { toTopOrigin(it) }?.filter { it.right > it.left && it.bottom > it.top } ?: emptyList()
            if (bList.isEmpty()) continue

            // 拆出非空行（保留阅读顺序）
            val lines = rawText.split(Regex("\\r\\n|\\r|\\n"))
                .map { it.replace('\t', ' ').trim() }
                .filter { it.isNotEmpty() }

            if (lines.size >= 2 && bList.size == lines.size) {
                // 行数与 bounds 数一致：逐行精确对应
                for (li in lines.indices) {
                    appendLineInBounds(lines[li], bList[li], ++groupId, rawChars)
                }
            } else {
                // 行数与 bounds 数不一致（例如 PDFium 单行块只有 1 个 bounds，或一段多行被合并给多个 bounds）：
                // 若所有 bounds 在同一视觉行内，合并该行的整体外框放置整行字符；否则按行分配到按 top 排序后的行框。
                val sortedByVisual = bList.sortedWith(compareBy({ it.top }, { it.left }))
                val rowBands = ArrayList<MutableList<RectF>>()
                for (r in sortedByVisual) {
                    val band = rowBands.lastOrNull()
                    if (band != null && abs(r.centerY() - band.last().centerY()) <= minOf(r.height(), band.last().height()).coerceAtLeast(4f) * 0.6f) {
                        band.add(r)
                    } else {
                        rowBands.add(mutableListOf(r))
                    }
                }
                val unionRowBounds = rowBands.map { band ->
                    RectF(
                        band.minOf { it.left },
                        band.minOf { it.top },
                        band.maxOf { it.right },
                        band.maxOf { it.bottom }
                    )
                }
                val cleanText = lines.joinToString(" ")
                if (cleanText.isNotEmpty()) {
                    if (unionRowBounds.size == 1) {
                        appendLineInBounds(cleanText, unionRowBounds[0], ++groupId, rawChars)
                    } else {
                        // 多个视觉行：按字符数比例把 cleanText 切分到对应的视觉行外接框，每个视觉行内独立均分（不再跨行混切）
                        var cursor = 0
                        var remainingRows = unionRowBounds.size
                        val totalChars = cleanText.length
                        for (ri in unionRowBounds.indices) {
                            remainingRows = unionRowBounds.size - ri
                            val rowsLeftAfter = remainingRows - 1
                            val take = if (rowsLeftAfter == 0) {
                                totalChars - cursor
                            } else {
                                ((totalChars - cursor).toFloat() / (rowsLeftAfter + 1)).toInt().coerceAtLeast(1)
                            }.coerceAtMost(totalChars - cursor)
                            val part = cleanText.substring(cursor, cursor + take)
                            cursor += take
                            appendLineInBounds(part, unionRowBounds[ri], ++groupId, rawChars)
                        }
                    }
                }
            }
        }

        return finalizeCharList(wPt, hPt, rawChars)
    }

    private fun appendLineInBounds(
        lineText: String,
        r: RectF,
        gid: Int,
        out: MutableList<Triple<Char, FloatArray, Int>>
    ) {
        if (lineText.isEmpty()) return
        val clean = lineText.map { if (it == '\t') ' ' else it }.toCharArray()
        val totalW = (r.right - r.left).coerceAtLeast(1f)
        val subW = totalW / clean.size
        for (i in clean.indices) {
            val l = r.left + i * subW
            val rr = if (i == clean.size - 1) r.right else l + subW
            out.add(Triple(clean[i], floatArrayOf(l, r.top, rr, r.bottom), gid))
        }
    }

    private fun extractTextPdfBox(doc: PdfDoc, pageIndex: Int): PageTextModel? {
        ensureContextReady()
        val (wPt, hPt) = pageSizePt(doc, pageIndex)
        val s = doc.session
        return s.lock.withLock {
            val pdDoc = s.obtainPdfBoxDoc() ?: return@withLock null
            try {
                extractSinglePageTextWithPdfBox(pdDoc, pageIndex, wPt, hPt)
            } catch (t: Throwable) {
                null
            }
        }
    }

    /**
     * 用 PDFBox 提取指定页（0-based）的精确逐字符文本模型。
     * 关键修复：PDFTextStripper.processPage(page) 内部第一行判断 `currentPageNo < startPage` 则直接 return，
     * 而 currentPageNo 初始为 0、startPage 默认 1，因此直接调用 processPage(page) 永远跳过解析返回空文本！
     * 必须设置 setStartPage / setEndPage 后调用 getText(pdDoc)，由框架内部正确递增 currentPageNo 并只解析目标页内容流。
     */
    internal fun extractSinglePageTextWithPdfBox(
        pdDoc: PDDocument,
        pageIndex: Int,
        wPt: Float,
        hPt: Float
    ): PageTextModel? {
        val pageNum = (pageIndex + 1).coerceAtLeast(1)
        val collector = CharCollectorStripper()
        collector.setStartPage(pageNum)
        collector.setEndPage(pageNum)
        collector.sortByPosition = true
        collector.getText(pdDoc)
        val raw = collector.toRawTriples()
        return finalizeCharList(wPt, hPt, raw)
    }

    internal class CharCollectorStripper : PDFTextStripper() {
        private val items = ArrayList<Triple<Char, FloatArray, Int>>()
        private var pendingBreak = false
        private var lastRight = 0f
        private var lastBottom = 0f
        private var lastTop = 0f

        override fun processTextPosition(text: TextPosition) {
            val unicode = text.unicode ?: return
            if (unicode.isEmpty()) return
            // 过滤纯控制字符
            val visible = unicode.filter { !it.isISOControl() || it == ' ' }
            if (visible.isEmpty()) {
                pendingBreak = true
                return
            }

            val x = text.xDirAdj
            val bottom = text.yDirAdj
            val h = text.heightDir.takeIf { it > 0.5f } ?: text.height.takeIf { it > 0.5f } ?: 10f
            val top = bottom - h
            val w = text.widthDirAdj.takeIf { it > 0.2f } ?: text.width

            // 若上一处之后发生了换行（或垂直位置突变而水平回到左侧），插入分隔空格使跨行单词不相连
            val verticalJump = abs(top - lastTop) > max(h * 0.7f, 4f)
            val backToLeft = x < lastRight - w * 1.5f
            if (items.isNotEmpty() && (pendingBreak || verticalJump && backToLeft)) {
                items.add(Triple(' ', floatArrayOf(max(0f, lastRight), lastTop, max(0f, lastRight) + 2.5f, lastBottom), items.size))
            }
            pendingBreak = false

            val perW = (w / visible.length).coerceAtLeast(0.5f)
            for (i in visible.indices) {
                val ch = visible[i]
                val l = x + i * perW
                items.add(Triple(ch, floatArrayOf(l, top, l + perW, bottom), items.size))
                lastRight = l + perW
            }
            lastBottom = bottom
            lastTop = top
        }

        override fun writeLineSeparator() {
            pendingBreak = true
        }

        fun toRawTriples(): List<Triple<Char, FloatArray, Int>> = items
    }

    /**
     * 把原始字符条目整理成 PageTextModel：
     * 统一收缩连续空格、清理首尾空白、去掉页外异常框，重排 index 保证 chars[i].index == i 且 text[i] == chars[i].ch。
     */
    internal fun finalizeCharList(pageW: Float, pageH: Float, raw: List<Triple<Char, FloatArray, Int>>): PageTextModel {
        val valid = ArrayList<Triple<Char, FloatArray, Int>>()
        for (entry in raw) {
            val ch = entry.first
            val r = entry.second
            if (r[2] < -50f || r[0] > pageW + 50f || r[3] < -50f || r[1] > pageH + 50f) continue
            if (r[2] - r[0] <= 0.05f || r[3] - r[1] <= 0.05f) continue
            valid.add(Triple(if (ch.isWhitespace()) ' ' else ch, r, entry.third))
        }
        // 若整体 y 疑似底部原点（PDF 原始左下坐标未翻转）：典型表现是所有内容集中在底部下半区且高度分布反常
        if (valid.isNotEmpty()) {
            val tops = valid.map { it.second[1] }.sorted()
            val medianTop = tops[tops.size / 2]
            // PDFBox 正常基线 yDirAdj 是距顶部距离，正文中间页 medianTop 约 300~500；若底部原点则中位 top 会非常小且所有 top 都在底部附近（bottom-origin 翻转后 top 反而集中在下半区情况不同）
            // 这里做最保守的防御：不做盲翻转，避免误伤页脚附近的文本块。
        }

        val compact = ArrayList<Triple<Char, FloatArray, Int>>()
        for (entry in valid) {
            val ch = entry.first
            if (ch == ' ') {
                val prev = compact.lastOrNull()
                if (prev == null || prev.first == ' ') continue
            }
            compact.add(entry)
        }
        // 去掉末尾空格
        while (compact.isNotEmpty() && compact.last().first == ' ') compact.removeAt(compact.lastIndex)

        val boxes = ArrayList<CharBox>(compact.size)
        for (i in compact.indices) {
            val r = compact[i].second
            val l = r[0].coerceIn(0f, pageW)
            val t = r[1].coerceIn(0f, pageH)
            val rr = r[2].coerceIn(l + 0.2f, pageW.coerceAtLeast(l + 0.2f))
            val b = r[3].coerceIn(t + 0.2f, pageH.coerceAtLeast(t + 0.2f))
            boxes.add(CharBox(i, compact[i].first, l, t, rr, b))
        }
        val text = boxes.joinToString("") { it.ch.toString() }
        return PageTextModel(pageW, pageH, boxes, text, Integer.toHexString(text.hashCode()))
    }

    fun exportAnnotatedPdf(
        context: Context,
        doc: PdfDoc,
        indexes: List<InkIndex>,
        pageInks: Map<Int, List<InkStroke>>,
        outFile: File
    ) {
        init(context)
        outFile.parentFile?.mkdirs()
        ensurePdfBoxReady()

        val sortedByPage = indexes.groupBy { it.pageIndex }
        PDDocument.load(File(doc.path)).use { pdf ->
            for ((pageIdx, list) in sortedByPage) {
                if (pageIdx !in 0 until pdf.numberOfPages) continue
                val page = pdf.getPage(pageIdx)
                val pageH = page.mediaBox.height
                val existing = ArrayList<PDAnnotation>(try { page.annotations } catch (_: Exception) { emptyList() })

                for (item in list) {
                    if (item.quads.isEmpty()) continue
                    val annot = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                    annot.setPage(page)

                    val qFloats = FloatArray(item.quads.size * 8)
                    var k = 0
                    var minL = Float.MAX_VALUE
                    var maxR = -Float.MAX_VALUE
                    var minTop = Float.MAX_VALUE
                    var maxBottom = -Float.MAX_VALUE
                    for (q in item.quads) {
                        // PDF 原生坐标为左下原点：yPdf = pageHeightPt - yTopOrigin
                        val yTopPdf = pageH - q.top
                        val yBottomPdf = pageH - q.bottom
                        // 顺序：左上、右上、左下、右下（PDF 规范 quad points 逆时针/阅读顺序四点）
                        qFloats[k++] = q.left
                        qFloats[k++] = yTopPdf
                        qFloats[k++] = q.right
                        qFloats[k++] = yTopPdf
                        qFloats[k++] = q.left
                        qFloats[k++] = yBottomPdf
                        qFloats[k++] = q.right
                        qFloats[k++] = yBottomPdf

                        minL = minOf(minL, q.left)
                        maxR = maxOf(maxR, q.right)
                        minTop = minOf(minTop, q.top)
                        maxBottom = maxOf(maxBottom, q.bottom)
                    }
                    annot.quadPoints = qFloats
                    annot.setRectangle(PDRectangle(minL, pageH - maxBottom, (maxR - minL).coerceAtLeast(1f), (maxBottom - minTop).coerceAtLeast(1f)))

                    val r = ((item.color shr 16) and 0xFF) / 255f
                    val g = ((item.color shr 8) and 0xFF) / 255f
                    val b = (item.color and 0xFF) / 255f
                    try {
                        annot.color = PDColor(floatArrayOf(r, g, b), PDDeviceRGB.INSTANCE)
                    } catch (_: Exception) {}

                    val noteContent = buildString {
                        append("[InkIndex #${item.seqNo}] ")
                        if (item.hasAnyNote()) {
                            when (item.lastFormat) {
                                com.guzifeng.oppowrite.data.NoteFormat.TEXT -> append(item.noteText.ifBlank { item.notePreview() })
                                com.guzifeng.oppowrite.data.NoteFormat.MARKDOWN -> append(item.noteMarkdown.ifBlank { item.noteText })
                                com.guzifeng.oppowrite.data.NoteFormat.RICH -> append(item.noteRichHtml.replace(Regex("<[^>]+>"), "").ifBlank { item.noteText })
                                else -> append(item.notePreview())
                            }
                        } else {
                            append("（纯荧光标记）")
                        }
                    }.take(1800)
                    annot.setContents(noteContent)
                    annot.setTitlePopup("InkIndex #${item.seqNo}")
                    try {
                        // 构造标准外观流（如 PDFium 渲染导出预览时可显示高亮框；部分阅读器忽略外观流自行画高亮）
                        annot.constructAppearances(pdf)
                    } catch (_: Throwable) {}

                    existing.add(annot)
                }
                page.annotations = existing
            }
            pdf.save(outFile)
        }
    }
}
