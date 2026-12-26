package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import com.guzifeng.oppowrite.R
import com.guzifeng.oppowrite.pdf.Chapter
import com.guzifeng.oppowrite.pdf.PdfDoc
import com.guzifeng.oppowrite.pdf.PdfEngine
import com.guzifeng.oppowrite.data.ReaderIndex
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.util.WorkThreads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ReaderNavigation(
    context: Context, private val scope: CoroutineScope,
    private val jump: (Int, Float) -> Unit
) : LinearLayout(context) {
    var marksFor: (Int) -> PageMarks? = { null }
    private val list = ListView(context)
    private val counter = context.caption("", 13f, Glass.muted)
    private var document: PdfDoc? = null
    private var page = 0
    private var offset = 0f
    private var chapters = emptyList<Chapter>()
    private var selected = 0
    private var hasBookmarks: Boolean? = null
    private var manuallySelected = false
    private val detected = sortedMapOf<Int, List<Chapter>>()
    private var loading: Job? = null
    private var refreshPending = false
    private val showDetected = Runnable {
        refreshPending = false
        if (hasBookmarks != false) return@Runnable
        chapters = detected.values.flatten()
        tabs.getChildAt(0).apply { isEnabled = true; alpha = 1f }
        if (!manuallySelected) tabs.select(0)
        refreshList()
    }
    private var cache: ReaderIndex? = null
    private val indexing = mutableSetOf<Int>()
    private val thumbnails = object : LruCache<Int, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val tabs = Segments(context, listOf("目录", "页面")) { manuallySelected = true; refreshList() }
    private val pages get() = tabs.selected == 1
    private val adapter = object : BaseAdapter() {
        override fun getCount() = if (pages) document?.pageCount ?: 0 else chapters.size
        override fun getItem(position: Int) = if (pages) Chapter("第 ${position + 1} 页", position, 0) else chapters[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = tabs.selected
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = convertView as? Cell ?: Cell(pages)
            cell.bind(getItem(position), selected == position)
            return cell
        }
    }

    init {
        orientation = VERTICAL
        setPadding(context.px(12), context.px(14), context.px(12), context.px(8))
        addView(tabs, MATCH_PARENT, context.px(44))
        list.apply {
            divider = null
            isVerticalScrollBarEnabled = false
            adapter = this@ReaderNavigation.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val chapter = this@ReaderNavigation.adapter.getItem(pos)
                jump(chapter.page, chapter.offsetPt)
            }
        }
        addView(list, LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = context.px(12) })
        addView(View(context).apply { setBackgroundColor(Glass.line) }, MATCH_PARENT, 1)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(context.icon(R.drawable.ic_chevron_left, "上一页") { jump(page - 1, 0f) }, context.px(48), context.px(48))
            counter.gravity = Gravity.CENTER
            addView(counter, LayoutParams(0, MATCH_PARENT, 1f))
            addView(context.icon(R.drawable.ic_chevron_right, "下一页") { jump(page + 1, 0f) }, context.px(48), context.px(48))
        }, MATCH_PARENT, context.px(52))
    }

    fun bind(doc: PdfDoc?, current: Int, index: ReaderIndex? = null) {
        removeCallbacks(showDetected)
        refreshPending = false
        loading?.cancel()
        loading = null
        cache = index
        indexing.clear()
        document = doc
        thumbnails.evictAll()
        chapters = emptyList()
        detected.clear()
        hasBookmarks = null
        manuallySelected = false
        page = current
        offset = 0f
        tabs.select(0)
        tabs.getChildAt(0).isEnabled = false
        refreshList()
        if (doc == null || index == null) return
        detected.putAll(index.inferred)
        fun display(outline: List<Chapter>) {
            if (document !== doc) return
            hasBookmarks = outline.isNotEmpty()
            chapters = outline.ifEmpty { detected.values.flatten() }
            val toc = tabs.getChildAt(0)
            toc.isEnabled = chapters.isNotEmpty()
            toc.alpha = if (toc.isEnabled) 1f else .45f
            if (chapters.isEmpty()) tabs.select(1)
            refreshList()
        }
        if (index.bookmarks != null) display(index.bookmarks)
        else loading = scope.launch {
            display(withContext(WorkThreads.io) { runCatching { index.outline(doc) }.getOrDefault(emptyList()) })
        }
    }

    fun indexed(page: Int) = cache?.hasText(page) == true && (hasBookmarks == true || page in detected)

    fun indexText(page: Int, model: PageTextModel) {
        val doc = document ?: return
        val index = cache ?: return
        if (indexed(page) || !indexing.add(page)) return
        scope.launch {
            try {
                loading?.join()
                if (document !== doc || indexed(page)) return@launch
                val save = !index.hasText(page)
                val infer = hasBookmarks == false && page !in detected
                val lines = withContext(WorkThreads.io) { index.index(page, model, save, infer) }
                if (document !== doc) return@launch
                index.markText(page)
                if (infer) {
                    detected[page] = lines
                    if (lines.isNotEmpty() && !refreshPending) {
                        // Show the first hit immediately. Batch subsequent list rebuilds for long books.
                        if (chapters.isEmpty()) showDetected.run() else {
                            refreshPending = true
                            postDelayed(showDetected, 150)
                        }
                    }
                }
            } finally {
                if (document === doc) indexing.remove(page)
            }
        }
    }

    private fun refreshList() {
        selected = -1
        update(page, offset)
    }

    fun update(current: Int, yPt: Float) {
        page = current
        offset = yPt
        val next = if (pages) page else chapters.indexOfLast {
            it.page < page || it.page == page && it.offsetPt <= yPt + 1f
        }.coerceAtLeast(0)
        val count = document?.pageCount ?: 0
        val label = if (count == 0) "" else "${current + 1} / $count"
        if (counter.text != label) counter.text = label
        if (next == selected) return
        selected = next
        adapter.notifyDataSetChanged()
        if (next !in list.firstVisiblePosition..list.lastVisiblePosition) list.setSelection(next)
    }

    fun refreshMarks(page: Int? = null) {
        if (!pages) return
        for (i in 0 until list.childCount) {
            val cell = list.getChildAt(i) as? Cell ?: continue
            if (cell.shownPage >= 0 && (page == null || page == cell.shownPage))
                cell.image.update(marksFor(cell.shownPage))
        }
    }

    private inner class Cell(private val thumbnail: Boolean) : LinearLayout(this@ReaderNavigation.context) {
        val number = context.caption("", 12f, Glass.muted)
        val name = context.caption("", 13.5f)
        val image = AnnotatedPagePreview(context)
        var shownPage = -1
        private var source: PdfDoc? = null
        var task: Job? = null
        init {
            orientation = if (thumbnail) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (thumbnail) {
                addView(image.view, MATCH_PARENT, context.px(148))
                name.gravity = Gravity.CENTER
            }
            name.maxLines = 2
            name.ellipsize = TextUtils.TruncateAt.END
            addView(name, if (thumbnail) LayoutParams(MATCH_PARENT, context.px(28)) else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (!thumbnail) {
                number.setPadding(context.px(6), 0, 0, 0)
                addView(number)
            }
            minimumHeight = context.px(48)
        }

        fun bind(chapter: Chapter, active: Boolean) {
            setPadding(context.px(11 + chapter.depth.coerceAtMost(3) * 8), context.px(9), context.px(11), context.px(9))
            background = if (active) context.surface(0xceffffff.toInt(), 13, Color.WHITE) else null
            name.text = chapter.title
            number.text = (chapter.page + 1).toString()
            number.setTextColor(if (active) Glass.blue else Glass.muted)
            name.setTextColor(if (active) Glass.blue else Glass.ink)
            name.typeface = if (active) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            if (!thumbnail) return
            val doc = document ?: return
            val same = shownPage == chapter.page && source === doc
            image.view.contentDescription = "第 ${chapter.page + 1} 页缩略图"
            val marks = marksFor(chapter.page)
            if (same && (task?.isActive == true || image.view.drawable != null)) {
                image.update(marks)
                return
            }
            task?.cancel()
            shownPage = chapter.page
            source = doc
            val cached = thumbnails.get(chapter.page)
            image.bind(cached, marks)
            if (cached == null) task = scope.launch {
                val bitmap = withContext(WorkThreads.render) {
                    runCatching { PdfEngine.renderPage(doc, chapter.page, context.px(132).coerceAtMost(360)) }.getOrNull()
                } ?: return@launch
                if (document === doc && shownPage == chapter.page) {
                    thumbnails.put(chapter.page, bitmap)
                    image.bind(bitmap, marksFor(chapter.page))
                }
            }
        }
    }
}
