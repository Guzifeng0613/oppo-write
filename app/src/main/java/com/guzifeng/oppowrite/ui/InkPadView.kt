package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.os.Build
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.ink.BallpointStroke
import com.guzifeng.oppowrite.ink.Pt2
import com.guzifeng.oppowrite.ink.PageInkDrawing
import com.guzifeng.oppowrite.ink.ShapeHoldSnap
import com.guzifeng.oppowrite.ink.SnapResult
import com.guzifeng.oppowrite.ink.StrokeGeometry
import com.guzifeng.oppowrite.stylus.PalmRejectionGuard
import com.guzifeng.oppowrite.stylus.PenToolSwitcher
import com.guzifeng.oppowrite.stylus.TouchRoutingPolicy

/**
 * 透明手写层（覆盖在 PDF 页面上方，单页粒度）。
 * 对外笔画坐标一律为页面左上原点 pt（isNormalized=false），绘制时乘 pxPerPt 转屏幕 px。
 */
class InkPadView @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null
) : View(context, attrs) {

    interface InkListener {
        fun onStrokeCommitted(stroke: InkStroke)
        fun onStrokesErased(erasedIds: List<Int>, remaining: List<InkStroke>)
        fun onInkStateChanged(hasInk: Boolean)
        fun onPalmRejected() {}
    }

    var inkListener: InkListener? = null

    private val toolSwitcher = PenToolSwitcher(initialMode = ToolMode.HIGHLIGHT) { newMode ->
        applyModeFromSwitcher(newMode)
    }

    private var modeField: ToolMode = ToolMode.HIGHLIGHT
    var mode: ToolMode
        get() = modeField
        set(value) {
            if (modeField == value) return
            cancelActiveStroke(notifyPalm = false)
            modeField = value
            if (toolSwitcher.currentMode != value) toolSwitcher.setMode(value, notify = false)
            invalidate()
        }

    private fun applyModeFromSwitcher(newMode: ToolMode) {
        if (modeField != newMode) {
            cancelActiveStroke(notifyPalm = false)
            modeField = newMode
        }
        onDoubleTapEraserToggle?.invoke()
        invalidate()
    }

    var penColor: Int = 0xFF222222.toInt()
    var penWidthPt: Float = 2.2f
    var eraserRadiusPt: Float = 14f

    /** 是否允许纯手指直接书写（默认 false：手写笔负责写，手指滑动用于翻页浏览，天然防手掌误触）。 */
    var fingerDrawingEnabled: Boolean = false

    var shapeHoldEnabled: Boolean = true
        set(value) {
            field = value
            shapeHold.setEnabled(value)
        }
    var penColors: IntArray = intArrayOf(0xFF1F2937.toInt(), 0xFFDC2626.toInt(), 0xFF2563EB.toInt())
        set(value) {
            field = value
            toolSwitcher.penColors = value.copyOf()
        }
    var palmGuard: PalmRejectionGuard = PalmRejectionGuard(context)
    var onDoubleTapEraserToggle: (() -> Unit)? = null
    var onTranslateLasso: ((List<PointF>) -> Unit)? = null
    var onExternalPenDrawCallback: ((Canvas, List<InkStroke>) -> Unit)? = null

    /** 当前页手写笔画（单位：页面 pt 坐标）。 */
    val strokes: MutableList<InkStroke> = mutableListOf()

    fun setStrokes(list: List<InkStroke>) {
        cancelActiveStroke(notifyPalm = false)
        strokes.clear()
        strokes.addAll(list)
        drawing.reset()
        invalidate()
    }

    fun clearAllStrokes() {
        cancelActiveStroke(notifyPalm = false)
        val erased = strokes.indices.toList()
        strokes.clear()
        drawing.reset()
        if (erased.isNotEmpty()) inkListener?.onStrokesErased(erased, emptyList())
        inkListener?.onInkStateChanged(false)
        invalidate()
    }

    /** false 时不接收任何手写事件。 */
    var inputEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                cancelActiveStroke(notifyPalm = false)
                rejectingTouchSequence = false
            }
        }

    /** 画布像素 px 与页面 pt 的换算比：pt = px / pxPerPt。 */
    var pxPerPt: Float = 1.5f
        set(value) {
            if (value.isFinite() && value > 0f) {
                field = value
                invalidate()
            }
        }

    private val drawing = PageInkDrawing()
    private val activePaint = BallpointStroke.createPenPaint(0, 1f)
    private val activePath = Path()
    private val activePointsPt = ArrayList<PointF>()
    private var activePointerId: Int = INVALID_POINTER_ID
    private var activeIsEraser: Boolean = false
    private var previewSnap: SnapResult? = null

    private val shapeHold = ShapeHoldSnap(
        holdDelayMs = 500L,
        onPreviewSnap = { result ->
            previewSnap = result
            invalidate()
        },
        onCommitSnap = {}
    )

    private var eraserCenterPt: Pt2? = null
    private var previousEraserPt: Pt2? = null
    private var eraseEntries: MutableList<Pair<Int, InkStroke>> = mutableListOf()
    private val erasedOriginalIndices = LinkedHashSet<Int>()
    private var eraseBackup: List<InkStroke> = emptyList()
    private val eraseGeometry = java.util.IdentityHashMap<InkStroke, List<Pt2>>()
    private var rejectingTouchSequence = false

    init {
        toolSwitcher.penColors = penColors.copyOf()
        // 直接使用硬件加速 Canvas 绘制笔画 Path，不强制分配整页离屏硬件纹理，防止长页面占用超大显存与切换卡顿
        setLayerType(LAYER_TYPE_NONE, null)
    }

    /** 供 PdfPageView 在 HIGHLIGHT / TRANSLATE 模式下查询是否为物理手掌接触。 */
    fun isPalmTouch(event: MotionEvent): Boolean = palmGuard.isPalmContact(event)

    /** 快速切换 penColors 中的下一种圆珠笔颜色并返回新颜色。 */
    fun cyclePenColor(): Int {
        val colors = penColors
        if (colors.isEmpty()) return penColor
        val currentIndex = colors.indexOf(penColor)
        val nextIndex = if (currentIndex >= 0) (currentIndex + 1) % colors.size else 0
        penColor = colors[nextIndex]
        return penColor
    }

    /** 外部系统广播处理入口（若宿主统一监听广播可调用此方法）。 */
    fun performDoubleClickToggle() {
        toolSwitcher.onDoubleClick()
    }

    /** KeyEvent 718 入口：返回 true 表示已消费。 */
    fun handlePenKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KEYCODE_PENCIL_DOUBLE_CLICK_LOCAL) return false
        if (toolSwitcher.onKeyEvent(event)) return true
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KEYCODE_PENCIL_DOUBLE_CLICK_LOCAL) {
            handlePenKeyEvent(event)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        toolSwitcher.attach(context)
    }

    override fun onDetachedFromWindow() {
        toolSwitcher.detach()
        cancelActiveStroke(notifyPalm = false)
        rejectingTouchSequence = false
        super.onDetachedFromWindow()
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val handled = palmGuard.onHoverEvent(event, width.toFloat(), height.toFloat())
        if (mode == ToolMode.HIGHLIGHT || mode == ToolMode.TRANSLATE || !inputEnabled) {
            return false
        }
        return handled || super.onHoverEvent(event)
    }

    private fun isStylusLike(toolType: Int): Boolean =
        toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER ||
            toolType == MotionEvent.TOOL_TYPE_MOUSE

    private fun isFlagCanceled(event: MotionEvent): Boolean =
        Build.VERSION.SDK_INT >= 33 && (event.flags and MotionEvent.FLAG_CANCELED) != 0

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 荧光划词与翻译圈选完全交给下层 PdfPageView；下层会用 isPalmTouch 防手掌。
        if (mode == ToolMode.HIGHLIGHT || mode == ToolMode.TRANSLATE) return false
        if (!inputEnabled) return false

        val action = event.actionMasked
        val screenW = width.toFloat()
        val screenH = height.toFloat()

        if (rejectingTouchSequence) {
            parent?.requestDisallowInterceptTouchEvent(true)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                rejectingTouchSequence = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }

        // 普通 ACTION_CANCEL（非系统 FLAG_CANCELED 的手掌取消）时保底提交已画笔画，绝不凭空抹掉用户笔迹；
        // 只有明确的 FLAG_CANCELED 或正在进行的判定手掌取消才丢弃。
        if (isFlagCanceled(event)) {
            cancelActiveStroke(notifyPalm = false)
            rejectingTouchSequence = false
            parent?.requestDisallowInterceptTouchEvent(false)
            return true
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            if (TouchRoutingPolicy.shouldCommitStrokeOnCancel(hasFlagCanceled = false, hasActiveStroke = activePointerId != INVALID_POINTER_ID)) {
                finishStroke()
            }
            parent?.requestDisallowInterceptTouchEvent(false)
            return true
        }

        // 正在画线时落下真正的手掌（宽触点或 TOOL_TYPE_PALM）：撤回当前未提交笔迹并回调。
        if (palmGuard.shouldCancelActiveInkStroke(event, screenW, screenH)) {
            cancelActiveStroke(notifyPalm = true)
            if (event.pointerCount > 0) rejectingTouchSequence = true
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val toolType = event.getToolType(0)
                val stylus = isStylusLike(toolType)
                val obviousPalm = isPalmTouch(event) || toolType == 7

                // 纯手指且未开启「手指书写」：明确手掌则拦截防误触；正常手指直接放行给外层 ScrollView 滚动翻页。
                if (!TouchRoutingPolicy.shouldConsumeInkDown(toolType, isPalmTouch(event), fingerDrawingEnabled)) {
                    return false
                }
                if (!stylus && !fingerDrawingEnabled && obviousPalm) {
                    rejectingTouchSequence = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    inkListener?.onPalmRejected()
                    return true
                }

                // 进入书写：第一时间锁定父容器，防止外层 ScrollView 在 MOVE 阶段拦截并发出 ACTION_CANCEL 吞掉笔画！
                parent?.requestDisallowInterceptTouchEvent(true)

                if (!stylus &&
                    (palmGuard.shouldRejectTouch(event, 0, screenW, screenH) || obviousPalm)
                ) {
                    rejectingTouchSequence = true
                    if (obviousPalm) inkListener?.onPalmRejected()
                    return true
                }
                startStroke(event, 0)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val changedIndex = event.actionIndex.coerceIn(0, event.pointerCount - 1)
                val changedTool = event.getToolType(changedIndex)
                if (!isStylusLike(changedTool) &&
                    palmGuard.shouldRejectTouch(event, changedIndex, screenW, screenH)
                ) {
                    // 笔尖正在画线时，普通手指落下只忽略该手指，绝不打断当前笔迹；
                    // 若没有活动笔迹则拦截该非笔序列。
                    if (activePointerId == INVALID_POINTER_ID) {
                        rejectingTouchSequence = true
                        inkListener?.let { listener ->
                            if (isPalmTouch(event)) listener.onPalmRejected()
                        }
                    }
                    return true
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == INVALID_POINTER_ID) return true
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                // 只跟随活动笔尖（手写笔）指针移动，其他手指乱动不影响笔迹
                continueStroke(event, idx)
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                if (activePointerId == INVALID_POINTER_ID) {
                    if (action == MotionEvent.ACTION_UP) {
                        rejectingTouchSequence = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    return true
                }
                val upIndex = if (action == MotionEvent.ACTION_POINTER_UP) {
                    event.actionIndex.coerceIn(0, event.pointerCount - 1)
                } else event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                if (upIndex in 0 until event.pointerCount && event.getPointerId(upIndex) == activePointerId) {
                    continueStroke(event, upIndex)
                    finishStroke()
                }
                if (action == MotionEvent.ACTION_UP || event.findPointerIndex(activePointerId) < 0) {
                    rejectingTouchSequence = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return true
            }
        }
        return true
    }

    private fun startStroke(event: MotionEvent, pointerIndex: Int) {
        val scale = pxPerPt.coerceAtLeast(0.01f)
        activePointerId = event.getPointerId(pointerIndex)
        val px = event.getX(pointerIndex)
        val py = event.getY(pointerIndex)
        val pt = Pt2(px / scale, py / scale)

        if (mode == ToolMode.ERASER || event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_ERASER) {
            activeIsEraser = true
            activePointsPt.clear()
            eraserCenterPt = pt
            previousEraserPt = pt
            eraseBackup = strokes.toList()
            eraseEntries = strokes.mapIndexed { index, stroke -> index to stroke }.toMutableList()
            erasedOriginalIndices.clear()
            eraseAlong(pt, pt)
        } else {
            activeIsEraser = false
            eraserCenterPt = null
            previousEraserPt = null
            activePointsPt.clear()
            activePath.rewind()
            activePath.moveTo(pt.x, pt.y)
            activePointsPt.add(PointF(pt.x, pt.y))
            shapeHold.setEnabled(shapeHoldEnabled)
            shapeHold.cancel()
            shapeHold.onStrokeStart(activePointsPt)
        }
        invalidate()
    }

    private fun continueStroke(event: MotionEvent, pointerIndex: Int) {
        val scale = pxPerPt.coerceAtLeast(0.01f)
        // Android may deliver several pen samples in one frame. Preserve the entire path.
        for (i in 0..event.historySize) {
            val current = i == event.historySize
            val x = (if (current) event.getX(pointerIndex) else event.getHistoricalX(pointerIndex, i)) / scale
            val y = (if (current) event.getY(pointerIndex) else event.getHistoricalY(pointerIndex, i)) / scale
            if (activeIsEraser) {
                val point = Pt2(x, y)
                eraserCenterPt = point
                eraseAlong(previousEraserPt ?: point, point)
                previousEraserPt = point
            } else {
                val last = activePointsPt.lastOrNull() ?: continue
                val dx = x - last.x
                val dy = y - last.y
                if (dx * dx + dy * dy < .0144f) continue
                if (activePointsPt.size >= 2) {
                    activePath.quadTo(last.x, last.y, (last.x + x) * .5f, (last.y + y) * .5f)
                }
                activePointsPt.add(PointF(x, y))
            }
        }
        if (!activeIsEraser) shapeHold.appendSamples(activePointsPt)
        invalidate()
    }

    private fun finishStroke() {
        val pointerWasEraser = activeIsEraser
        if (pointerWasEraser) {
            val erased = erasedOriginalIndices.sorted()
            val remaining = strokes.toList()
            clearActiveStateOnly()
            inkListener?.onStrokesErased(erased, remaining)
            if (remaining.isEmpty()) inkListener?.onInkStateChanged(false)
            invalidate()
            return
        }

        val finalPoints = if (activePointsPt.isNotEmpty()) {
            shapeHold.onStrokeEnd(activePointsPt).toMutableList()
        } else mutableListOf()
        clearActiveStateOnly()
        previewSnap = null

        if (finalPoints.isNotEmpty()) {
            val stroke = InkStroke(
                color = penColor,
                widthPt = penWidthPt,
                points = finalPoints,
                isNormalized = false
            )
            strokes.add(stroke)
            inkListener?.onStrokeCommitted(stroke)
            inkListener?.onInkStateChanged(true)
        }
        invalidate()
    }

    private fun cancelActiveStroke(notifyPalm: Boolean) {
        val hadActivity = activePointerId != INVALID_POINTER_ID || activeIsEraser || previewSnap != null
        if (activeIsEraser && erasedOriginalIndices.isNotEmpty()) {
            strokes.clear()
            strokes.addAll(eraseBackup)
        }
        clearActiveStateOnly()
        shapeHold.cancel()
        previewSnap = null
        invalidate()
        if (notifyPalm && (hadActivity || notifyPalm)) inkListener?.onPalmRejected()
    }

    private fun clearActiveStateOnly() {
        activePointerId = INVALID_POINTER_ID
        activeIsEraser = false
        activePointsPt.clear()
        eraserCenterPt = null
        previousEraserPt = null
        eraseEntries = mutableListOf()
        erasedOriginalIndices.clear()
        eraseBackup = emptyList()
        eraseGeometry.clear()
        activePath.rewind()
    }

    private fun eraseAlong(from: Pt2, to: Pt2) {
        if (eraseEntries.isEmpty()) return
        val iterator = eraseEntries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val stroke = entry.second
            val points = eraseGeometry.getOrPut(stroke) { stroke.points.map { Pt2(it.x, it.y) } }
            val halfWidthAllowance = (stroke.widthPt * 0.25f).coerceIn(0f, eraserRadiusPt * 0.2f)
            if (StrokeGeometry.isStrokeErased(points, from, to, eraserRadiusPt, halfWidthAllowance)) {
                val liveIndex = strokes.indexOfFirst { it === stroke }
                if (liveIndex >= 0) {
                    strokes.removeAt(liveIndex)
                    drawing.remove(stroke)
                    erasedOriginalIndices.add(entry.first)
                }
                iterator.remove()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = pxPerPt.coerceAtLeast(0.01f)

        val base = canvas.save()
        canvas.scale(scale, scale)
        drawing.draw(canvas, strokes, .5f / scale)
        canvas.restoreToCount(base)
        onExternalPenDrawCallback?.invoke(canvas, strokes)

        if (!activeIsEraser && activePointsPt.isNotEmpty()) {
            val live = canvas.save()
            canvas.scale(scale, scale)
            activePaint.color = penColor
            activePaint.strokeWidth = penWidthPt.coerceAtLeast(.5f / scale)
            val end = activePointsPt.last()
            if (activePointsPt.size == 1) {
                canvas.drawPoint(end.x, end.y, activePaint)
            } else {
                canvas.drawPath(activePath, activePaint)
                val previous = activePointsPt[activePointsPt.lastIndex - 1]
                val t = if (activePointsPt.size == 2) 0f else .5f
                canvas.drawLine(previous.x + (end.x - previous.x) * t,
                    previous.y + (end.y - previous.y) * t, end.x, end.y, activePaint)
            }
            canvas.restoreToCount(live)
        }

        val snap = previewSnap
        if (snap != null && !activeIsEraser && snap.points.isNotEmpty()) {
            val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = penColor
                alpha = 165
                style = Paint.Style.STROKE
                strokeWidth = (penWidthPt * scale * 1.25f).coerceAtLeast(1.5f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                pathEffect = DashPathEffect(floatArrayOf(12f * scale, 8f * scale), 0f)
            }
            val previewPx = snap.points.map { PointF(it.x * scale, it.y * scale) }
            canvas.drawPath(BallpointStroke.buildSmoothPath(previewPx), previewPaint)
        }

        val center = eraserCenterPt
        if (activeIsEraser && center != null) {
            val cx = center.x * scale
            val cy = center.y * scale
            val radius = eraserRadiusPt * scale
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF64748B.toInt()
                alpha = 36
                style = Paint.Style.FILL
            }
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF475569.toInt()
                alpha = 170
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * scale
            }
            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }

    companion object {
        private const val INVALID_POINTER_ID = -1
        private const val KEYCODE_PENCIL_DOUBLE_CLICK_LOCAL = 718
    }
}
