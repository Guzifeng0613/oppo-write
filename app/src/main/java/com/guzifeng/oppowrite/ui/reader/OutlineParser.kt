package com.guzifeng.oppowrite.ui.reader

import com.guzifeng.oppowrite.data.OutlineNode
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.util.concurrent.TimeUnit

/**
 * PDF 目录大纲提取：
 * 1. 优先读取 PDF 内嵌 Outline（在 doc.session.lock 内安全访问 PdfBox 会话，带超时防阻塞主流程）；
 * 2. 若无内嵌大纲，纯逻辑函数 [buildSmartOutline] 从各页首行识别「第X章 / 1.1 / 考点X」等标题构建树。
 * 注意：所有读取均须在后台 IO 线程调用。
 */
object OutlineParser {

    private val chapterRegex = Regex("^第[一二三四五六七八九十百0-9]{1,6}[章节讲篇部](\\s|[:：、.]|[一-龥]).*")
    private val secRegex = Regex("^\\d+(\\.\\d+){1,2}[、.．\\s]+\\S.*")
    private val topNumRegex = Regex("^\\d{1,2}[、.．\\s]+\\S.*")
    private val labelRegex = Regex("^(考点|例题|题型|专题|模块|Chapter|CHAPTER|Part|PART)\\s*[0-9一二三四五六七八九十]+.*")

    /** 判断一行文本是否像章节标题，并返回层级（0=章/一级，1=1.1 节，2=1.1.1 小节）；不像标题返回 null。 */
    fun headingLevelOf(rawLine: String): Int? {
        val s = rawLine.trim().replace(Regex("\\s+"), " ")
        if (s.length !in 2..34) return null
        if (s.all { it.isDigit() || it == '.' || it == '．' }) return null
        if (s.endsWith("。") || s.endsWith(".") || s.endsWith("，") || s.endsWith("；")) return null
        if (Regex("^\\d+\\.\\d+\\.\\d+[、.．\\s]+\\S.*").matches(s)) return 2
        if (secRegex.matches(s)) {
            // 排除 3.14 之类小数点公式（点号后无空格且紧邻多位数字）
            val head = s.takeWhile { it.isDigit() || it == '.' }
            if (head.endsWith(".")) return 1
            val parts = head.split(".").filter { it.isNotBlank() }
            if (parts.size >= 2 && parts.drop(1).all { it.length <= 2 }) return 1
            return null
        }
        if (chapterRegex.matches(s)) return 0
        if (labelRegex.matches(s)) return 0
        if (topNumRegex.matches(s)) return 0
        return null
    }

    /** 纯 Kotlin：把扁平的 (title, pageIndex, level) 列表按层级组装为树（栈算法）。 */
    fun buildTreeFromFlat(flat: List<Triple<String, Int, Int>>): List<OutlineNode> {
        if (flat.isEmpty()) return emptyList()
        class MutableNode(var key: String, val title: String, val pageIndex: Int, val level: Int, val children: MutableList<MutableNode> = mutableListOf())

        val roots = ArrayList<MutableNode>()
        val stack = ArrayList<MutableNode>()
        var counter = 0
        for ((title, page, rawLevel) in flat) {
            val level = rawLevel.coerceIn(0, 5)
            val m = MutableNode("n_${counter++}", title, page.coerceAtLeast(0), level)
            while (stack.isNotEmpty() && stack.last().level >= level) stack.removeAt(stack.size - 1)
            if (stack.isEmpty()) roots.add(m) else stack.last().children.add(m)
            stack.add(m)
        }

        fun freeze(list: List<MutableNode>): List<OutlineNode> = list.map { m ->
            OutlineNode(m.key, m.title, m.pageIndex, m.level, freeze(m.children))
        }
        return freeze(roots)
    }

    /** 纯 Kotlin：从 (页码, 首行文本) 列表智能构造大纲树。 */
    fun buildSmartOutline(pageFirstLines: List<Pair<Int, String>>): List<OutlineNode> {
        val flat = ArrayList<Triple<String, Int, Int>>()
        for ((page, line) in pageFirstLines) {
            val lv = headingLevelOf(line) ?: continue
            val clean = line.trim().replace(Regex("\\s+"), " ")
            flat.add(Triple(clean, page, lv))
        }
        return buildTreeFromFlat(flat)
    }

    /** 后台读取 PDF 内嵌目录；失败或无大纲返回空列表。 */
    fun parseEmbeddedOutline(doc: PdfDoc): List<OutlineNode> {
        val session = doc.session
        val locked = try { session.lock.tryLock(700, TimeUnit.MILLISECONDS) } catch (_: Throwable) { false }
        if (!locked) return emptyList()
        return try {
            val pdDoc: PDDocument = session.obtainPdfBoxDoc() ?: return emptyList()
            val root = pdDoc.documentCatalog?.documentOutline ?: return emptyList()
            val counter = intArrayOf(0)
            val flat = ArrayList<Triple<String, Int, Int>>()

            fun pageIndexOf(target: com.tom_roush.pdfbox.pdmodel.PDPage?): Int {
                if (target == null) return -1
                return try {
                    var idx = 0
                    for (p in pdDoc.pages) {
                        if (p.cosObject === target.cosObject) return idx
                        idx++
                    }
                    -1
                } catch (_: Throwable) { -1 }
            }

            fun walkChildren(first: PDOutlineItem?, level: Int) {
                if (level > 6 || counter[0] > 450) return
                var cur: PDOutlineItem? = first
                var guard = 0
                while (cur != null && guard < 200 && counter[0] <= 450) {
                    val next = try { cur.nextSibling } catch (_: Throwable) { null }
                    val item = cur
                    cur = next
                    guard++
                    val title = try { item.title?.trim() } catch (_: Throwable) { null }
                    val kidsBefore = counter[0]
                    var ownPage = try { pageIndexOf(item.findDestinationPage(pdDoc)) } catch (_: Throwable) { -1 }
                    val keyIndex = counter[0]
                    if (!title.isNullOrBlank()) {
                        counter[0]++
                        // 先占位加入，子项递归后再回填父页码（若父项本身无目标页）
                        val placeholderIndex = flat.size
                        flat.add(Triple(title.take(80), ownPage, level))
                        val firstChildPlaceholder = flat.size
                        walkChildren(item.firstChild, level + 1)
                        if (ownPage < 0 && flat.size > firstChildPlaceholder) {
                            val childPage = flat[firstChildPlaceholder].second
                            if (childPage >= 0) flat[placeholderIndex] = Triple(title.take(80), childPage, level)
                        }
                    } else {
                        walkChildren(item.firstChild, level + 1)
                    }
                    @Suppress("UNUSED_VARIABLE") val kb = kidsBefore
                    @Suppress("UNUSED_VARIABLE") val ki = keyIndex
                }
            }

            walkChildren(root.firstChild, 0)
            if (flat.isEmpty()) return emptyList()
            buildTreeFromFlat(flat)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            session.lock.unlock()
        }
    }
}
