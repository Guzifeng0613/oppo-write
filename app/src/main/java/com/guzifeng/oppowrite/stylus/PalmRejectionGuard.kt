package com.guzifeng.oppowrite.stylus

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent

/**
 * 防误触守卫：主动笔优先、笔尖悬停/离屏 1.5s 冷却、掌宽（mm）与 TOOL_TYPE_PALM 拒绝，
 * 以及落笔过程中真正手掌接触时的在绘笔迹撤回。普通细手指在冷却期外不会误打断笔迹。
 */
class PalmRejectionGuard(context: Context? = null) {
    var stylusActiveUntilMs: Long = 0L
    var palmWidthMmThreshold: Float = DEFAULT_PALM_WIDTH_MM
    var hoverCooldownMs: Long = DEFAULT_HOVER_COOLDOWN_MS

    /** 物理触点宽度 px 换算 mm 所用 dpi；构造时可传入 context 保证取到屏幕真实密度。 */
    var densityDpi: Int = context?.resources?.displayMetrics?.densityDpi
        ?: Resources.getSystem().displayMetrics.densityDpi

    fun isInHoverCooldown(now: Long = SystemClock.uptimeMillis()): Boolean =
        stylusActiveUntilMs > 0L && now < stylusActiveUntilMs

    private fun markStylusActive(now: Long = SystemClock.uptimeMillis()) {
        stylusActiveUntilMs = maxOf(stylusActiveUntilMs, now + hoverCooldownMs.coerceAtLeast(0L))
    }

    private fun isStylusLike(toolType: Int): Boolean =
        toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER

    private fun contactWidthMm(event: MotionEvent, pointerIndex: Int): Float {
        val widthPx = maxOf(event.getTouchMajor(pointerIndex), event.getTouchMinor(pointerIndex))
        if (widthPx <= 0f || densityDpi <= 0) return 0f
        return widthPx * 25.4f / densityDpi.toFloat()
    }

    fun onHoverEvent(event: MotionEvent, screenWidthPx: Float, screenHeightPx: Float): Boolean {
        if (event.pointerCount <= 0) return false
        var stylusFound = false
        for (i in 0 until event.pointerCount) {
            if (isStylusLike(event.getToolType(i))) stylusFound = true
        }
        if (!stylusFound) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_HOVER_EXIT,
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE -> markStylusActive()
        }
        return event.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
            event.actionMasked == MotionEvent.ACTION_HOVER_MOVE
    }

    /**
     * 手指触摸是否应被拦截。stylus / eraser / mouse 永远不被当作手指拒绝。
     * [screenWidthPx]/[screenHeightPx] 保留兼容既有调用签名。
     */
    fun shouldRejectTouch(
        event: MotionEvent,
        pointerIndex: Int,
        screenWidthPx: Float,
        screenHeightPx: Float
    ): Boolean {
        if (event.pointerCount <= 0) return false
        val idx = pointerIndex.coerceIn(0, event.pointerCount - 1)
        val toolType = event.getToolType(idx)
        if (isStylusLike(toolType)) {
            markStylusActive()
            return false
        }
        if (toolType == MotionEvent.TOOL_TYPE_MOUSE) return false

        // 若事件里同时存在其他明确的 palm 触点，也拒绝这次手指序列。
        for (i in 0 until event.pointerCount) {
            val tt = event.getToolType(i)
            if (!isStylusLike(tt) && tt == TOOL_TYPE_PALM) return true
        }

        val now = SystemClock.uptimeMillis()
        val inCooldown = isInHoverCooldown(now)
        return shouldRejectCoreWithThreshold(
            toolType = toolType,
            widthMm = contactWidthMm(event, idx),
            isInHoverCooldown = inCooldown,
            now = now,
            pointerCount = event.pointerCount,
            thresholdMm = palmWidthMmThreshold
        )
    }

    /** 是否是明确的物理手掌接触（宽触点或 TOOL_TYPE_PALM），供 PdfPageView 在荧光/翻译模式下查询。 */
    fun isPalmContact(event: MotionEvent): Boolean {
        if (event.pointerCount <= 0) return false
        for (i in 0 until event.pointerCount) {
            val tt = event.getToolType(i)
            if (isStylusLike(tt) || tt == MotionEvent.TOOL_TYPE_MOUSE) continue
            val widthMm = contactWidthMm(event, i)
            if (tt == TOOL_TYPE_PALM || (widthMm > 0f && widthMm >= palmWidthMmThreshold)) {
                return true
            }
        }
        return false
    }

    /**
     * 仅在另一根非笔手指“刚落下”（DOWN / POINTER_DOWN）且确实满足手掌宽度/类型条件时，
     * 才撤回当前正在绘制的笔迹；冷却期内的普通细手指触摸只被拦截，不打断笔迹。
     */
    fun shouldCancelActiveInkStroke(
        event: MotionEvent,
        screenWidthPx: Float,
        screenHeightPx: Float
    ): Boolean {
        if (event.pointerCount <= 0) return false
        if (Build.VERSION.SDK_INT >= 33 && (event.flags and MotionEvent.FLAG_CANCELED) != 0) return true
        if (event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_POINTER_DOWN) {
            return false
        }
        for (i in 0 until event.pointerCount) {
            val tt = event.getToolType(i)
            if (isStylusLike(tt) || tt == MotionEvent.TOOL_TYPE_MOUSE) continue
            val widthMm = contactWidthMm(event, i)
            if (shouldCancelCore(tt, widthMm, palmWidthMmThreshold)) return true
        }
        return false
    }

    fun reset() {
        stylusActiveUntilMs = 0L
    }

    companion object {
        /** Android 隐藏常量 TOOL_TYPE_PALM（公开 SDK 未导出，数值为 7）。 */
        const val TOOL_TYPE_PALM: Int = 7
        const val DEFAULT_PALM_WIDTH_MM: Float = 9.0f
        const val DEFAULT_HOVER_COOLDOWN_MS: Long = 1500L

        private fun isStylusCore(toolType: Int): Boolean =
            toolType == MotionEvent.TOOL_TYPE_STYLUS ||
                toolType == MotionEvent.TOOL_TYPE_ERASER ||
                toolType == MotionEvent.TOOL_TYPE_MOUSE

        /** 默认 9mm 掌宽阈值的纯数值判断核心，供 JVM 单测直接验证。 */
        fun shouldRejectCore(
            toolType: Int,
            widthMm: Float,
            isInHoverCooldown: Boolean,
            now: Long,
            pointerCount: Int
        ): Boolean = shouldRejectCoreWithThreshold(
            toolType, widthMm, isInHoverCooldown, now, pointerCount, DEFAULT_PALM_WIDTH_MM
        )

        fun shouldRejectCoreWithThreshold(
            toolType: Int,
            widthMm: Float,
            isInHoverCooldown: Boolean,
            now: Long,
            pointerCount: Int,
            thresholdMm: Float = DEFAULT_PALM_WIDTH_MM
        ): Boolean {
            if (isStylusCore(toolType)) return false
            if (toolType == TOOL_TYPE_PALM) return true
            if (isInHoverCooldown) return true
            if (pointerCount >= 2) return true
            return widthMm.isFinite() && widthMm > 0f && widthMm >= thresholdMm
        }

        fun shouldCancelCore(
            toolType: Int,
            widthMm: Float,
            thresholdMm: Float = DEFAULT_PALM_WIDTH_MM
        ): Boolean {
            if (isStylusCore(toolType)) return false
            if (toolType == TOOL_TYPE_PALM) return true
            return widthMm.isFinite() && widthMm > 0f && widthMm >= thresholdMm
        }
    }
}
