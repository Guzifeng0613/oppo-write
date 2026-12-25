package com.guzifeng.oppowrite.stylus

/**
 * 手写笔 / 手指 / 手掌事件路由纯决策策略（不依赖 Android 运行时方法，可在 JVM 单测直接验证）。
 * 核心原则：
 * 1. 手写笔负责书写与划词；默认手指滑动翻页、轻点查看已有高亮（可在设置中开启手指书写）。
 * 2. 进入书写即锁定父容器（requestDisallowInterceptTouchEvent(true)），防外层 ScrollView 抢走事件发 ACTION_CANCEL。
 * 3. 非系统明确手掌取消（FLAG_CANCELED）的普通 CANCEL 保底提交已写笔画，绝不凭空吞字。
 */
object TouchRoutingPolicy {
    // MotionEvent 常量（编译期 int 常量直接内联）：STYLUS=2, MOUSE=3, ERASER=4, PALM=7(厂商扩展)
    const val TOOL_TYPE_MOUSE_LOCAL = 3
    const val TOOL_TYPE_STYLUS_LOCAL = 2
    const val TOOL_TYPE_ERASER_LOCAL = 4
    const val TOOL_TYPE_PALM_LOCAL = 7

    fun isStylusLike(toolType: Int): Boolean =
        toolType == TOOL_TYPE_STYLUS_LOCAL ||
            toolType == TOOL_TYPE_ERASER_LOCAL ||
            toolType == TOOL_TYPE_MOUSE_LOCAL

    /** 在 PEN / ERASER 书写模式下是否应向上锁定父容器禁止 ScrollView 拦截。 */
    fun shouldLockParentForInk(toolType: Int, fingerDrawingEnabled: Boolean): Boolean {
        return isStylusLike(toolType) || fingerDrawingEnabled || toolType == TOOL_TYPE_PALM_LOCAL
    }

    /**
     * InkPadView 在 ACTION_DOWN 时是否进入消费书写流程（返回 false 表示不消费，直接交回外层 ScrollView 翻页）。
     */
    fun shouldConsumeInkDown(toolType: Int, isPalmContact: Boolean, fingerDrawingEnabled: Boolean): Boolean {
        val stylus = isStylusLike(toolType)
        val obviousPalm = isPalmContact || toolType == TOOL_TYPE_PALM_LOCAL
        if (!stylus && !fingerDrawingEnabled) {
            // 明确手掌接触仍拦截防误触；普通手指放行给 ScrollView 翻页
            return obviousPalm
        }
        return true
    }

    /** 收到 CANCEL 时是否应把正在画的笔画正常提交保留，而不是清空抹掉。 */
    fun shouldCommitStrokeOnCancel(hasFlagCanceled: Boolean, hasActiveStroke: Boolean): Boolean {
        return !hasFlagCanceled && hasActiveStroke
    }

    /** 在 HIGHLIGHT / TRANSLATE 模式下，该触点是否允许执行划词/圈选（纯手指只负责浏览滚动与点击已有高亮）。 */
    fun canTriggerHighlightOrTranslate(toolType: Int): Boolean = isStylusLike(toolType)
}
