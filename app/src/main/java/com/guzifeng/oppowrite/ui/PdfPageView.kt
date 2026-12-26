package com.guzifeng.oppowrite.ui

import android.os.SystemClock
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import com.guzifeng.oppowrite.data.InkIndex
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.PageTextModel
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.pdf.StrokeTextRecognizer
import com.guzifeng.oppowrite.pdf.ReadingFlowCore
import com.guzifeng.oppowrite.data.MatchBlock
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.max

/**
 * 单页 PDF 组合视图（主控整合层）：
 * 底层：PdfEngine 渲染出的 PDF 页面 Bitmap
 * 中层：HighlightOverlayView —— 已保存荧光高亮、划动中淡灰预览、回溯闪烁强调、有笔记时才绘制的小笔图标
 * 顶层：InkPadView —— PEN / ERASER 模式自由手写笔迹与橡皮（HIGHLIGHT / TRANSLATE 模式放行触摸给下层划词）
 */
class PdfPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    interface Callbacks {
        /** 荧光划词松手并识别到文字块：保留灰色选区，用户选色后才分配序号并入库。 */
        fun onHighlightDraftCreated(drafts: List<InkIndex>, anchorScreenRect: Rect)
        /** 点击了已有荧光高亮或其右侧的小笔图标：打开笔记编辑区并同步侧栏。 */
        fun onHighlightClicked(item: InkIndex, anchorInPageView: RectF)
        /** 翻译模式下划过文字松手：触发本地/API 翻译。 */
        fun onTranslateRequested(pageView: PdfPageView, text: String, anchorInPageView: RectF)
        /** 页面自由手写笔画发生变化（落笔或橡皮擦除后），宿主负责持久化。 */
        fun onFreeInkChanged(pageIndex: Int, strokes: List<InkStroke>)
        fun onPalmRejected()
        fun onPenModeRequestFromInkPad(mode: ToolMode) {}
    }

    var callbacks: Callbacks? = null

    var pageIndex: Int = 0
        private set
    var docHash: String = ""
        private set
    var pageWidthPt: Float = 595.28f
        private set
    var pageHeightPt: Float = 841.89f
        private set

    private var currentScalePxPerPt: Float = 1.8f

    var toolMode: ToolMode = ToolMode.HIGHLIGHT
        set(value) {
            if (field == value) return
            field = value
            inkPadView.mode = value
            if (value != ToolMode.HIGHLIGHT) clearPreview()
            invalidateOverlay()
        }

    var penColor: Int = 0xFF1F2937.toInt()
        set(value) {
            field = value
            inkPadView.penColor = value
        }

    var penWidthPt: Float = 2.2f
        set(value) {
            field = value
            inkPadView.penWidthPt = value
        }

    var fingerDrawingEnabled: Boolean = false
        set(value) {
            field = value
            inkPadView.fingerDrawingEnabled = value
        }

    var shapeHoldEnabled: Boolean = true
        set(value) {
            field = value
            inkPadView.shapeHoldEnabled = value
        }

    private val pageImageView: ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        setBackgroundColor(Color.WHITE)
    }

    private val overlayView: HighlightOverlayView = HighlightOverlayView(context)
    val inkPadView: InkPadView = InkPadView(context)

    private var highlights: List<InkIndex> = emptyList()
    private var pageText: PageTextModel? = null
    private var selectionLayout: com.guzifeng.oppowrite.pdf.StrokeTextCore.PageLayout? = null
    private var renderedBitmap: Bitmap? = null

    // 划词/划翻译临时状态
    private var tracking: Boolean = false
    private var scrollHandoff: Boolean = false
    private val trackPointsPx = ArrayList<PointF>()
    var neighborPage: (Int) -> PdfPageView? = { null }
    private var neighborPreview: PdfPageView? = null
    private var touchedText = false
    private var previewScheduled = false
    private var gesture = 0L
    private val refreshPreview = Runnable {
        previewScheduled = false
        if (tracking && !scrollHandoff) {
            val fragments = fragments(trackPointsPx)
            val other = fragments.keys.firstOrNull { it !== this }
            if (neighborPreview !== other) neighborPreview?.previewSelection(emptyList())
            neighborPreview = other
            for ((page, points) in fragments) {
                page.previewSelection(page.recognize(points)?.rectsPt.orEmpty())
            }
        }
    }
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var pendingClickIndex: InkIndex? = null
    private var fingerTouchOnly: Boolean = false
    private var palmBlocked = false
    private var suppressPalmNoticeUntil = 0L

    // 回溯闪烁动画状态
    private var flashingIndexId: String? = null
    private var flashPhase: Float = 0f
    private var flashAnimator: ValueAnimator? = null

    /** 荧光高亮厚度倍率（相对字高，默认 1.3 倍，可在设置面板调节）。 */
    var highlightWidthScale: Float = 1.3f
        set(value) {
            field = value.coerceIn(0.7f, 2.4f)
            overlayView.invalidate()
        }

    // 小笔图标命中热区（视觉图标极小极淡，点击热区独立保持足够大方便点中）
    private val badgeHitCenters = ArrayList<Triple<String, Float, Float>>()
    private val badgeRadiusPx: Float get() = 6.5f * resources.displayMetrics.density


    /** 根据硬件加速设置开启/关闭荧光覆盖层的离屏纹理层；超大页面强制回退 LAYER_TYPE_NONE 防显存暴涨。 */
    fun applyHardwareLayerAcceleration(enabled: Boolean) {
        val estimatedPxH = pageHeightPt * currentScalePxPerPt
        val safeToUseHardware = enabled && estimatedPxH <= 4096f
        val overlayType = if (safeToUseHardware) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (overlayView.layerType != overlayType) overlayView.setLayerType(overlayType, null)
        // 手写层始终用直接硬件 Canvas 画笔画，避免整页离屏重绘
        if (inkPadView.layerType != View.LAYER_TYPE_NONE) inkPadView.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /** 页面卸载回收时释放引用与动画，防止泄漏和后台无效重绘。 */
    fun releaseResources() {
        flashAnimator?.cancel()
        flashAnimator = null
        clearPreview()
        renderedBitmap = null
        pageImageView.setImageBitmap(null)
    }

    init {
        isClickable = true
        setBackgroundColor(Color.WHITE)
        elevation = 0f
        addView(pageImageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inkPadView.inkListener = object : InkPadView.InkListener {
            override fun onStrokeCommitted(stroke: InkStroke) {
                callbacks?.onFreeInkChanged(pageIndex, inkPadView.strokes)
            }

            override fun onStrokesErased(erasedIds: List<Int>, remaining: List<InkStroke>) {
                if (erasedIds.isNotEmpty()) callbacks?.onFreeInkChanged(pageIndex, remaining)
            }

            override fun onInkStateChanged(hasInk: Boolean) {}

            override fun onPalmRejected() {
                clearPreview()
                callbacks?.onPalmRejected()
            }
        }
        inkPadView.onDoubleTapEraserToggle = {
            // 预留笔尖快捷切换回调（笔身双击由 MainActivity 广播统一处理）
            callbacks?.onPenModeRequestFromInkPad(ToolMode.ERASER)
        }
        addView(inkPadView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inkPadView.mode = toolMode
    }

    /** 绑定一页的基础信息与已有高亮/手写数据。 */
    fun bind(
        docHash: String,
        pageIndex: Int,
        widthPt: Float,
        heightPt: Float,
        highlights: List<InkIndex>,
        savedStrokes: List<InkStroke>
    ) {
        this.docHash = docHash
        this.pageIndex = pageIndex
        this.pageWidthPt = widthPt
        this.pageHeightPt = heightPt
        this.highlights = highlights.filter { it.pageIndex == pageIndex }
        inkPadView.setStrokes(savedStrokes)
        clearPreview()
        invalidateOverlay()
    }

    /** 调整页面显示缩放（pt -> px）。重设布局尺寸并通知手写层比例。 */
    fun applyScale(scalePxPerPt: Float) {
        currentScalePxPerPt = scalePxPerPt
        val w = (pageWidthPt * scalePxPerPt).toInt().coerceAtLeast(64)
        val h = (pageHeightPt * scalePxPerPt).toInt().coerceAtLeast(64)
        inkPadView.pxPerPt = scalePxPerPt
        val lp = layoutParams
        if (lp != null && (lp.width != w || lp.height != h)) {
            lp.width = w
            lp.height = h
            layoutParams = lp
        } else {
            layoutParams = LayoutParams(w, h)
        }
        clearPreview()
        invalidateOverlay()
        requestLayout()
    }

    fun getScalePxPerPt(): Float = currentScalePxPerPt

    internal fun showPreview(preview: AnnotatedPagePreview) {
        preview.bind(renderedBitmap, PageMarks(pageWidthPt, pageHeightPt, highlights,
            inkPadView.strokes.toList(), highlightWidthScale))
    }

    fun setRenderedBitmap(bitmap: Bitmap) {
        renderedBitmap = bitmap
        pageImageView.setImageBitmap(bitmap)
    }

    fun setPageText(model: PageTextModel) {
        if (pageText === model) return
        selectionLayout = null
        pageText = model
        overlayView.invalidateBridges()
        // 若文本层后加载完成，重绘可能存在的微调用层
        invalidateOverlay()
    }

    /** The host lazily loads missing text, then retries the same gesture. */
    var onMissingPageText: ((PdfPageView, () -> Unit) -> Unit)? = null

    fun hasPageText(): Boolean = pageText != null

    fun setHighlights(list: List<InkIndex>) {
        overlayView.invalidateBridges()
        highlights = list.filter { it.pageIndex == pageIndex }
        invalidateOverlay()
    }

    fun getHighlightsOnPage(): List<InkIndex> = highlights

    /** 索引回溯时调用：让对应高亮框外圈闪动 2.4 秒，用户一眼找到位置。 */
    fun highlightAndFlash(indexId: String) {
        flashingIndexId = indexId
        flashPhase = 0f
        flashAnimator?.cancel()
        flashAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2400L
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                flashPhase = va.animatedValue as Float
                overlayView.invalidate()
            }
            start()
        }
        overlayView.invalidate()
    }

    /** 计算指定高亮在本页 View 坐标系（px）中的外包矩形，用于定位批注。 */
    fun getHighlightRectInView(indexId: String): RectF? {
        val item = highlights.firstOrNull { it.indexId == indexId } ?: return null
        if (item.quads.isEmpty()) return null
        val out = RectF(
            item.quads.minOf { it.left } * currentScalePxPerPt,
            item.quads.minOf { it.top } * currentScalePxPerPt,
            item.quads.maxOf { it.right } * currentScalePxPerPt,
            item.quads.maxOf { it.bottom } * currentScalePxPerPt
        )
        // 若有小笔图标，把图标区域也包含进锚点右侧
        if (item.hasAnyNote()) out.right += 30f * resources.displayMetrics.density
        return out
    }

    private fun invalidateOverlay() {
        overlayView.invalidate()
    }

    private fun clearPreview() {
        tracking = false
        scrollHandoff = false
        palmBlocked = false
        gesture++
        pendingClickIndex = null
        trackPointsPx.clear()
        clearDrag()
    }

    private fun clearDrag() {
        removeCallbacks(refreshPreview)
        previewScheduled = false
        neighborPreview?.previewSelection(emptyList())
        neighborPreview = null
        overlayView.setPreviewRects(emptyList())
    }

    // ==================== 触摸处理 ====================

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // PEN / ERASER 模式下若来自手写笔（或开启了手指书写），提前锁定父容器防止外层 ScrollView 拦截书写事件
        if (toolMode == ToolMode.PEN || toolMode == ToolMode.ERASER) {
            val idx = ev.actionIndex.coerceIn(0, max(0, ev.pointerCount - 1))
            val tt = try { ev.getToolType(idx) } catch (_: Exception) { MotionEvent.TOOL_TYPE_UNKNOWN }
            if (com.guzifeng.oppowrite.stylus.TouchRoutingPolicy.shouldLockParentForInk(tt, fingerDrawingEnabled)) {
                if (ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        // HIGHLIGHT / TRANSLATE 模式下优先在 dispatch 前拦截手掌误触
        if (toolMode == ToolMode.HIGHLIGHT || toolMode == ToolMode.TRANSLATE) {
            if (isObviousPalm(ev)) {
                if (tracking) clearPreview()
                if (ev.actionMasked == MotionEvent.ACTION_DOWN && System.currentTimeMillis() > suppressPalmNoticeUntil) {
                    suppressPalmNoticeUntil = System.currentTimeMillis() + 2000L
                    callbacks?.onPalmRejected()
                }
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun isObviousPalm(ev: MotionEvent): Boolean {
        val idx = ev.actionIndex.coerceIn(0, max(0, ev.pointerCount - 1))
        val toolType = try { ev.getToolType(idx) } catch (_: Exception) { MotionEvent.TOOL_TYPE_UNKNOWN }
        if (toolType == 5) return true
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) return false
        // 触点物理宽 >= 10mm 视为手掌
        val densityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(120)
        val widthMm = ev.getTouchMajor(idx) * 25.4f / densityDpi
        if (widthMm >= 10f) return true
        // 笔尖正处于活动冷却期时，手指（非 stylus）落触不触发划词（防悬停跟手误触）
        if (toolMode == ToolMode.HIGHLIGHT && toolType != MotionEvent.TOOL_TYPE_STYLUS && toolType != MotionEvent.TOOL_TYPE_ERASER && toolType != MotionEvent.TOOL_TYPE_MOUSE) {
            val now = SystemClock.uptimeMillis()
            if (now < inkPadView.palmGuard.stylusActiveUntilMs) return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (toolMode != ToolMode.HIGHLIGHT && toolMode != ToolMode.TRANSLATE) {
            return super.onTouchEvent(event)
        }
        val density = resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture++
                touchedText = false
                downX = event.x
                downY = event.y
                lastY = event.y
                tracking = true
                palmBlocked = false
                trackPointsPx.clear()
                trackPointsPx.add(PointF(event.x, event.y))
                pendingClickIndex = hitTestHighlightOrBadge(event.x, event.y)
                val tt = event.getToolType(0)
                val stylusLike = com.guzifeng.oppowrite.stylus.TouchRoutingPolicy.canTriggerHighlightOrTranslate(tt)
                fingerTouchOnly = !stylusLike
                if (fingerTouchOnly) {
                    // 纯手指：滑动用于浏览论文（不触发荧光划词），轻点已有高亮仍可打开笔记编辑区
                    scrollHandoff = true
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                scrollHandoff = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 多指手势交回父容器做滚动/缩放，取消当前划词预览
                scrollHandoff = true
                parent?.requestDisallowInterceptTouchEvent(false)
                clearDrag()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return true
                val x = event.x
                val y = event.y
                val dx = x - downX
                val dy = y - downY
                if (scrollHandoff) {
                    val deltaY = y - lastY
                    lastY = y
                    findOuterScrollView()?.scrollBy(0, (-deltaY).toInt())
                    return true
                }
                // 垂直浏览手势明显强于横向划词时，把事件转交给外层 ScrollView 滚动论文
                if (!touchedText && trackPointsPx.size < 5) {
                    val px = downX / currentScalePxPerPt
                    val py = downY / currentScalePxPerPt
                    touchedText = pageText?.chars?.any {
                        px in (it.left - 6)..(it.right + 6) && py in (it.top - 5)..(it.bottom + 5)
                    } == true
                }
                if (!touchedText && trackPointsPx.size < 5 && abs(dy) > 24f * density && abs(dy) > abs(dx) * 2.2f) {
                    scrollHandoff = true
                    clearDrag()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val firstDelta = y - lastY
                    lastY = y
                    findOuterScrollView()?.scrollBy(0, (-firstDelta).toInt())
                    return true
                }
                // 手写笔/鼠标划词：把系统合并的历史轨迹点也补齐，快速划动不断线、不抄近道漏字
                val histCount = event.historySize
                for (h in 0 until histCount) {
                    val hx = event.getHistoricalX(h)
                    val hy = event.getHistoricalY(h)
                    val prevPt = trackPointsPx.lastOrNull()
                    if (prevPt == null || hypot(hx - prevPt.x, hy - prevPt.y) > 1.8f * density) {
                        trackPointsPx.add(PointF(hx, hy))
                    }
                }
                lastY = y
                val lastPt = trackPointsPx.lastOrNull()
                if (lastPt == null || hypot(x - lastPt.x, y - lastPt.y) > 2.2f * density) {
                    trackPointsPx.add(PointF(x, y))
                }
                if (pendingClickIndex != null && hypot(dx, dy) > 10f * density) {
                    pendingClickIndex = null // 移动明显，转为重新划词
                }
                // 实时计算淡灰色预览（划过即淡灰提示正在标记）
                if (!previewScheduled) {
                    previewScheduled = true
                    postOnAnimation(refreshPreview)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasTracking = tracking
                val wasScroll = scrollHandoff
                if (event.actionMasked == MotionEvent.ACTION_UP && wasTracking && !wasScroll) {
                    trackPointsPx.add(PointF(event.x, event.y))
                }
                val finalPoints = trackPointsPx.map { PointF(it.x, it.y) }
                val clickCandidate = pendingClickIndex
                tracking = false
                pendingClickIndex = null
                clearDrag()
                val totalDist = hypot(event.x - downX, event.y - downY)
                // 轻点已有高亮（手写笔或手指）都直接打开笔记编辑区
                if (clickCandidate != null && totalDist < 12f * density && event.actionMasked != MotionEvent.ACTION_CANCEL) {
                    val r = getHighlightRectInView(clickCandidate.indexId)
                        ?: RectF(downX, downY, downX + 40f, downY + 24f)
                    callbacks?.onHighlightClicked(clickCandidate, r)
                    return true
                }
                if (!wasTracking || wasScroll || event.actionMasked == MotionEvent.ACTION_CANCEL || palmBlocked) {
                    return true
                }

                // 若只是轻点某个荧光块（没划动），也视为查看该高亮
                if (totalDist < 9f * density) {
                    val tapped = hitTestHighlightOrBadge(event.x, event.y)
                    if (tapped != null) {
                        val r = getHighlightRectInView(tapped.indexId) ?: RectF(downX, downY, downX + 40f, downY + 24f)
                        callbacks?.onHighlightClicked(tapped, r)
                    }
                    return true
                }

                handleCompletedSelection(fragments(finalPoints))
                return true
            }
        }
        return true
    }

    private fun findOuterScrollView(): android.widget.ScrollView? {
        var p = parent
        while (p != null) {
            if (p is android.widget.ScrollView) return p
            p = p.parent
        }
        return null
    }

    // Map via actual screen origins. The page gap and the margins of narrower pages
    // are not text, even when the two PDF pages have different widths.
    private fun fragments(points: List<PointF>): Map<PdfPageView, List<PointF>> {
        val result = linkedMapOf<PdfPageView, List<PointF>>()
        fun local(page: PdfPageView, dx: Int, dy: Int): List<PointF> {
            val scale = page.currentScalePxPerPt
            return points.mapNotNull { pt ->
                val x = pt.x + dx
                val y = pt.y + dy
                if (x >= 0 && x < page.width && y >= 0 && y < page.height) PointF(x / scale, y / scale) else null
            }
        }
        result[this] = local(this, 0, 0)
        val outside = points.lastOrNull { it.y < 0 || it.y >= height } ?: return result
        val other = neighborPage(pageIndex + if (outside.y < 0) -1 else 1) ?: return result
        if (!other.isLaidOut || docHash != other.docHash) return result
        val src = IntArray(2).also(::getLocationOnScreen)
        val dst = IntArray(2).also(other::getLocationOnScreen)
        val target = local(other, src[0] - dst[0], src[1] - dst[1])
        if (target.size >= 2) result[other] = target
        return result
    }

    private fun recognize(points: List<PointF>): MatchBlock? {
        val model = pageText ?: return null
        if (points.size < 2) return null
        return try {
            val layout = selectionLayout ?: StrokeTextRecognizer.prepare(model).also { selectionLayout = it }
            StrokeTextRecognizer.recognizeBlock(model, points, strokeWidthPt = 14f, layout = layout)
        } catch (_: Exception) { null }
    }

    private fun handleCompletedSelection(parts: Map<PdfPageView, List<PointF>>) {
        val missing = parts.keys.firstOrNull { !it.hasPageText() && parts.getValue(it).size >= 2 }
        if (missing != null) {
            val token = gesture
            onMissingPageText?.invoke(missing) {
                if (gesture == token && isAttachedToWindow) handleCompletedSelection(parts)
            }
            return
        }
        val selected = parts.mapNotNull { (page, points) ->
            page.recognize(points)?.let { page to it }
        }.sortedBy { it.first.pageIndex }
        if (selected.isEmpty()) {
            Toast.makeText(context, "未识别到文字，请划过有文字层的正文", Toast.LENGTH_SHORT).show()
            return
        }
        val (anchor, block) = selected.first()
        val rect = anchor.unionRectPx(block.rectsPt)
        if (toolMode == ToolMode.TRANSLATE) {
            val text = ReadingFlowCore.joinWrappedLines(selected.map { it.second.quotedText })
            callbacks?.onTranslateRequested(anchor, text, rect)
            return
        }
        val drafts = selected.map { (page, match) ->
            InkIndex(
                docHash = page.docHash, seqNo = 0, pageIndex = page.pageIndex,
                color = if (match.wholeLines) com.guzifeng.oppowrite.data.HighlightColors.gray else Color.TRANSPARENT,
                quads = match.rectsPt,
                charStart = match.fromIndex, charEnd = match.toIndexExclusive,
                textHash = Integer.toHexString(match.quotedText.hashCode()),
                quotedText = match.quotedText, prefix = match.prefix, suffix = match.suffix
            )
        }
        val loc = IntArray(2).also(anchor::getLocationOnScreen)
        rect.offset(loc[0].toFloat(), loc[1].toFloat())
        callbacks?.onHighlightDraftCreated(drafts, Rect().also(rect::roundOut))
    }

    /** The selection stays grey until a colour is picked or the palette is dismissed. */
    fun previewSelection(quads: List<RectF>) {
        val s = currentScalePxPerPt
        overlayView.setPreviewRects(quads.map { RectF(it.left * s, it.top * s, it.right * s, it.bottom * s) })
    }

    private fun hitTestHighlightOrBadge(xPx: Float, yPx: Float): InkIndex? {
        // 优先命中“小笔图标”（即便图标在高亮外侧也能精准点到）
        for ((id, cx, cy) in badgeHitCenters) {
            if (hypot(xPx - cx, yPx - cy) <= badgeRadiusPx * 1.7f) {
                highlights.firstOrNull { it.indexId == id }?.let { return it }
            }
        }
        val scale = currentScalePxPerPt
        // 优先点中最上层（最后创建/最后显示）的高亮
        for (item in highlights.asReversed()) {
            for (q in item.quads) {
                val r = RectF(q.left * scale, q.top * scale, q.right * scale, q.bottom * scale)
                // 热区向外扩一点便于手指点击
                r.inset(-3f, -2f)
                if (r.contains(xPx, yPx)) return item
            }
        }
        return null
    }

    private fun unionRectPx(rectsPt: List<RectF>): RectF {
        val s = currentScalePxPerPt
        return RectF(
            rectsPt.minOf { it.left } * s,
            rectsPt.minOf { it.top } * s,
            rectsPt.maxOf { it.right } * s,
            rectsPt.maxOf { it.bottom } * s
        )
    }

    override fun onDetachedFromWindow() {
        clearPreview()
        flashAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    // ==================== 荧光与小笔图标绘制层 ====================

    private inner class HighlightOverlayView(context: Context) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(68, 166, 173, 183)
        }
        private val previewStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(58, 142, 149, 158)
            strokeWidth = 1f
        }
        // 极淡半透明的小笔角标画笔（无白底圆饼、无阴影、无外环，alpha 仅 76，像 Zotero 角标一样不抢正文）
        private val subtlePenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(76, 71, 85, 105)
        }

        private var previewList: List<RectF> = emptyList()
        private val bridges = mutableMapOf<String, Path>()
        private var previewBridge = Path()
        private var charBoxes: List<FloatArray>? = null
        private var columnSplit: Float? = null

        fun invalidateBridges() {
            bridges.clear()
            charBoxes = null
        }

        private fun bridgePath(quads: List<RectF>, unit: Float): Path {
            val path = Path()
            if (quads.size < 2) return path
            val rows = quads.map { floatArrayOf(it.left / unit, it.top / unit, it.right / unit, it.bottom / unit) }
            val boxes = charBoxes ?: pageText?.chars.orEmpty().map {
                floatArrayOf(it.left, it.top, it.right, it.bottom, it.index.toFloat())
            }.also {
                charBoxes = it
                columnSplit = ReadingFlowCore.detectSeamXFromFloatBoxes(it)
            }
            for (poly in ReadingFlowCore.flowBridgePolysForRowBoxes(rows, boxes, selectionLayout?.splitX ?: columnSplit)) {
                path.moveTo(poly[0], poly[1])
                for (i in 2..6 step 2) path.lineTo(poly[i], poly[i + 1])
                path.close()
            }
            return path
        }

        private fun drawBridge(canvas: Canvas, path: Path, paint: Paint) {
            if (path.isEmpty) return
            canvas.save()
            canvas.scale(currentScalePxPerPt, currentScalePxPerPt)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        fun setPreviewRects(rects: List<RectF>) {
            previewList = rects
            previewBridge = bridgePath(rects, currentScalePxPerPt)
            invalidate()
        }

        /** 以矩形垂直中线为中心按 highlightWidthScale 上下对称扩展荧光厚度。 */
        private fun withThickness(r: RectF): RectF {
            val scale = highlightWidthScale
            if (kotlin.math.abs(scale - 1f) < 0.01f) return r
            val extra = (r.height() * (scale - 1f)) * 0.5f
            return RectF(r.left, r.top - extra, r.right, r.bottom + extra)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val density = resources.displayMetrics.density
            val s = currentScalePxPerPt
            badgeHitCenters.clear()

            // 1. 已保存荧光高亮（纯荧光色块；无笔记时绝无任何方框数字或图标！）
            for (item in highlights) {
                fillPaint.color = item.color
                fillPaint.alpha = if (item.indexId == flashingIndexId) 150 else 96
                if (item.quads.size > 1) {
                    drawBridge(canvas, bridges.getOrPut(item.indexId) { bridgePath(item.quads, 1f) }, fillPaint)
                }
                for (q in item.quads) {
                    val r = withThickness(RectF(q.left * s, q.top * s, q.right * s, q.bottom * s))
                    if (r.width() > 0.5f && r.height() > 0.5f) {
                        canvas.drawRoundRect(r, 2.5f * density, 2.5f * density, fillPaint)
                    }
                }
            }

            // 2. 划过过程中的淡灰色预览块（提示正在标记，等待选色或翻译）
            drawBridge(canvas, previewBridge, previewPaint)
            for (raw in previewList) {
                val r = withThickness(raw)
                if (r.width() > 0.5f) {
                    canvas.drawRoundRect(r, 2f * density, 2f * density, previewPaint)
                    canvas.drawRoundRect(r, 2f * density, 2f * density, previewStrokePaint)
                }
            }

            // 3. 小笔图标（铁律：只有写过笔记 hasAnyNote() == true 的高亮才显示小笔图标！极小极淡贴在高亮右上角外侧）
            for (item in highlights) {
                if (!item.hasAnyNote() || item.quads.isEmpty()) continue
                val first = item.quads.first()
                val maxX = width - 4f * density
                val minX = 4f * density
                var cx = first.right * s + 4.5f * density
                if (cx > maxX) cx = maxOf(minX, first.right * s - 1f * density)
                cx = cx.coerceIn(minX, maxX.coerceAtLeast(minX))
                // 放在第一行顶边略上方的行间空隙，避免压住后面的正文汉字
                val cy = (first.top * s - 0.5f * density).coerceIn(4f * density, (height - 4f * density).coerceAtLeast(4f * density))
                drawPenBadge(canvas, cx, cy)
                badgeHitCenters.add(Triple(item.indexId, cx, cy))
            }

            // 4. 回溯闪烁高亮外框（索引列表点击回溯时闪动提示位置）
            val flashId = flashingIndexId
            if (flashId != null && flashPhase < 1f) {
                val target = highlights.firstOrNull { it.indexId == flashId }
                if (target != null) {
                    val wave = 0.5f + 0.5f * kotlin.math.sin(flashPhase * Math.PI.toFloat() * 8f)
                    val alpha = ((1f - flashPhase * 0.6f) * (130 + 125 * wave)).toInt().coerceIn(40, 255)
                    strokePaint.color = Color.rgb(79, 70, 229)
                    strokePaint.alpha = alpha
                    strokePaint.strokeWidth = (2.5f + 2.5f * wave) * density
                    for (q in target.quads) {
                        val r = withThickness(RectF(q.left * s, q.top * s, q.right * s, q.bottom * s))
                        r.inset(-2.5f * density, -2.5f * density)
                        canvas.drawRoundRect(r, 4f * density, 4f * density, strokePaint)
                    }
                }
            } else if (flashId != null && flashPhase >= 1f) {
                flashingIndexId = null
            }
        }

        private fun drawPenBadge(canvas: Canvas, cx: Float, cy: Float) {
            val density = resources.displayMetrics.density
            // 极简单色小铅笔剪影：整体长约 6.5dp、宽 1.7dp，约为旧图标体积的 1/5，alpha 仅 76
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(42f)
            val bodyW = 1.8f * density
            val left = -bodyW / 2f
            val top = -3.2f * density
            canvas.drawRoundRect(RectF(left, top, left + bodyW, top + 5.2f * density), 0.6f * density, 0.6f * density, subtlePenPaint)
            val tip = Path().apply {
                moveTo(left, top + 5.2f * density)
                lineTo(left + bodyW, top + 5.2f * density)
                lineTo(0f, top + 7.2f * density)
                close()
            }
            canvas.drawPath(tip, subtlePenPaint)
            canvas.restore()
        }
    }
}
