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
    interface CrossPageCoordinator {
        /**
         * 划词轨迹超出当前页上下边界时回调。
         * isFinished=false 时协调器在相邻页刷新实时预览；
         * isFinished=true 时若协调器已接管并完成跨页荧光或跨页翻译提交，返回 true（本页不再做单页提交）。
         */
        fun onCrossPageDragOutside(source: PdfPageView, localPointsPx: List<PointF>, isFinished: Boolean): Boolean
        fun onCrossPageDragCleared(source: PdfPageView) {}
    }

    var crossPageCoordinator: CrossPageCoordinator? = null

    private val previewBridgeRectsPx = ArrayList<RectF>()
    private val previewBridgePolysPx = ArrayList<FloatArray>()
    private var strokeTouchedText: Boolean = false

    /** 供跨页协调器调用：把轨迹点（本页 pt 坐标）识别为候选文本块，不入库。 */
    fun recognizeFragment(pointsPt: List<PointF>): MatchBlock? {
        val model = pageText ?: return null
        if (pointsPt.size < 2) return null
        return try {
            StrokeTextRecognizer.recognizeBlock(model, pointsPt, strokeWidthPt = 14f)
        } catch (_: Exception) { null }
    }

    /** 供跨页协调器调用：在相邻页实时显示淡灰色预览块（与松手后样式一致）。 */
    fun showExternalPreviewPoints(pointsPt: List<PointF>) {
        val model = pageText ?: return
        val s = currentScalePxPerPt
        val block = try {
            StrokeTextRecognizer.recognizeBlock(model, pointsPt, strokeWidthPt = 14f)
        } catch (_: Exception) { null }
        previewRectsPx.clear()
        previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
        if (block != null) {
            val rectPx = block.rectsPt.map { RectF(it.left * s, it.top * s, it.right * s, it.bottom * s) }
            previewRectsPx.addAll(rectPx)
            val bridgesPt = ReadingFlowCore.bridgeRectsForQuads(block.rectsPt, model.chars)
            previewBridgePolysPx.addAll(flowBridgePolysForPts(block.rectsPt, s))
        }
        overlayView.setPreviewBridgePolys(previewBridgePolysPx)
        overlayView.setPreviewRects(previewRectsPx, emptyList())
    }

    fun clearExternalPreview() {
        previewRectsPx.clear()
        previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
        overlayView.setPreviewBridgePolys(emptyList())
        overlayView.setPreviewRects(emptyList(), emptyList())
    }

    /** 当前页面渲染缩放比例（像素/pt），供宿主跨页坐标映射使用。 */
    fun currentScale(): Float = currentScalePxPerPt

    fun commitExternalTranslate(text: String, anchorRectInView: RectF) {
        callbacks?.onTranslateRequested(this@PdfPageView, text, anchorRectInView)
    }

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
        previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
        overlayView.setPreviewBridgePolys(emptyList())
        overlayView.setPreviewRects(emptyList(), emptyList())
        crossPageCoordinator?.onCrossPageDragCleared(this)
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
                strokeTouchedText = isPointNearText(event.x, event.y)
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
                if (strokeTouchedText || isPointNearText(x, y)) strokeTouchedText = true
                if (!strokeTouchedText && trackPointsPx.size < 5 && abs(dy) > 24f * density && abs(dy) > abs(dx) * 2.2f) {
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
                if (!fingerTouchOnly && crossPageCoordinator != null && (y < -10f * density || y > height + 10f * density)) {
                    crossPageCoordinator?.onCrossPageDragOutside(this, trackPointsPx.map { PointF(it.x, it.y) }, isFinished = false)
                }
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
                previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
            previewBridgePolysPx.clear()
                overlayView.setPreviewBridgePolys(emptyList())
        overlayView.setPreviewRects(emptyList(), emptyList())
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

                if (crossPageCoordinator != null && finalPoints.any { it.y < -6f * density || it.y > height + 6f * density }) {
                    val handled = crossPageCoordinator?.onCrossPageDragOutside(this, finalPoints, isFinished = true) ?: false
                    if (handled) return true
                    crossPageCoordinator?.onCrossPageDragCleared(this)
                } else {
                    crossPageCoordinator?.onCrossPageDragCleared(this)
                }
                val ptPoints = finalPoints.map { PointF(it.x / currentScalePxPerPt, it.y / currentScalePxPerPt) }
                handleCompletedSelection(ptPoints)
                return true
            }
        }
        return true
    }

    private fun flowBridgePolysForPts(quads: List<RectF>, s: Float): List<FloatArray> {
        if (quads.size < 2) return emptyList()
        val model = pageText
        val polys = ReadingFlowCore.flowBridgePolysForRowBoxes(
            quads.map { floatArrayOf(it.left, it.top, it.right, it.bottom) },
            model?.chars?.map { floatArrayOf(it.left, it.top, it.right, it.bottom, it.index.toFloat()) } ?: emptyList()
        )
        val scaled = ArrayList<FloatArray>(polys.size)
        for (poly in polys) scaled.add(floatArrayOf(poly[0] * s, poly[1] * s, poly[2] * s, poly[3] * s, poly[4] * s, poly[5] * s, poly[6] * s, poly[7] * s))
        return scaled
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
        if (model == null || trackPointsPx.size < 2) {
            previewRectsPx.clear()
            previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
            previewBridgePolysPx.clear()
            overlayView.setPreviewBridgePolys(emptyList())
        overlayView.setPreviewRects(emptyList(), emptyList())
            return
        }
        // 与松手后使用完全相同的识别核心：预览灰线与最终荧光形状 100% 一致，跨行不断线
        val ptsPt = trackPointsPx.map { PointF(it.x / currentScalePxPerPt, it.y / currentScalePxPerPt) }
        val block = try {
            StrokeTextRecognizer.recognizeBlock(model, ptsPt, strokeWidthPt = 14f)
        } catch (_: Exception) { null }
        previewRectsPx.clear()
        previewBridgeRectsPx.clear()
        previewBridgePolysPx.clear()
        if (block != null) {
            val s = currentScalePxPerPt
            previewRectsPx.addAll(block.rectsPt.map { RectF(it.left * s, it.top * s, it.right * s, it.bottom * s) })
            val bridgesPt = ReadingFlowCore.bridgeRectsForQuads(block.rectsPt, model.chars)
            previewBridgePolysPx.addAll(flowBridgePolysForPts(block.rectsPt, s))
        }
        overlayView.setPreviewBridgePolys(previewBridgePolysPx)
        overlayView.setPreviewRects(previewRectsPx, emptyList())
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

    private fun isPointNearText(xPx: Float, yPx: Float): Boolean {
        val model = pageText ?: return false
        val xPt = xPx / currentScalePxPerPt
        val yPt = yPx / currentScalePxPerPt
        for (c in model.chars) {
            if (c.right < c.left || c.bottom < c.top) continue
            if (xPt >= c.left - 6f && xPt <= c.right + 6f && yPt >= c.top - 5f && yPt <= c.bottom + 5f) return true
        }
        return false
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
        // 极淡半透明的小笔角标画笔（无白底圆饼、无阴影、无外环，alpha 仅 76，像 Zotero 角标一样不抢正文）
        private val subtlePenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(76, 71, 85, 105)
        }

        private var previewList: List<RectF> = emptyList()
        private var previewBridgeList: List<RectF> = emptyList()
        private var previewBridgePolyList: List<FloatArray> = emptyList()
        private val bridgePath = android.graphics.Path()

        fun setPreviewBridgePolys(polys: List<FloatArray>) {
            previewBridgePolyList = polys.toList()
            invalidate()
        }

        private fun drawBridgePoly(canvas: Canvas, poly: FloatArray, paint: android.graphics.Paint) {
            if (poly.size < 8) return
            bridgePath.reset()
            bridgePath.moveTo(poly[0], poly[1])
            bridgePath.lineTo(poly[2], poly[3])
            bridgePath.lineTo(poly[4], poly[5])
            bridgePath.lineTo(poly[6], poly[7])
            bridgePath.close()
            canvas.drawPath(bridgePath, paint)
        }

        fun setPreviewRects(rects: List<RectF>, bridgeRects: List<RectF> = emptyList()) {
            previewList = rects
            previewBridgeList = bridgeRects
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
                for (q in item.quads) {
                    val r = withThickness(RectF(q.left * s, q.top * s, q.right * s, q.bottom * s))
                    if (r.width() > 0.5f && r.height() > 0.5f) {
                        canvas.drawRoundRect(r, 2.5f * density, 2.5f * density, fillPaint)
                    }
                }
                // 阅读流相邻行之间无缝桥接：荧光带顺着阅读习惯延续到下一行，而不是断成一截截
                if (item.quads.size >= 2) {
                    val polys = flowBridgePolysForPts(item.quads, s)
                    for (poly in polys) drawBridgePoly(canvas, poly, fillPaint)
                }
            }

            // 2. 划过过程中的淡灰色预览块（提示正在标记，松手后才变默认黄）
            // 先画行间桥接再画行主体，使灰色预览连成一条完整带（无切断接缝的内框线）
            for (poly in previewBridgePolyList) {
                drawBridgePoly(canvas, poly, previewPaint)
            }
            for (br in previewBridgeList) {
                val r = withThickness(br)
                if (r.width() > 0.5f) canvas.drawRect(r, previewPaint)
            }
            for (raw in previewList) {
                val r = withThickness(raw)
                if (r.width() > 0.5f) {
                    canvas.drawRoundRect(r, 1.5f * density, 1.5f * density, previewPaint)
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
