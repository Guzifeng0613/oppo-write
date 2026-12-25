package com.guzifeng.oppowrite.stylus

import android.view.MotionEvent

/** 防误触守卫（由 feat/stylus-ink 实现）：手掌宽阈值识别、笔尖悬停冷却、掌触 CANCEL 撤回、主动笔优先。 */
class PalmRejectionGuard {
    var stylusActiveUntilMs: Long = 0L
    var palmWidthMmThreshold: Float = 9.0f
    var hoverCooldownMs: Long = 1500L

    fun onHoverEvent(event: MotionEvent, screenWidthPx: Float, screenHeightPx: Float): Boolean = false
    fun shouldRejectTouch(event: MotionEvent, pointerIndex: Int, screenWidthPx: Float, screenHeightPx: Float): Boolean = false
    fun shouldCancelActiveInkStroke(event: MotionEvent, screenWidthPx: Float, screenHeightPx: Float): Boolean = false
    fun reset() { stylusActiveUntilMs = 0L }
}
