package com.guzifeng.oppowrite.ink

import android.graphics.PointF
import android.os.Handler
import android.os.Looper

/** 停顿成形结果（对外兼容公开签名；points 为页面 pt）。 */
data class SnapResult(val kind: Kind, val points: List<PointF>) {
    enum class Kind { STRAIGHT_LINE, CURVE, CIRCLE, RECTANGLE, ORIGINAL }
}

/** 纯 Kotlin 成形结果，避免 JVM 单测受 PointF stub 影响。 */
data class ShapeFitResult(val kind: SnapResult.Kind, val points: List<Pt2>)

/** 直线 / 闭合圆 / 平滑曲线几何识别。 */
object ShapeFitter {
    const val MIN_LINE_SPAN_PT: Float = 30f
    const val CIRCLE_SEGMENTS: Int = 72

    fun fitStraightLineCore(points: List<Pt2>, minSpanPt: Float = MIN_LINE_SPAN_PT): List<Pt2>? =
        StrokeGeometry.fitStraightLine(points, minSpanPt = minSpanPt)

    fun fitStraightLine(points: List<PointF>): List<PointF>? {
        val core = fitStraightLineCore(points.map { Pt2(it.x, it.y) }) ?: return null
        return core.map { PointF(it.x, it.y) }
    }

    fun fitCore(points: List<Pt2>, minSpanPt: Float = MIN_LINE_SPAN_PT): ShapeFitResult? {
        if (points.size < 2) return null
        val cleaned = ArrayList<Pt2>(points.size)
        for (p in points) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            val last = cleaned.lastOrNull()
            if (last == null || StrokeGeometry.distance(last, p) >= 0.05f) cleaned.add(p)
        }
        if (cleaned.size < 2) return null

        // 1. 优先直线：首尾连线 RMS 小且跨度足够。
        fitStraightLineCore(cleaned, minSpanPt)?.let { line ->
            return ShapeFitResult(SnapResult.Kind.STRAIGHT_LINE, line)
        }

        // 2. 闭合圆：三点/最小二乘外接圆稳定且闭环、覆盖完整圆周。
        StrokeGeometry.fitCircle(cleaned, minDiameterPt = minSpanPt * 0.6f)?.let { (cx, cy, r) ->
            return ShapeFitResult(
                SnapResult.Kind.CIRCLE,
                StrokeGeometry.buildCirclePoints(cx, cy, r, CIRCLE_SEGMENTS)
            )
        }

        // 3. 平滑开放曲线：RDP 抽稀保留形状骨架，绘制时再用二次贝塞尔平滑。
        if (cleaned.size >= 4) {
            val minX = cleaned.minOf { it.x }
            val maxX = cleaned.maxOf { it.x }
            val minY = cleaned.minOf { it.y }
            val maxY = cleaned.maxOf { it.y }
            val span = kotlin.math.hypot((maxX - minX).toDouble(), (maxY - minY).toDouble()).toFloat()
            if (span >= minSpanPt) {
                val simplified = StrokeGeometry.simplifyRdp(cleaned, epsilon = 1.2f)
                if (simplified.size >= 3) {
                    return ShapeFitResult(SnapResult.Kind.CURVE, simplified)
                }
            }
        }
        return null
    }

    fun fit(points: List<PointF>): SnapResult? {
        val result = fitCore(points.map { Pt2(it.x, it.y) }) ?: return null
        return SnapResult(result.kind, result.points.map { PointF(it.x, it.y) })
    }
}

/**
 * 停顿 500ms 自动成形控制器：
 * - 笔尖在 movementSlopPt（默认 3.5pt）内停稳 holdDelayMs 后回调 onPreviewSnap；
 * - 预览后明显拖离超过阈值则撤销预览、回到原轨迹并重新计时；
 * - onStrokeEnd 返回最终应提交的 pt 点集，并在有有效预览时回调 onCommitSnap。
 */
