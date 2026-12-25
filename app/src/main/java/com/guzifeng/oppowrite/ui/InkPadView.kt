package com.guzifeng.oppowrite.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import com.guzifeng.oppowrite.data.InkStroke
import com.guzifeng.oppowrite.data.ToolMode
import com.guzifeng.oppowrite.stylus.PalmRejectionGuard

/**
 * 透明手写层（覆盖在 PDF 页面上方，单页粒度）。
 * 主 agent 负责在 PdfPageView 中集成；feat/stylus-ink 实现内部手写、防误触、橡皮、停顿成形。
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
    var mode: ToolMode = ToolMode.HIGHLIGHT
    var penColor: Int = 0xFF222222.toInt()
    var penWidthPt: Float = 2.2f
    var eraserRadiusPt: Float = 14f
    var shapeHoldEnabled: Boolean = true
    var penColors: IntArray = intArrayOf(0xFF1F2937.toInt(), 0xFFDC2626.toInt(), 0xFF2563EB.toInt())
    var palmGuard: PalmRejectionGuard = PalmRejectionGuard()
    var onDoubleTapEraserToggle: (() -> Unit)? = null
    var onTranslateLasso: ((List<PointF>) -> Unit)? = null
    var onExternalPenDrawCallback: ((Canvas, List<InkStroke>) -> Unit)? = null

    /** 当前页手写笔画（单位：页面 pt 坐标）。 */
    val strokes: MutableList<InkStroke> = mutableListOf()

    fun setStrokes(list: List<InkStroke>) {
        strokes.clear(); strokes.addAll(list.map { it.copyDeep() }); invalidate()
    }


    fun clearAllStrokes() { strokes.clear(); invalidate() }

    /** 高亮当前页自由手写层是否启用（非 PEN/ERASER 模式或圈选翻译时忽略手指落笔）。 */
    var inputEnabled: Boolean = true

    /** 画布尺寸（px）转页面 pt 坐标的缩放：pt = px / viewScaleToPt。 */
    var pxPerPt: Float = 1.5f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
    }
}
