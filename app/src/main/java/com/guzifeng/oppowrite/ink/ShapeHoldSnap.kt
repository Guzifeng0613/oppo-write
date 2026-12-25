package com.guzifeng.oppowrite.ink

import android.graphics.PointF
import android.os.Handler
import android.os.Looper

/** 停顿成形：直线 / 曲线（圆弧/折线平滑）/ 圆 等几何识别（由 feat/stylus-ink 实现 ShapeFitter，ShapeHoldSnap 由主 agent 定契约）。 */
data class SnapResult(val kind: Kind, val points: List<PointF>) {
    enum class Kind { STRAIGHT_LINE, CURVE, CIRCLE, RECTANGLE, ORIGINAL }
}

object ShapeFitter {
    fun fitStraightLine(points: List<PointF>): List<PointF>? = null
    fun fit(points: List<PointF>): SnapResult? = null
}

class ShapeHoldSnap(
    private val holdDelayMs: Long = 500,
    private val onPreviewSnap: (SnapResult?) -> Unit,
    private val onCommitSnap: (SnapResult) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var enabled = true

    fun setEnabled(value: Boolean) { enabled = value }
    fun onStrokePointAdded(points: List<PointF>) {}
    fun onStrokePointerStationary(points: List<PointF>) {}
    fun onStrokeEnd(points: List<PointF>): List<PointF> { cancel(); return points }
    fun cancel() { handler.removeCallbacksAndMessages(null); onPreviewSnap(null) }
}