class ShapeHoldSnap(
    private val holdDelayMs: Long = 500L,
    private val onPreviewSnap: (SnapResult?) -> Unit = {},
    private val onCommitSnap: (SnapResult) -> Unit = {}
) {
    var movementSlopPt: Float = 3.5f

    private val handler = Handler(Looper.getMainLooper())
    private var enabled = true
    private var strokeActive = false
    private var latestPoints: List<Pt2> = emptyList()
    private val sampled = ArrayList<Pt2>()
    private var anchorPoint: Pt2? = null
    private var snapped: ShapeFitResult? = null

    private val dwellRunnable = Runnable { performSnap(notifyPreview = true) }

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (!value) {
            handler.removeCallbacks(dwellRunnable)
            snapped = null
            anchorPoint = null
            onPreviewSnap(null)
        } else if (strokeActive && anchorPoint != null) {
            armDwell()
        }
    }

    fun onStrokeStart(points: List<PointF>) {
        sampled.clear()
        startStroke(points.map { Pt2(it.x, it.y) })
    }

    private fun startStroke(points: List<Pt2>) {
        handler.removeCallbacks(dwellRunnable)
        latestPoints = points
        snapped = null
        strokeActive = true
        anchorPoint = points.lastOrNull()
        onPreviewSnap(null)
        armDwell()
    }

    /** 追加/更新当前笔迹点集（传完整当前笔迹快照，坐标单位 pt）。 */
    fun onStrokePointAdded(points: List<PointF>) {
        updateStroke(points.map { Pt2(it.x, it.y) })
    }

    /** Appending a historical batch must only allocate new samples, not recopy a long stroke. */
    internal fun appendSamples(points: List<PointF>) {
        if (!enabled || !strokeActive) return
        while (sampled.size < points.size) {
            val point = points[sampled.size]
            sampled.add(Pt2(point.x, point.y))
        }
        updateStroke(sampled)
    }

    private fun updateStroke(points: List<Pt2>) {
        if (!enabled) {
            latestPoints = points
            return
        }
        if (!strokeActive) {
            startStroke(points)
            return
        }
        latestPoints = points
        val last = points.lastOrNull() ?: return
        val anchor = anchorPoint
        if (anchor == null) {
            anchorPoint = last
            armDwell()
            return
        }
        val moved = StrokeGeometry.distance(anchor, last)
        if (snapped != null) {
            if (moved > movementSlopPt) {
                // 用户画完又明显拖走：取消预览，回到手写原轨迹并重新计时。
                snapped = null
                onPreviewSnap(null)
                anchorPoint = last
                armDwell()
            }
        } else if (moved > movementSlopPt) {
            anchorPoint = last
            armDwell()
        }
    }

    /** 调用方已明确检测到笔尖停顿时，立即尝试成形并预览。 */
    fun onStrokePointerStationary(points: List<PointF>) {
        if (!enabled) return
        updateStroke(points.map { Pt2(it.x, it.y) })
        performSnap(notifyPreview = true)
    }

    private fun performSnap(notifyPreview: Boolean) {
        if (!enabled || !strokeActive || latestPoints.size < 2) return
        val result = ShapeFitter.fitCore(latestPoints) ?: return
        snapped = result
        anchorPoint = latestPoints.lastOrNull()
        if (notifyPreview) {
            onPreviewSnap(SnapResult(result.kind, result.points.map { PointF(it.x, it.y) }))
        }
    }

    /** 抬手：有有效成形预览则提交成形结果并回调 onCommitSnap，否则返回原始点集。 */
    fun onStrokeEnd(points: List<PointF>): List<PointF> {
        val finalInput = if (points.isNotEmpty()) points else latestPoints.map { PointF(it.x, it.y) }
        val snappedAtEnd = snapped
        val anchor = anchorPoint
        val last = points.lastOrNull()
        val stillAtHold = if (snappedAtEnd != null && anchor != null && last != null) {
            val inputLast = Pt2(last.x, last.y)
            StrokeGeometry.distance(anchor, inputLast) <= movementSlopPt
        } else true

        handler.removeCallbacks(dwellRunnable)
        strokeActive = false
        snapped = null
        anchorPoint = null
        latestPoints = emptyList()
        sampled.clear()
        onPreviewSnap(null)

        if (enabled && snappedAtEnd != null && stillAtHold) {
            val commit = SnapResult(snappedAtEnd.kind, snappedAtEnd.points.map { PointF(it.x, it.y) })
            onCommitSnap(commit)
            return commit.points
        }
        return finalInput
    }

    fun currentPreview(): SnapResult? = snapped?.let {
        SnapResult(it.kind, it.points.map { p -> PointF(p.x, p.y) })
    }

    fun cancel() {
        handler.removeCallbacks(dwellRunnable)
        strokeActive = false
        snapped = null
        anchorPoint = null
        latestPoints = emptyList()
        sampled.clear()
        onPreviewSnap(null)
    }

    private fun armDwell() {
        handler.removeCallbacks(dwellRunnable)
        if (enabled && strokeActive) {
            handler.postDelayed(dwellRunnable, holdDelayMs.coerceAtLeast(0L))
        }
    }
}
