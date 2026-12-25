package com.guzifeng.oppowrite.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.guzifeng.oppowrite.data.DocBookmark
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.NoteClassifier
import com.guzifeng.oppowrite.data.OutlineLogic
import com.guzifeng.oppowrite.data.OutlineNode
import com.guzifeng.oppowrite.data.NoteTag
import com.guzifeng.oppowrite.pdf.PdfDoc

/**
 * 左侧「索引 | 标签」导航栏（简页 Mac 原生风格）：
 * 索引：目录（树展开/折叠、全部展开收起、当前章节高亮） + 书签（+ 添加当前页） + 页面（真实缩略图 + 书签角标 + 分页懒加载）；
 * 标签：我的标签（彩色圆点 + 计数 + 增删） + 选中标签下的手写/富文本笔记小卡。
 */
class ReaderRailView(
    context: Context,
    private val thumbLoader: PageThumbnailLoader
) : LinearLayout(context) {

    interface Callback {
        fun onGoToPage(pageIndex: Int)
        fun onAddBookmarkRequest(pageIndex: Int)
        fun onRemoveBookmark(bookmarkId: String)
        fun onAddTagRequest()
        fun onRemoveTagRequest(tagId: String)
        fun onSelectTag(tagId: String?)
        fun onTagNoteClick(item: InkIndex)
    }

    var callback: Callback? = null

    private val topSeg: SegmentedControl
    private val bodyFrame: FrameLayout
    private val indexScroll: ScrollView
    private val indexColumn: LinearLayout
    private val outlineContainer: LinearLayout
    private val bookmarkContainer: LinearLayout
    private val thumbContainer: LinearLayout
    private val pageCountHeaderTv: TextView
    private val tocExpandAllIcon: UiGlyphView

    private val tagsScroll: ScrollView
    private val tagsColumn: LinearLayout
    private val tagListContainer: LinearLayout
    private val tagNotesContainer: LinearLayout

    private var docHash: String = ""
    private var doc: PdfDoc? = null
    private var pageCount: Int = 0
    private var currentPage: Int = 0

    private var outlineNodes: List<OutlineNode> = emptyList()
    private var expandedKeys: MutableSet<String> = mutableSetOf()
    private var activeOutlineKey: String? = null

    private data class OutlineRowRef(val node: OutlineNode, val row: LinearLayout, val title: TextView, val pageTv: TextView)
    private val outlineRowRefs = ArrayList<OutlineRowRef>()

    private var bookmarks: List<DocBookmark> = emptyList()
    private var bookmarkPages: Set<Int> = emptySet()

    private data class ThumbRef(
        val pageIndex: Int,
        val card: LinearLayout,
        val image: ImageView,
        val skeleton: LinearLayout,
        val bmBadge: UiGlyphView,
        val pageTv: TextView,
        var requestId: Long = 0L
    )
    private val thumbRefs = LinkedHashMap<Int, ThumbRef>()
    private var thumbMountedCount: Int = 0

    private var tags: List<NoteTag> = emptyList()
    private var selectedTagId: String? = null
    private var tagCounts: Map<String, Int> = emptyMap()
    private var tagNotes: List<InkIndex> = emptyList()
    private var tagNameResolver: (String?) -> String? = { null }

    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ReaderTheme.HAIRLINE_STRONG
        strokeWidth = 1f
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(ReaderTheme.RAIL_BG)
        setWillNotDraw(false)

        topSeg = SegmentedControl(context).apply {
            setItems(listOf("索引", "标签"))
            setSelectedIndex(0, notify = false)
            onSelected = { idx -> switchPage(idx == 1) }
        }
        addView(topSeg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32f)).apply {
            setMargins(dp(11f), dp(11f), dp(11f), dp(8f))
        })

        bodyFrame = FrameLayout(context)
        addView(bodyFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---------- 索引页 ----------
        indexScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
        indexColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(9f), 0, dp(9f), dp(24f))
        }
        indexScroll.addView(indexColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 目录小节头
        tocExpandAllIcon = icon(UiGlyphView.CHEV_DOWN, 13f, ReaderTheme.INK_3)
        val tocHeader = sectionHeader("目录", rightView = iconBox(tocExpandAllIcon, 26f) { toggleExpandAll() })
        indexColumn.addView(tocHeader)
        outlineContainer = LinearLayout(context).apply { orientation = VERTICAL }
        indexColumn.addView(outlineContainer)

        // 书签小节头
        val addBmBtn = iconBox(icon(UiGlyphView.PLUS, 14f, ReaderTheme.INK_3), 26f) { callback?.onAddBookmarkRequest(currentPage) }
        indexColumn.addView(sectionHeader("书签", rightView = addBmBtn, topMarginDp = 10f))
        bookmarkContainer = LinearLayout(context).apply { orientation = VERTICAL }
        indexColumn.addView(bookmarkContainer)

        // 页面小节头
        pageCountHeaderTv = TextView(context).apply {
            text = "共 0 页"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ReaderTheme.INK_3)
        }
        val pageRight = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        pageRight.addView(pageCountHeaderTv)
        indexColumn.addView(sectionHeader("页面", rightView = pageRight, topMarginDp = 10f))
        thumbContainer = LinearLayout(context).apply { orientation = VERTICAL }
        indexColumn.addView(thumbContainer)

        bodyFrame.addView(indexScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ---------- 标签页 ----------
        tagsScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; visibility = GONE }
        tagsColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10f), 0, dp(10f), dp(20f))
        }
        tagsScroll.addView(tagsColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val addTagBtn = iconBox(icon(UiGlyphView.PLUS, 14f, ReaderTheme.INK_3), 26f) { callback?.onAddTagRequest() }
        tagsColumn.addView(sectionHeader("我的标签", rightView = addTagBtn, leftPaddingDp = 2f))
        tagListContainer = LinearLayout(context).apply { orientation = VERTICAL }
        tagsColumn.addView(tagListContainer)
        tagNotesContainer = LinearLayout(context).apply { orientation = VERTICAL }
        tagsColumn.addView(tagNotesContainer)

        bodyFrame.addView(tagsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        indexScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (thumbMountedCount < pageCount) {
                val child = indexScroll.getChildAt(0) ?: return@setOnScrollChangeListener
                if (child.bottom - (indexScroll.height + scrollY) < dp(700f)) {
                    mountMoreThumbs(40)
                }
            }
        }

        renderOutlineTree()
        renderBookmarks()
        renderTagList()
        renderTagNotes()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawLine(width - 1f, 0f, width - 1f, height.toFloat(), hairlinePaint)
    }

    private fun dp(v: Float): Int = ReaderTheme.dp(context, v)

    private fun icon(kind: Int, sizeDp: Float, color: Int): UiGlyphView = UiGlyphView(context).apply {
        glyph = kind
        tint = color
        layoutParams = FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER)
    }

    private fun iconBox(icon: View, boxDp: Float, onClick: () -> Unit): FrameLayout = FrameLayout(context).apply {
        addView(icon)
        background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
        setOnClickListener { onClick() }
    }

    private fun sectionHeader(label: String, rightView: View, topMarginDp: Float = 0f, leftPaddingDp: Float = 4f): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(leftPaddingDp), 0, dp(2f), 0)
        }
        val tv = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ReaderTheme.INK_3)
        }
        row.addView(tv, LinearLayout.LayoutParams(0, dp(28f), 1f).also { it.gravity = Gravity.CENTER_VERTICAL })
        // 让左侧文字垂直居中
        tv.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        row.addView(rightView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)))
        row.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28f)).apply { topMargin = dp(topMarginDp) }
        return row
    }

    private fun switchPage(showTags: Boolean) {
        indexScroll.visibility = if (showTags) GONE else VISIBLE
        tagsScroll.visibility = if (showTags) VISIBLE else GONE
    }

    fun setSelectedTab(isTags: Boolean) {
        topSeg.setSelectedIndex(if (isTags) 1 else 0, notify = false)
        switchPage(isTags)
    }

    fun isTagTab(): Boolean = topSeg.getSelectedIndex() == 1

    // ==================== 文档绑定与外部数据更新 ====================

    fun bindDocument(docHash: String, doc: PdfDoc?, pageCount: Int) {
        if (this.docHash.isNotEmpty() && this.docHash != docHash) {
            thumbLoader.releaseDoc(this.docHash)
        }
        this.docHash = docHash
        this.doc = doc
        this.pageCount = pageCount.coerceAtLeast(0)
        currentPage = 0
        outlineNodes = emptyList()
        expandedKeys = mutableSetOf()
        activeOutlineKey = null
        bookmarks = emptyList()
        bookmarkPages = emptySet()
        selectedTagId = null

        thumbContainer.removeAllViews()
        thumbRefs.clear()
        thumbMountedCount = 0
        pageCountHeaderTv.text = "共 $pageCount 页"
        renderOutlineTree()
        renderBookmarks()
        renderTagList()
        renderTagNotes()

        if (doc != null && pageCount > 0) mountMoreThumbs(minOf(40, pageCount))
        setCurrentPage(0)
    }

    fun setOutline(nodes: List<OutlineNode>) {
        outlineNodes = nodes
        if (expandedKeys.isEmpty() && nodes.isNotEmpty()) {
            // 默认展开前 8 个一级节点，兼顾可见性与紧凑（页数多的讲义一目了然）
            expandedKeys = nodes.take(8).map { it.key }.toMutableSet()
        }
        renderOutlineTree()
        updateActiveOutline(currentPage)
    }

    fun setBookmarks(list: List<DocBookmark>) {
        bookmarks = list.sortedWith(compareBy<DocBookmark> { it.pageIndex }.thenBy { it.createdAt })
        bookmarkPages = bookmarks.map { it.pageIndex }.toSet()
        renderBookmarks()
        refreshThumbStyles()
    }

    fun setTags(tags: List<NoteTag>, selectedTagId: String?, noteCountByTag: Map<String, Int>) {
        this.tags = tags
        this.selectedTagId = if (tags.any { it.id == selectedTagId }) selectedTagId else null
        this.tagCounts = noteCountByTag
        renderTagList()
        renderTagNotes()
    }

    fun setTagNotes(items: List<InkIndex>, tagNameOf: (String?) -> String?) {
        this.tagNotes = items
        this.tagNameResolver = tagNameOf
        renderTagNotes()
    }

    fun setCurrentPage(pageIndex: Int) {
        val p = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val changed = currentPage != p
        currentPage = p
        updateActiveOutline(p)
        if (changed || thumbRefs.isNotEmpty()) {
            refreshThumbStyles()
            ensureThumbVisible(p)
            // 为当前阅读页附近的缩略图发高优先级渲染请求
            val d = doc ?: return
            val range = (p - 2).coerceAtLeast(0)..(p + 6).coerceAtMost(pageCount - 1)
            for (idx in range) requestThumbFor(idx, highPriority = true)
        }
    }

    private fun ensureThumbVisible(page: Int) {
        if (page < thumbMountedCount && thumbRefs.containsKey(page)) return
        val target = minOf(pageCount, ((page / 40) + 1) * 40)
        if (target > thumbMountedCount) mountMoreThumbs(target - thumbMountedCount)
        thumbRefs[page]?.card?.post {
            indexScroll.smoothScrollTo(0, (thumbRefs[page]?.card?.top ?: 0) - dp(80f))
        }
    }

    // ==================== 目录树 ====================

    private fun toggleExpandAll() {
        val allKeys = OutlineLogic.allKeys(outlineNodes)
        if (allKeys.isEmpty()) return
        if (expandedKeys.containsAll(allKeys)) {
            expandedKeys = OutlineLogic.topLevelKeys(outlineNodes).toMutableSet()
        } else {
            expandedKeys = allKeys.toMutableSet()
        }
        tocExpandAllIcon.rotation = if (expandedKeys.containsAll(allKeys)) 0f else 180f
        renderOutlineTree()
        updateActiveOutline(currentPage)
    }

    private fun renderOutlineTree() {
        outlineContainer.removeAllViews()
        outlineRowRefs.clear()
        if (outlineNodes.isEmpty()) {
            val empty = TextView(context).apply {
                text = if (doc == null) "打开文献后显示目录" else "正在识别目录，或直接浏览下方页面缩略图…"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ReaderTheme.INK_4)
                setPadding(dp(8f), dp(4f), dp(8f), dp(6f))
                setLineSpacing(dp(2f).toFloat(), 1f)
            }
            outlineContainer.addView(empty)
            return
        }
        val visible = OutlineLogic.flatten(outlineNodes, expandedKeys)
        for (node in visible) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val indent = 3 + node.level * 12
                setPadding(dp(indent.toFloat()), 0, dp(6f), 0)
                minimumHeight = dp(27f)
            }

            // caret 小三角（点击只切折叠/展开）
            val caretHolder = FrameLayout(context)
            if (node.children.isNotEmpty()) {
                val caret = icon(UiGlyphView.CARET, 10f, ReaderTheme.INK_3)
                caret.rotation = if (expandedKeys.contains(node.key)) 0f else -90f
                caretHolder.addView(caret)
                caretHolder.background = ReaderTheme.ripple(Color.TRANSPARENT, 4f, context)
                caretHolder.setOnClickListener {
                    if (expandedKeys.contains(node.key)) expandedKeys.remove(node.key) else expandedKeys.add(node.key)
                    renderOutlineTree()
                    updateActiveOutline(currentPage)
                }
            }
            row.addView(caretHolder, LinearLayout.LayoutParams(dp(18f), dp(26f)))

            val titleTv = TextView(context).apply {
                text = node.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (node.level == 0) 12f else 11.5f)
                setTextColor(if (node.level == 0) ReaderTheme.INK_1 else ReaderTheme.INK_2)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(titleTv, LinearLayout.LayoutParams(0, dp(27f), 1f))

            val pageTv = TextView(context).apply {
                text = if (node.pageIndex >= 0) "${node.pageIndex + 1}" else ""
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(ReaderTheme.INK_3)
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
            }
            row.addView(pageTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(27f)).apply { marginStart = dp(6f) })

            row.background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
            row.setOnClickListener {
                if (node.children.isNotEmpty() && !expandedKeys.contains(node.key)) expandedKeys.add(node.key)
                if (node.pageIndex >= 0) callback?.onGoToPage(node.pageIndex)
                renderOutlineTree()
                updateActiveOutline(currentPage)
            }

            outlineContainer.addView(row)
            outlineRowRefs.add(OutlineRowRef(node, row, titleTv, pageTv))
        }
    }

    private fun updateActiveOutline(page: Int) {
        val key = OutlineLogic.activeKeyForPage(outlineNodes, page)
        if (key != activeOutlineKey) {
            activeOutlineKey = key
            for (ref in outlineRowRefs) {
                val sel = ref.node.key == key
                ref.row.background = if (sel) ReaderTheme.bg(ReaderTheme.ACCENT_SOFT, 6f, context = context)
                    else ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
                ref.title.setTextColor(if (sel) ReaderTheme.ACCENT else if (ref.node.level == 0) ReaderTheme.INK_1 else ReaderTheme.INK_2)
                ref.title.setTypeface(ref.title.typeface, if (sel || ref.node.level == 0) Typeface.BOLD else Typeface.NORMAL)
                ref.pageTv.setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_3)
            }
        }
    }

    // ==================== 书签 ====================

    private fun renderBookmarks() {
        bookmarkContainer.removeAllViews()
        if (bookmarks.isEmpty()) {
            val hint = TextView(context).apply {
                text = "点右上角 + 收藏当前页"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ReaderTheme.INK_4)
                setPadding(dp(8f), dp(2f), dp(8f), dp(4f))
            }
            bookmarkContainer.addView(hint)
            return
        }
        for (bm in bookmarks) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6f), 0, dp(4f), 0)
                background = ReaderTheme.ripple(Color.TRANSPARENT, 6f, context)
                setOnClickListener { callback?.onGoToPage(bm.pageIndex) }
            }
            val bmIcon = icon(UiGlyphView.BOOKMARK, 13f, ReaderTheme.ACCENT)
            bmIcon.filled = true
            row.addView(bmIcon, LinearLayout.LayoutParams(dp(18f), dp(28f)))

            val titleTv = TextView(context).apply {
                text = bm.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ReaderTheme.INK_1)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(titleTv, LinearLayout.LayoutParams(0, dp(28f), 1f).apply { marginStart = dp(4f) })

            val pTv = TextView(context).apply {
                text = "P.${bm.pageIndex + 1}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(ReaderTheme.INK_3)
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(pTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)).apply { marginStart = dp(4f) })

            val delBox = iconBox(icon(UiGlyphView.CLOSE, 11f, ReaderTheme.INK_4), 22f) {
                callback?.onRemoveBookmark(bm.id)
            }
            row.addView(delBox, LinearLayout.LayoutParams(dp(24f), dp(26f)).apply { marginStart = dp(2f) })
            bookmarkContainer.addView(row)
        }
    }

    // ==================== 页面真实缩略图（分页懒加载 + 优先级渲染） ====================

    private fun mountMoreThumbs(count: Int) {
        val end = minOf(pageCount, thumbMountedCount + count)
        for (i in thumbMountedCount until end) {
            val ref = buildThumbCard(i)
            thumbRefs[i] = ref
            thumbContainer.addView(ref.card)
            requestThumbFor(i, highPriority = false)
        }
        thumbMountedCount = end
        refreshThumbStyles()
    }

    private fun buildThumbCard(page: Int): ThumbRef {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(2f))
            setOnClickListener { callback?.onGoToPage(page) }
        }

        val imageFrame = FrameLayout(context)
        val skeleton = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }
        for (k in 0 until 5) {
            val bar = View(context).apply { setBackgroundColor(Color.rgb(226, 231, 240)) }
            skeleton.addView(bar, LinearLayout.LayoutParams(if (k % 3 == 2) dp(78f) else dp(104f), dp(6f)).apply {
                topMargin = dp(5f); bottomMargin = dp(5f)
            })
        }
        val img = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        val bmBadge = icon(UiGlyphView.BOOKMARK, 15f, ReaderTheme.ACCENT)
        bmBadge.filled = true
        bmBadge.visibility = GONE
        val bmBadgeBg = FrameLayout(context).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0.92f
            addView(bmBadge)
        }

        imageFrame.addView(skeleton, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        imageFrame.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val badgeLp = FrameLayout.LayoutParams(dp(20f), dp(24f), Gravity.TOP or Gravity.END).apply { topMargin = dp(2f); marginEnd = dp(2f) }
        imageFrame.addView(bmBadgeBg, badgeLp)
        bmBadge.tag = bmBadgeBg

        card.addView(imageFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(148f)))

        val tv = TextView(context).apply {
            text = "第 ${page + 1} 页"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
        }
        card.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24f)))

        val ref = ThumbRef(page, card, img, skeleton, bmBadge, tv)
        img.tag = ref
        return ref
    }

    private fun requestThumbFor(page: Int, highPriority: Boolean) {
        val d = doc ?: return
        val ref = thumbRefs[page] ?: return
        val expectedHash = docHash
        val density = context.resources.displayMetrics.density
        val wPx = (140 * density).toInt().coerceAtLeast(120)
        thumbLoader.request(expectedHash, d, page, wPx, highPriority) { bmp ->
            val currentRef = thumbRefs[page]
            if (bmp != null && !bmp.isRecycled && currentRef === ref && docHash == expectedHash) {
                currentRef.image.setImageBitmap(bmp)
                currentRef.skeleton.visibility = GONE
            }
        }
    }

    private fun refreshThumbStyles() {
        for ((p, ref) in thumbRefs) {
            val sel = p == currentPage
            ref.card.background = if (sel) ReaderTheme.bg(ReaderTheme.ACCENT_SOFT, 8f, ReaderTheme.ACCENT, 1.8f, context)
                else ReaderTheme.bg(ReaderTheme.CARD_WHITE, 8f, ReaderTheme.HAIRLINE, 1f, context)
            ref.pageTv.setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_3)
            ref.pageTv.setTypeface(ref.pageTv.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
            ref.bmBadge.visibility = if (bookmarkPages.contains(p)) VISIBLE else GONE
            (ref.bmBadge.tag as? View)?.visibility = if (bookmarkPages.contains(p)) VISIBLE else GONE
            ref.card.layoutParams = (ref.card.layoutParams as? LinearLayout.LayoutParams)?.apply {
                topMargin = dp(3f)
                bottomMargin = dp(5f)
                marginStart = dp(1f)
                marginEnd = dp(1f)
            } ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    // ==================== 标签页 ====================

    private fun renderTagList() {
        tagListContainer.removeAllViews()
        if (tags.isEmpty()) {
            val hint = TextView(context).apply {
                text = "暂无标签，点上方 + 新建标签给笔记分类"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ReaderTheme.INK_4)
                setPadding(dp(4f), dp(4f), dp(4f), dp(10f))
                setLineSpacing(dp(2f).toFloat(), 1f)
            }
            tagListContainer.addView(hint)
            return
        }
        for (tag in tags) {
            val sel = tag.id == selectedTagId
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), 0, dp(4f), 0)
                background = if (sel) ReaderTheme.bg(ReaderTheme.ACCENT_SOFT, 7f, context = context)
                    else ReaderTheme.ripple(Color.TRANSPARENT, 7f, context)
                setOnClickListener { callback?.onSelectTag(if (tag.id == selectedTagId) null else tag.id) }
            }
            val dot = View(context).apply { background = ReaderTheme.circle(tag.color) }
            row.addView(dot, LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { marginEnd = dp(9f) })

            val nameTv = TextView(context).apply {
                text = tag.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_1)
                setTypeface(typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(nameTv, LinearLayout.LayoutParams(0, dp(32f), 1f))

            val countTv = TextView(context).apply {
                text = "${tagCounts[tag.id] ?: 0}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(if (sel) ReaderTheme.ACCENT else ReaderTheme.INK_3)
            }
            row.addView(countTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32f)))

            val del = iconBox(icon(UiGlyphView.CLOSE, 11f, ReaderTheme.INK_4), 22f) { callback?.onRemoveTagRequest(tag.id) }
            row.addView(del, LinearLayout.LayoutParams(dp(24f), dp(28f)).apply { marginStart = dp(2f) })
            tagListContainer.addView(row)
        }
        tagListContainer.addView(View(context).apply { setBackgroundColor(ReaderTheme.HAIRLINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)).apply {
            topMargin = dp(8f); bottomMargin = dp(8f)
        })
    }

    private fun renderTagNotes() {
        tagNotesContainer.removeAllViews()
        if (tagNotes.isEmpty()) {
            val hint = TextView(context).apply {
                text = if (tags.isEmpty()) "保存手写或富文本笔记时选择标签，\n就能在这里按标签快速归类查看。" else "该标签下暂无笔记\n在右侧书写笔记时选择这个标签即可添加。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ReaderTheme.INK_4)
                setPadding(dp(4f), dp(2f), dp(4f), dp(8f))
                setLineSpacing(dp(3f).toFloat(), 1f)
            }
            tagNotesContainer.addView(hint)
            return
        }
        for (item in tagNotes) {
            val isInk = NoteClassifier.isHandwriting(item)
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                background = ReaderTheme.bg(ReaderTheme.WHITE, 8f, ReaderTheme.HAIRLINE, 1f, context)
                setOnClickListener { callback?.onTagNoteClick(item) }
            }

            val head = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val badge = TextView(context).apply {
                text = if (isInk) "手写" else "富文本"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(5f), dp(1f), dp(5f), dp(1f))
                setTextColor(if (isInk) ReaderTheme.ACCENT else ReaderTheme.INK_2)
                background = ReaderTheme.bg(if (isInk) ReaderTheme.ACCENT_SOFT else ReaderTheme.BADGE_GRAY_BG, 4f, context = context)
            }
            head.addView(badge)
            val pTv = TextView(context).apply {
                text = "P.${item.pageIndex + 1}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(ReaderTheme.INK_3)
            }
            head.addView(pTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) })
            head.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            val tName = tagNameResolver(tagLookupFn(item))
            if (!tName.isNullOrBlank()) {
                val tagTv = TextView(context).apply {
                    text = "#$tName"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTextColor(ReaderTheme.ACCENT)
                    maxLines = 1
                }
                head.addView(tagTv)
            }
            card.addView(head)

            if (isInk) {
                val preview = InkStrokePreviewView(context).apply {
                    strokes = item.inkStrokes
                    innerPaddingDp = 5f
                }
                val wrap = FrameLayout(context).apply {
                    background = ReaderTheme.bg(ReaderTheme.WHITE, 6f, ReaderTheme.HAIRLINE, 1f, context)
                    addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                }
                card.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62f)).apply { topMargin = dp(6f) })
            } else {
                val body = TextView(context).apply {
                    text = NoteClassifier.richPreviewText(item).ifBlank { item.quotedText }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(ReaderTheme.INK_2)
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setLineSpacing(dp(2f).toFloat(), 1f)
                }
                card.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5f) })
            }
            tagNotesContainer.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8f)
            })
        }
    }

    private var tagLookupFn: (InkIndex) -> String? = { null }

    /** 由外部传入 indexId -> tagId 映射，tagNameOf 参数为 tagId 返回名称，确保标签小卡右上角 #标签名 准确显示。 */
    fun setTagLookup(lookup: (InkIndex) -> String?) {
        tagLookupFn = lookup
        renderTagNotes()
    }
}
