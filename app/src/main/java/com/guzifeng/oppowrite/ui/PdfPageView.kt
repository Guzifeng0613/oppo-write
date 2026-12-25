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
        /** 荧光划词松手并识别到文字块：尚未入库，由宿主分配 seqNo、入库并弹出选色条。 */
        fun onHighlightDraftCreated(draft: InkIndex, anchorScreenRect: Rect)
        /** 点击了已有荧光高亮或其右侧的小笔图标：打开批注小浮窗并同步侧栏。 */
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
    private var renderedBitmap: Bitmap? = null

    // 划词/划翻译临时状态
    private var tracking: Boolean = false
    private var scrollHandoff: Boolean = false
    private val trackPointsPx = ArrayList<PointF>()
    private val previewRectsPx = ArrayList<RectF>()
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

    // 小笔图标命中热区
    private val badgeHitCenters = ArrayList<Triple<String, Float, Float>>()
    private val badgeRadiusPx: Float get() = 10.5f * resources.displayMetrics.density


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
        clearPreview()
    }

    init {
        isClickable = true
        setBackgroundColor(Color.WHITE)
        elevation = 0f
        addView(pageImageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlayView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inkPadView.inkListener = object : InkPadView.InkListener {
            override fun onStrokeCommitted(stroke: InkStroke) {
                callbacks?.onFreeInkChanged(pageIndex, inkPadView.strokes.map { it.copyDeep() })
            }

            override fun onStrokesErased(erasedIds: List<Int>, remaining: List<InkStroke>) {
                callbacks?.onFreeInkChanged(pageIndex, remaining.map { it.copyDeep() })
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

    fun setRenderedBitmap(bitmap: Bitmap) {
        renderedBitmap = bitmap
        pageImageView.setImageBitmap(bitmap)
    }

    fun setPageText(model: PageTextModel) {
        pageText = model
        // 若文本层后加载完成，重绘可能存在的微调用层
        invalidateOverlay()
    }

    /** 当文本层尚未就绪而用户已完成划词时回调宿主异步提取，完成后由宿主调用 [retrySelectionNow] 自动重试。 */
    var onMissingPageText: ((pageView: PdfPageView, pointsPt: List<PointF>) -> Unit)? = null

    fun retrySelectionNow(pointsPt: List<PointF>) {
        handleCompletedSelection(pointsPt)
    }

    fun hasPageText(): Boolean = pageText != null

    fun setHighlights(list: List<InkIndex>) {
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

    /** 计算指定高亮在本页 View 坐标系（px）中的外包矩形，用于定位 NotePopup。 */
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
        trackPointsPx.clear()
        previewRectsPx.clear()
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
                    // 纯手指：滑动用于浏览论文（不触发荧光划词），轻点已有高亮仍可打开笔记浮窗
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
                previewRectsPx.clear()
                overlayView.setPreviewRects(emptyList())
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
                if (trackPointsPx.size < 5 && abs(dy) > 24f * density && abs(dy) > abs(dx) * 2.2f) {
                    scrollHandoff = true
                    previewRectsPx.clear()
                    overlayView.setPreviewRects(emptyList())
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
                updateLivePreview()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasTracking = tracking
                val wasScroll = scrollHandoff
                val finalPoints = trackPointsPx.map { PointF(it.x, it.y) }
                val clickCandidate = pendingClickIndex
                tracking = false
                pendingClickIndex = null
                previewRectsPx.clear()
                overlayView.setPreviewRects(emptyList())
                val totalDist = hypot(event.x - downX, event.y - downY)
                // 轻点已有高亮（手写笔或手指）都直接打开笔记浮窗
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

                val ptPoints = finalPoints.map { PointF(it.x / currentScalePxPerPt, it.y / currentScalePxPerPt) }
                handleCompletedSelection(ptPoints)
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

    /** 划过过程中：实时计算被笔迹覆盖的字符区间并绘制淡灰色预览块。 */
    private fun updateLivePreview() {
        val model = pageText
        if (model == null || trackPointsPx.size == 0) {
            previewRectsPx.clear()
            overlayView.setPreviewRects(emptyList())
            return
        }
        val brushRadiusPt = (10f * resources.displayMetrics.density) / currentScalePxPerPt
        val hit = BooleanArray(model.chars.size)
        val ptsPt = trackPointsPx.map { PointF(it.x / currentScalePxPerPt, it.y / currentScalePxPerPt) }

        // 以轨迹线段为中心的胶囊距离判定字符是否被划过
        for (segIdx in 0 until max(1, ptsPt.size - 1)) {
            val ax = ptsPt[min(segIdx, ptsPt.size - 1)].x
            val ay = ptsPt[min(segIdx, ptsPt.size - 1)].y
            val bx = ptsPt[min(segIdx + 1, ptsPt.size - 1)].x
            val by = ptsPt[min(segIdx + 1, ptsPt.size - 1)].y
            for (c in model.chars) {
                val i = c.index
                if (i < 0 || i >= hit.size || hit[i]) continue
                val cx = (c.left + c.right) * 0.5f
                val cy = (c.top + c.bottom) * 0.5f
                if (pointToSegmentDistance(cx, cy, ax, ay, bx, by) <= brushRadiusPt + (c.bottom - c.top) * 0.35f) {
                    hit[i] = true
                }
            }
        }

        // 收集命中的字符下标并合并相距 <= 3 个字符的小间隙
        val indices = (0 until model.chars.size).filter { hit[it] }
        if (indices.isEmpty()) {
            overlayView.setPreviewRects(emptyList())
            return
        }
        val mergedRanges = ArrayList<IntRange>()
        var start = indices.first()
        var prev = start
        for (k in 1 until indices.size) {
            val cur = indices[k]
            if (cur - prev <= 4) {
                prev = cur
            } else {
                mergedRanges.add(start..prev)
                start = cur
                prev = cur
            }
        }
        mergedRanges.add(start..prev)

        val out = ArrayList<RectF>()
        for (r in mergedRanges) {
            val quads = model.quadsForRange(r.first, r.last + 1)
            quads.forEach { q ->
                out.add(RectF(q.left * currentScalePxPerPt, q.top * currentScalePxPerPt, q.right * currentScalePxPerPt, q.bottom * currentScalePxPerPt))
            }
        }
        previewRectsPx.clear()
        previewRectsPx.addAll(out)
        overlayView.setPreviewRects(out)
    }

    private fun handleCompletedSelection(pointsPt: List<PointF>) {
        if (pointsPt.size < 2) return
        if (pageText == null) {
            val cb = onMissingPageText
            if (cb != null) cb(this, pointsPt)
            return
        }
        val block = try {
            StrokeTextRecognizer.recognizeBlock(pageText ?: return, pointsPt, strokeWidthPt = 14f)
        } catch (_: Exception) {
            null
        }
        if (block == null || block.quotedText.isBlank() || block.rectsPt.isEmpty()) {
            if (hypot(pointsPt.last().x - pointsPt.first().x, pointsPt.last().y - pointsPt.first().y) > 28f) {
                Toast.makeText(context, if (toolMode == ToolMode.TRANSLATE) "未划到可翻译的文字，请划过正文文字" else "未识别到划过的文字块，请划过正文文字", Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (toolMode == ToolMode.TRANSLATE) {
            val anchorInView = unionRectPx(block.rectsPt)
            callbacks?.onTranslateRequested(this@PdfPageView, block.quotedText, anchorInView)
            return
        }

        // 构造默认黄色荧光草稿：不填任何笔记字段（hasAnyNote() 初始必为 false，因此只显示荧光不显示小笔图标）
        val model = pageText ?: return
        val prefix = model.text.take(block.fromIndex.coerceIn(0, model.text.length)).takeLast(24)
        val suffix = model.text.drop(block.toIndexExclusive.coerceIn(0, model.text.length)).take(24)
        val draft = InkIndex(
            docHash = docHash,
            seqNo = 0, // 由宿主分配正式序号
            pageIndex = pageIndex,
            color = 0xFFFFD54F.toInt(),
            quads = block.rectsPt,
            charStart = block.fromIndex,
            charEnd = block.toIndexExclusive,
            textHash = Integer.toHexString(block.quotedText.hashCode()),
            quotedText = block.quotedText,
            prefix = prefix,
            suffix = suffix
        )
        // 立即在本地显示默认黄色荧光（宿主入库后会再同步列表）
        val withNew = highlights + draft
        setHighlights(withNew)

        val anchorPx = unionRectPx(block.rectsPt)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val screenRect = Rect(
            (loc[0] + anchorPx.left).toInt(),
            (loc[1] + anchorPx.top).toInt(),
            (loc[0] + anchorPx.right).toInt(),
            (loc[1] + anchorPx.bottom).toInt()
        )
        callbacks?.onHighlightDraftCreated(draft, screenRect)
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

    private fun pointToSegmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6f) return hypot(px - ax, py - ay)
        val t = ((px - ax) * dx + (py - ay) * dy) / lenSq
        val tc = t.coerceIn(0f, 1f)
        return hypot(px - (ax + tc * dx), py - (ay + tc * dy))
    }

    override fun onDetachedFromWindow() {
        flashAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    // ==================== 荧光与小笔图标绘制层 ====================

    private inner class HighlightOverlayView(context: Context) : View(context) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(176, 190, 197) // 淡淡的灰色预览 #B0BEC5
            alpha = 105
        }
        private val previewStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(120, 144, 156)
            strokeWidth = 1f
            alpha = 110
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            setShadowLayer(3f, 0f, 1.5f, 0x33000000)
        }
        private val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val pencilBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(79, 70, 229) // 靛蓝笔身 #4F46E5
        }
        private val pencilWoodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(245, 201, 155)
        }
        private val pencilTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(31, 41, 55)
        }
        private val pencilEraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(244, 143, 177)
        }

        private var previewList: List<RectF> = emptyList()

        fun setPreviewRects(rects: List<RectF>) {
            previewList = rects
            invalidate()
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
                for (q in item.quads) {
                    val r = RectF(q.left * s, q.top * s, q.right * s, q.bottom * s)
                    if (r.width() > 0.5f && r.height() > 0.5f) {
                        canvas.drawRoundRect(r, 2.5f * density, 2.5f * density, fillPaint)
                    }
                }
            }

            // 2. 划过过程中的淡灰色预览块（提示正在标记，松手后才变默认黄）
            for (r in previewList) {
                if (r.width() > 0.5f) {
                    canvas.drawRoundRect(r, 2f * density, 2f * density, previewPaint)
                    canvas.drawRoundRect(r, 2f * density, 2f * density, previewStrokePaint)
                }
            }

            // 3. 小笔图标（铁律：只有写过笔记 hasAnyNote() == true 的高亮才显示小笔图标！）
            for (item in highlights) {
                if (!item.hasAnyNote() || item.quads.isEmpty()) continue
                val first = item.quads.first()
                // 第一行荧光右端外侧偏移 13dp；若超出页面右边缘则贴齐右边界内侧
                var cx = first.right * s + 13f * density
                val cy = ((first.top + first.bottom) * 0.5f) * s
                val maxX = width - badgeRadiusPx - 2f * density
                val minX = badgeRadiusPx + 2f * density
                if (cx > maxX) cx = maxOf(minX, first.right * s - 4f * density)
                cx = cx.coerceIn(minX, maxX.coerceAtLeast(minX))
                val cyClamped = cy.coerceIn(minYBound(), maxYBound())
                drawPenBadge(canvas, cx, cyClamped, item.color)
                badgeHitCenters.add(Triple(item.indexId, cx, cyClamped))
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
                        val r = RectF(q.left * s, q.top * s, q.right * s, q.bottom * s)
                        r.inset(-2.5f * density, -2.5f * density)
                        canvas.drawRoundRect(r, 4f * density, 4f * density, strokePaint)
                    }
                }
            } else if (flashId != null && flashPhase >= 1f) {
                flashingIndexId = null
            }
        }

        private fun minYBound(): Float = badgeRadiusPx + 2f * resources.displayMetrics.density
        private fun maxYBound(): Float = (height - badgeRadiusPx - 2f * resources.displayMetrics.density).coerceAtLeast(minYBound())

        private fun drawPenBadge(canvas: Canvas, cx: Float, cy: Float, hlColor: Int) {
            val density = resources.displayMetrics.density
            val r = badgeRadiusPx
            // 圆形小徽章底
            canvas.drawCircle(cx, cy, r, badgeBgPaint)
            badgeRingPaint.color = hlColor
            badgeRingPaint.strokeWidth = 2f * density
            canvas.drawCircle(cx, cy, r - badgeRingPaint.strokeWidth * 0.5f, badgeRingPaint)

            // 矢量小铅笔（旋转 -45°，中心在 cx, cy）
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(-45f)

            val bodyW = 4.4f * density
            val bodyH = 10f * density
            val left = -bodyW / 2f
            val top = -6f * density

            // 笔尾橡皮
            canvas.drawRoundRect(RectF(left, top - 2.4f * density, left + bodyW, top), 1f * density, 1f * density, pencilEraserPaint)
            // 笔杆
            canvas.drawRect(left, top, left + bodyW, top + bodyH, pencilBodyPaint)
            // 木质笔头三角
            val woodPath = Path().apply {
                moveTo(left, top + bodyH)
                lineTo(left + bodyW, top + bodyH)
                lineTo(0f, top + bodyH + 4.4f * density)
                close()
            }
            canvas.drawPath(woodPath, pencilWoodPaint)
            // 笔尖黑点
            val tipPath = Path().apply {
                moveTo(left + bodyW * 0.25f, top + bodyH + 2.8f * density)
                lineTo(left + bodyW * 0.75f, top + bodyH + 2.8f * density)
                lineTo(0f, top + bodyH + 4.4f * density)
                close()
            }
            canvas.drawPath(tipPath, pencilTipPaint)

            canvas.restore()
        }
    }
}
