package com.guzifeng.oppowrite.ui.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.stylus.PalmRejectionGuard
import com.guzifeng.oppowrite.stylus.TouchRoutingPolicy

/**
 * 右栏「书写」横线纸手写板（原生高性能手写引擎）：
 * - 读取 MotionEvent 全部历史采样点（高采样率手写笔不丢点、不折线）；
 * - 严格追踪 activePointerId，手掌/第二根手指落下绝不串线、不提前截断笔迹；
 * - 复用 PalmRejectionGuard 手掌/悬停冷却防误触，支持笔尾物理橡皮；
 * - 预编译 Path 缓存，绘制阶段零 Path/PointF 对象分配，长笔记也流畅跟手；
 * - 存储归一化坐标 (0..1) + 画布宽高比 refAspect，缩放或拖拽栏宽后几何比例不变形。
 */
class SideNotePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private class CachedStroke(val path: Path, val color: Int, val widthDp: Float)

    companion object {
        /** 纯 Kotlin 点到线段距离检测（JVM 单测可直接验证橡皮命中）。 */
        fun segmentHit(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float, radius: Float): Boolean {
            val dx = x2 - x1
            val dy = y2 - y1
            val lenSq = dx * dx + dy * dy
            if (lenSq < 1e-6f) {
                val ddx = px - x1
                val ddy = py - y1
                return ddx * ddx + ddy * ddy <= radius * radius
            }
            val t = ((px - x1) * dx + (py - y1) * dy) / lenSq
            val clamped = t.coerceIn(0f, 1f)
            val projX = x1 + clamped * dx
            val projY = y1 + clamped * dy
            val ex = px - projX
            val ey = py - projY
            return ex * ex + ey * ey <= radius * radius
        }

        /**
         * 纯 Kotlin 等比适配：把归一化笔画按各自 refAspect 还原到统一等比坐标空间后，
         * 等比缩放居中映射回目标画布的 0..1 归一化空间（绝不横向/纵向拉伸变形）。
         */
        /** 纯 Float 坐标等比映射核心（不依赖 Android PointF，JVM 单测可验证真实几何数值）。 */
        fun fitNormalizedCoords(
            coordsList: List<List<FloatArray>>,
            refAspects: List<Float>,
            targetAspect: Float,
            padRatio: Float = 0.06f
        ): List<List<FloatArray>> {
            if (coordsList.isEmpty()) return emptyList()
            val safeAspect = if (targetAspect > 0.05f && targetAspect.isFinite()) targetAspect else 1.6f
            val uxLists = ArrayList<List<FloatArray>>(coordsList.size)
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in coordsList.indices) {
                val ar = refAspects.getOrElse(i) { 0f }.let { if (it > 0.05f && it.isFinite()) it else safeAspect }
                val mapped = coordsList[i].map { p -> floatArrayOf(p[0] * ar, p[1]) }
                for (p in mapped) {
                    if (p[0] < minX) minX = p[0]
                    if (p[1] < minY) minY = p[1]
                    if (p[0] > maxX) maxX = p[0]
                    if (p[1] > maxY) maxY = p[1]
                }
                uxLists.add(mapped)
            }
            val spanX = (maxX - minX).coerceAtLeast(1e-4f)
            val spanY = (maxY - minY).coerceAtLeast(1e-4f)
            // 目标画布像素宽 W = safeAspect * H，故 nx 方向的等效物理跨度为 spanX，ny 方向物理跨度为 spanY
            val fitScale = minOf(1f, (0.90f * safeAspect) / spanX, 0.90f / spanY)
            val finalSpanX = spanX * fitScale
            val finalSpanY = spanY * fitScale
            val centerUx = (minX + maxX) * 0.5f
            val centerUy = (minY + maxY) * 0.5f
            // 平移居中（不放大原笔迹物理尺寸），坐标转回目标画布归一化 x（需除以 safeAspect）与 y
            val mappedList = ArrayList<List<FloatArray>>(uxLists.size)
            for (strokeU in uxLists) {
                mappedList.add(strokeU.map { c ->
                    floatArrayOf(((c[0] - centerUx) * fitScale + 0.5f * safeAspect) / safeAspect, (c[1] - centerUy) * fitScale + 0.5f)
                })
            }
            @Suppress("UNUSED_VARIABLE") val fsx = finalSpanX; val fsy = finalSpanY
            return mappedList
        }

        fun fitStrokesIntoBoard(
            list: List<InkStroke>,
            targetAspect: Float,
            padRatio: Float = 0.06f
        ): List<InkStroke> {
            if (list.isEmpty()) return emptyList()
            val safeAspect = if (targetAspect > 0.05f && targetAspect.isFinite()) targetAspect else 1.6f
            val coordsList = list.map { s -> s.points.map { floatArrayOf(it.x, it.y) } }
            val mapped = fitNormalizedCoords(coordsList, list.map { it.refAspect }, safeAspect, padRatio)
            return list.mapIndexed { idx, s ->
                val newPts = mapped[idx].map { PointF(it[0], it[1]) }.toMutableList()
                InkStroke(s.color, s.widthPt, newPts, isNormalized = true, refAspect = safeAspect)
            }
        }

        /** 由归一化坐标点列构建平滑二次贝塞尔 Path（中点算法，供缓存构建与单测使用）。 */
        fun buildSmoothPath(pts: List<PointF>, w: Float, h: Float, out: Path) {
            out.reset()
            if (pts.isEmpty()) return
            out.moveTo(pts[0].x * w, pts[0].y * h)
            if (pts.size == 1) return
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val cur = pts[i]
                val mx = (prev.x + cur.x) * 0.5f * w
                val my = (prev.y + cur.y) * 0.5f * h
                out.quadTo(prev.x * w, prev.y * h, mx, my)
            }
            val last = pts.last()
            out.lineTo(last.x * w, last.y * h)
        }
    }

    var isEraser: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var penColor: Int = ReaderTheme.PEN_COLORS[0]
    var strokeWidth: Float = 2.6f
    var fingerDrawingEnabled: Boolean = false
    var onInkChanged: (() -> Unit)? = null

    private val strokes = ArrayList<InkStroke>()
    private val strokePaths = ArrayList<CachedStroke>()
    private val currentPoints = ArrayList<PointF>()
    private val currentPath = Path()
    private var currentColor: Int = penColor
    private var currentWidth: Float = strokeWidth

    private var activePointerId: Int = -1
    private var activeSequenceEraser: Boolean = false
    private var rejectingTouchSequence: Boolean = false
    private var eraseDirty: Boolean = false

    private val palmGuard = PalmRejectionGuard(context)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ReaderTheme.PAPER_LINE
        strokeWidth = 1f
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linesPath = Path()

    init {
        setBackgroundColor(Color.WHITE)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildAllPaths(w.toFloat(), h.toFloat())
        rebuildLinesPath(w.toFloat(), h.toFloat())
    }

    private fun rebuildLinesPath(w: Float, h: Float) {
        linesPath.reset()
        val step = 28f * resources.displayMetrics.density
        var y = step
        while (y < h) {
            linesPath.moveTo(0f, y)
            linesPath.lineTo(w, y)
            y += step
        }
    }

    private fun buildPathForStroke(s: InkStroke, w: Float, h: Float): CachedStroke {
        val path = Path()
        val density = resources.displayMetrics.density
        val sw = (s.widthPt * density * 0.9f).coerceAtLeast(1.2f)
        buildSmoothPath(s.points, w, h, path)
        return CachedStroke(path, s.color, sw)
    }

    private fun rebuildAllPaths(w: Float, h: Float) {
        strokePaths.clear()
        synchronized(strokes) {
            for (s in strokes) strokePaths.add(buildPathForStroke(s, w, h))
        }
    }

    fun getStrokes(): List<InkStroke> = synchronized(strokes) { strokes.map { it.copyDeep() } }

    fun setStrokes(list: List<InkStroke>) {
        val normalized = list.map {
            val ar = if (it.refAspect > 0f) it.refAspect else currentAspect()
            InkStroke(it.color, it.widthPt, it.points.map { p -> PointF(p.x, p.y) }.toMutableList(), true, ar)
        }
        val fitted = fitStrokesIntoBoard(normalized, currentAspect())
        synchronized(strokes) {
            strokes.clear()
            strokes.addAll(fitted.map { it.copyDeep() })
        }
        cancelActiveInternal()
        rebuildAllPaths(width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())
        invalidate()
    }

    fun undo() {
        synchronized(strokes) {
            if (strokes.isNotEmpty()) {
                strokes.removeAt(strokes.size - 1)
                if (strokePaths.isNotEmpty()) strokePaths.removeAt(strokePaths.size - 1)
            }
        }
        invalidate()
        onInkChanged?.invoke()
    }

    fun clearAll() {
        synchronized(strokes) {
            strokes.clear()
            strokePaths.clear()
        }
        cancelActiveInternal()
        invalidate()
        onInkChanged?.invoke()
    }

    fun hasInk(): Boolean = synchronized(strokes) { strokes.isNotEmpty() }

    private fun currentAspect(): Float {
        val h = height.coerceAtLeast(1).toFloat()
        val w = width.coerceAtLeast(1).toFloat()
        return w / h
    }

    private fun cancelActiveInternal() {
        currentPoints.clear()
        currentPath.reset()
        activePointerId = -1
        activeSequenceEraser = false
        eraseDirty = false
    }

    private fun eraseAtPx(px: Float, py: Float) {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val radiusPx = 14f * resources.displayMetrics.density
        synchronized(strokes) {
            var i = strokes.size - 1
            var removedAny = false
            while (i >= 0) {
                val s = strokes[i]
                val pts = s.points
                var hit = false
                if (pts.size == 1) {
                    val dx = pts[0].x * w - px
                    val dy = pts[0].y * h - py
                    hit = dx * dx + dy * dy <= radiusPx * radiusPx
                } else {
                    for (j in 0 until pts.size - 1) {
                        if (segmentHit(px, py, pts[j].x * w, pts[j].y * h, pts[j + 1].x * w, pts[j + 1].y * h, radiusPx)) {
                            hit = true
                            break
                        }
                    }
                }
                if (hit) {
                    strokes.removeAt(i)
                    if (i < strokePaths.size) strokePaths.removeAt(i)
                    removedAny = true
                    eraseDirty = true
                }
                i--
            }
            @Suppress("UNUSED_VARIABLE") val ur = removedAny
        }
    }

    private fun appendSmoothPoint(nx: Float, ny: Float) {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val prev = currentPoints.lastOrNull()
        currentPoints.add(PointF(nx, ny))
        if (prev == null) {
            currentPath.moveTo(nx * w, ny * h)
        } else {
            // 距离过近的点忽略避免重叠抖动，但已在 currentPoints 里保留用于形变计算无妨
            val mx = (prev.x + nx) * 0.5f * w
            val my = (prev.y + ny) * 0.5f * h
            currentPath.quadTo(prev.x * w, prev.y * h, mx, my)
        }
    }

    private fun isPalm(event: MotionEvent, index: Int): Boolean {
        val tool = try { event.getToolType(index) } catch (_: Exception) { MotionEvent.TOOL_TYPE_UNKNOWN }
        if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER || tool == MotionEvent.TOOL_TYPE_MOUSE) return false
        if (tool == 7) return true
        val dpi = resources.displayMetrics.densityDpi.coerceAtLeast(120)
        val major = maxOf(event.getTouchMajor(index), event.getTouchMinor(index))
        val mm = major * 25.4f / dpi
        return mm >= 10f
    }

    private fun isFlagCanceled(event: MotionEvent): Boolean =
        Build.VERSION.SDK_INT >= 33 && (event.flags and MotionEvent.FLAG_CANCELED) != 0

    override fun onHoverEvent(event: MotionEvent): Boolean {
        palmGuard.onHoverEvent(event, width.toFloat(), height.toFloat())
        return super.onHoverEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val w = width.toFloat()
        val h = height.toFloat()

        if (isFlagCanceled(event)) {
            cancelActiveInternal()
            rejectingTouchSequence = false
            parent?.requestDisallowInterceptTouchEvent(false)
            invalidate()
            return true
        }

        if (rejectingTouchSequence) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                rejectingTouchSequence = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }

        // 遵循项目统一原则：非系统 FLAG_CANCELED 的普通 CANCEL 保底提交已写笔迹，绝不凭空吞字
        if (action == MotionEvent.ACTION_CANCEL) {
            if (!isEraser && activePointerId != -1 && activeSequenceEraser.not()) {
                if (TouchRoutingPolicy.shouldCommitStrokeOnCancel(hasFlagCanceled = false, hasActiveStroke = currentPoints.isNotEmpty())) {
                    commitCurrentStroke()
                } else {
                    cancelActiveInternal()
                }
            } else if (activeSequenceEraser) {
                if (eraseDirty) onInkChanged?.invoke()
                cancelActiveInternal()
            } else {
                cancelActiveInternal()
            }
            parent?.requestDisallowInterceptTouchEvent(false)
            invalidate()
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val tool = event.getToolType(0)
                val stylus = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER || tool == MotionEvent.TOOL_TYPE_MOUSE
                val palm = isPalm(event, 0) || palmGuard.shouldRejectTouch(event, 0, w, h)
                if (!TouchRoutingPolicy.shouldConsumeInkDown(tool, palm, fingerDrawingEnabled) || (!stylus && palm)) {
                    rejectingTouchSequence = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                startSequence(event, 0)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex.coerceIn(0, event.pointerCount - 1)
                val tool = event.getToolType(idx)
                // 笔尖书写中落下第二根手指：忽略该手指，不打断当前笔迹
                if (activePointerId != -1) return true
                if (!rejectingTouchSequence && (isPalm(event, idx) || palmGuard.shouldRejectTouch(event, idx, w, h))) {
                    rejectingTouchSequence = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                @Suppress("UNUSED_VARIABLE") val t = tool
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == -1) return true
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                if (activeSequenceEraser) {
                    // 橡皮沿历史点轨迹连续擦除，避免快速滑动漏擦
                    for (hi in 0 until event.historySize) {
                        eraseAtPx(event.getHistoricalX(idx, hi), event.getHistoricalY(idx, hi))
                    }
                    eraseAtPx(event.getX(idx), event.getY(idx))
                    invalidate()
                } else {
                    for (hi in 0 until event.historySize) {
                        appendSmoothPoint(
                            (event.getHistoricalX(idx, hi) / w.coerceAtLeast(1f)).coerceIn(0f, 1f),
                            (event.getHistoricalY(idx, hi) / h.coerceAtLeast(1f)).coerceIn(0f, 1f)
                        )
                    }
                    appendSmoothPoint(
                        (event.getX(idx) / w.coerceAtLeast(1f)).coerceIn(0f, 1f),
                        (event.getY(idx) / h.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    )
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val upIdx = event.actionIndex.coerceIn(0, event.pointerCount - 1)
                if (activePointerId != -1 && event.getPointerId(upIdx) == activePointerId) {
                    finishActiveSequence()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                finishActiveSequence()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }

    private fun startSequence(event: MotionEvent, pointerIndex: Int) {
        cancelActiveInternal()
        activePointerId = event.getPointerId(pointerIndex)
        val tool = event.getToolType(pointerIndex)
        activeSequenceEraser = isEraser || tool == MotionEvent.TOOL_TYPE_ERASER
        if (activeSequenceEraser) {
            eraseDirty = false
            eraseAtPx(event.getX(pointerIndex), event.getY(pointerIndex))
            invalidate()
        } else {
            currentColor = penColor
            currentWidth = strokeWidth
            currentPath.reset()
            currentPoints.clear()
            val w = width.coerceAtLeast(1).toFloat()
            val h = height.coerceAtLeast(1).toFloat()
            appendSmoothPoint((event.getX(pointerIndex) / w).coerceIn(0f, 1f), (event.getY(pointerIndex) / h).coerceIn(0f, 1f))
            invalidate()
        }
    }

    private fun finishActiveSequence() {
        if (activePointerId == -1) return
        if (activeSequenceEraser) {
            if (eraseDirty) onInkChanged?.invoke()
            cancelActiveInternal()
            invalidate()
        } else {
            commitCurrentStroke()
            currentPath.reset()
            activePointerId = -1
            invalidate()
        }
    }

    private fun commitCurrentStroke() {
        if (currentPoints.isNotEmpty()) {
            val last = currentPoints.last()
            val w = width.coerceAtLeast(1).toFloat()
            val h = height.coerceAtLeast(1).toFloat()
            currentPath.lineTo(last.x * w, last.y * h)
            val ptsCopy = currentPoints.map { PointF(it.x, it.y) }.toMutableList()
            val ar = w / h
            val stroke = InkStroke(currentColor, currentWidth, ptsCopy, isNormalized = true, refAspect = ar)
            val cached = buildPathForStroke(stroke, w, h)
            synchronized(strokes) {
                strokes.add(stroke)
                strokePaths.add(cached)
            }
            onInkChanged?.invoke()
        }
        currentPoints.clear()
        currentPath.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawPath(linesPath, linePaint)

        synchronized(strokes) {
            for (i in 0 until strokePaths.size) {
                val cs = strokePaths[i]
                strokePaint.color = cs.color
                strokePaint.strokeWidth = cs.widthDp
                if (cs.path.isEmpty) {
                    val s = strokes[i]
                    if (s.points.isNotEmpty()) {
                        dotPaint.color = cs.color
                        canvas.drawCircle(s.points[0].x * w, s.points[0].y * h, cs.widthDp * 0.5f, dotPaint)
                    }
                } else {
                    canvas.drawPath(cs.path, strokePaint)
                }
            }
        }

        if (activePointerId != -1 && !activeSequenceEraser) {
            strokePaint.color = currentColor
            strokePaint.strokeWidth = (currentWidth * resources.displayMetrics.density * 0.9f).coerceAtLeast(1.2f)
            if (currentPoints.size == 1) {
                dotPaint.color = currentColor
                canvas.drawCircle(currentPoints[0].x * w, currentPoints[0].y * h, strokePaint.strokeWidth * 0.5f, dotPaint)
            } else if (!currentPath.isEmpty) {
                canvas.drawPath(currentPath, strokePaint)
            }
        }
    }
}
